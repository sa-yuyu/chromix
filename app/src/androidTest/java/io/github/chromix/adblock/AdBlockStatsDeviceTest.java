package io.github.chromix.adblock;



import io.github.chromix.script.ScriptStore;
import io.github.chromix.core.BackupArchive;
import android.test.AndroidTestCase;
import java.io.ByteArrayInputStream;
import java.util.EnumSet;

/** Uses only databases in the instrumentation application's sandbox. */
public final class AdBlockStatsDeviceTest extends AndroidTestCase {
    private static final String NAME = "adblock-statistics-test.db";
    private AdBlockStatsStore stats;
    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase(NAME); stats = new AdBlockStatsStore(getContext(), NAME);
    }
    @Override public void tearDown() throws Exception {
        stats.close(); getContext().deleteDatabase(NAME); super.tearDown();
    }
    public void testReopeningPreservesTotalAndOtherConnectionsAddAtomically() {
        assertEquals(0, stats.add(0)); assertEquals(5, stats.add(5));
        stats.close(); stats = new AdBlockStatsStore(getContext(), NAME);
        assertEquals(5, stats.add(0));
        try (AdBlockStatsStore other = new AdBlockStatsStore(getContext(), NAME)) {
            assertEquals(8, other.add(3)); assertEquals(10, stats.add(2)); assertEquals(10, other.add(0));
        }
    }
    public void testFailedUpdateRollsBackAndOverflowCannotMakeTotalNegative() {
        stats.add(10);
        stats.getWritableDatabase().execSQL("CREATE TRIGGER fail_stats BEFORE UPDATE ON totals BEGIN SELECT RAISE(ABORT, 'test'); END");
        try { stats.add(5); fail("Write failure ignored"); }
        catch (android.database.sqlite.SQLiteException expected) { }
        finally { stats.getWritableDatabase().execSQL("DROP TRIGGER fail_stats"); }
        assertEquals(10, stats.add(0));
        try { stats.add(-1); fail("Negative addition accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(Long.MAX_VALUE, stats.add(Long.MAX_VALUE));
        assertEquals(Long.MAX_VALUE, stats.add(1));
    }
    public void testJsonAndZipBackupsExcludeStatisticsAndRestoresLeaveThemAlone() throws Exception {
        try (ScriptStore settings = new ScriptStore(getContext(), null)) {
            var parts = EnumSet.allOf(BackupArchive.Part.class);
            String json = settings.backup(); byte[] zip = settings.backup(parts);
            var sections = BackupArchive.read(new ByteArrayInputStream(zip)).sections();
            stats.add(42);
            assertEquals(json, settings.backup());
            assertEquals(sections, BackupArchive.read(new ByteArrayInputStream(settings.backup(parts))).sections());
            settings.restore(json); assertEquals(42, stats.add(0));
            settings.restore(ScriptStore.previewBackup(new ByteArrayInputStream(zip), parts));
            assertEquals(42, stats.add(0));
            try (ScriptStore destination = new ScriptStore(getContext(), null);
                 AdBlockStatsStore destinationStats = new AdBlockStatsStore(getContext(), null)) {
                destination.restore(ScriptStore.previewBackup(new ByteArrayInputStream(zip), parts));
                assertEquals(0, destinationStats.add(0));
            }
        }
    }
    public void testDiskErrorsBackOffAndResetOnRecovery() throws Exception {
        var writes = new java.util.concurrent.atomic.AtomicInteger();
        var reports = new java.util.concurrent.atomic.AtomicInteger();
        var saved = new java.util.concurrent.atomic.AtomicLong();
        var first = new java.util.concurrent.CountDownLatch(1);
        var second = new java.util.concurrent.CountDownLatch(1);
        AdBlockCounts.Store store = new AdBlockCounts.Store() {
            @Override public long add(long delta) {
                if (delta == 0) return saved.get();
                int call = writes.incrementAndGet();
                if (call == 1 || call == 2 || call == 4) throw new IllegalStateException("Disk busy");
                long value = saved.addAndGet(delta);
                if (value == 1) first.countDown(); else second.countDown();
                return value;
            }
            @Override public void close() {}
        };
        try (var counts = new AdBlockCounts(store, error -> reports.incrementAndGet())) {
            var tab = counts.new Tab();
            long start = android.os.SystemClock.elapsedRealtime();
            tab.completed("blocked");
            assertTrue(first.await(7, java.util.concurrent.TimeUnit.SECONDS));
            assertTrue(android.os.SystemClock.elapsedRealtime() - start >= 2900);
            assertEquals(1, reports.get());
            tab.completed("blocked");
            assertTrue(second.await(3, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, reports.get());
        }
        assertEquals(2L, saved.get());
    }

    public void testClosingDoesNotWaitForeverForStalledStore() throws Exception {
        var release = new java.util.concurrent.CountDownLatch(1);
        var started = new java.util.concurrent.CountDownLatch(1);
        var closed = new java.util.concurrent.CountDownLatch(1);
        var saved = new java.util.concurrent.atomic.AtomicLong();
        AdBlockCounts.Store store = new AdBlockCounts.Store() {
            @Override public long add(long delta) {
                started.countDown();
                try { release.await(12, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { throw new IllegalStateException(e); }
                return saved.addAndGet(delta);
            }
            @Override public void close() { closed.countDown(); }
        };
        var counts = new AdBlockCounts(store, failure -> fail(failure.toString()));
        try {
            assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS));
            counts.new Tab().completed("blocked");
            long start = android.os.SystemClock.elapsedRealtime();
            counts.close();
            assertTrue(android.os.SystemClock.elapsedRealtime() - start < 8000);
            assertEquals(1L, closed.getCount());
        } finally { release.countDown(); }
        assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals(1L, saved.get());
    }
}
