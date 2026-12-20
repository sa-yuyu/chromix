package io.github.chromix.adblock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class AdBlockCountsTest {
    private static class Store implements AdBlockCounts.Store {
        final AtomicLong value;
        volatile boolean closed;
        Store(AtomicLong value) { this.value = value; }
        @Override public long add(long delta) {
            if (closed) throw new IllegalStateException("Store already closed");
            return value.updateAndGet(previous -> previous > Long.MAX_VALUE - delta ? Long.MAX_VALUE : previous + delta);
        }
        @Override public void close() { closed = true; }
    }
    @Test public void onlyConfirmedBlocksArePersistedAndReloaded() {
        AtomicLong database = new AtomicLong(10);
        Store store = new Store(database);
        AdBlockCounts counts = new AdBlockCounts(store, error -> fail(error.toString()));
        try (counts) {
            AdBlockCounts.Tab first = counts.new Tab(), second = counts.new Tab();
            for (String outcome : new String[]{"allowed", "pending", "failed", "unknown", "rewritten", "substituted"}) {
                first.completed(outcome);
            }
            first.completed("blocked"); first.completed("blocked"); second.completed("blocked");
            assertEquals(2, first.blocked()); assertEquals(1, second.blocked());
            assertEquals(0, counts.new Tab().blocked());
        }
        assertTrue(store.closed); assertEquals(13, database.get());
        assertTrue(counts.loaded()); assertEquals(13, counts.total());
        AdBlockCounts reloaded = new AdBlockCounts(new Store(database), error -> fail(error.toString()));
        try (reloaded) { reloaded.new Tab().completed("blocked"); }
        assertEquals(14, reloaded.total()); assertEquals(14, database.get());
    }
    @Test public void requestsDuringDatabaseWriteRemainResponsiveAndAreNotLost() throws Exception {
        AtomicLong database = new AtomicLong(20);
        CountDownLatch writing = new CountDownLatch(1), release = new CountDownLatch(1);
        Store store = new Store(database) {
            @Override public long add(long delta) {
                if (delta > 0 && writing.getCount() != 0) {
                    writing.countDown();
                    try { if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out"); }
                    catch (InterruptedException error) { throw new IllegalStateException(error); }
                }
                return super.add(delta);
            }
        };
        AdBlockCounts counts = new AdBlockCounts(store, error -> fail(error.toString()));
        try {
            AdBlockCounts.Tab tab = counts.new Tab(); tab.completed("blocked");
            assertTrue(writing.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 2000; i++) tab.completed("blocked");
            assertEquals(2001, tab.blocked());
        } finally { release.countDown(); counts.close(); }
        assertEquals(2021, database.get()); assertEquals(2021, counts.total());
    }
    @Test public void failedWriteIsRetriedWithoutDroppingOrDuplicatingTheBatch() throws Exception {
        AtomicLong database = new AtomicLong(7);
        CountDownLatch failed = new CountDownLatch(1);
        Store store = new Store(database) {
            boolean once = true;
            @Override public long add(long delta) {
                if (delta > 0 && once) { once = false; throw new IllegalStateException("Disk busy"); }
                return super.add(delta);
            }
        };
        AdBlockCounts counts = new AdBlockCounts(store, error -> failed.countDown());
        try (counts) {
            AdBlockCounts.Tab tab = counts.new Tab(); tab.completed("blocked");
            assertTrue(failed.await(5, TimeUnit.SECONDS)); tab.completed("blocked");
        }
        assertEquals(9, database.get()); assertEquals(9, counts.total());
    }
    @Test public void repeatedFailuresBackOffAndRecoverWithoutDroppingPendingBlocks() throws Exception {
        AtomicLong database = new AtomicLong();
        AtomicLong reports = new AtomicLong();
        CountDownLatch recovered = new CountDownLatch(1);
        var delays = new ArrayList<Long>();
        var writer = new ScheduledThreadPoolExecutor(1) {
            @Override public ScheduledFuture<?> schedule(Runnable job, long delay, TimeUnit unit) {
                if (delay > 0) delays.add(unit.toMillis(delay));
                return super.schedule(job, 0, unit);
            }
        };
        Store store = new Store(database) {
            int attempts;
            @Override public long add(long delta) {
                if (delta > 0 && ++attempts <= 8) throw new IllegalStateException("Busy");
                long total = super.add(delta);
                if (total > 0) recovered.countDown();
                return total;
            }
        };
        try (var counts = new AdBlockCounts(store, failure -> reports.incrementAndGet(), writer)) {
            counts.new Tab().completed("blocked");
            assertTrue(recovered.await(2, TimeUnit.SECONDS));
        }
        assertTrue(writer.isTerminated());
        assertTrue(store.closed);
        assertEquals(List.of(1000L, 2000L, 4000L, 8000L, 16000L, 32000L, 60000L, 60000L), delays);
        assertEquals(1, reports.get());
        assertEquals(1, database.get());
    }
    @Test public void nonPersistentIncognitoTabCountsOnlyInMemory() {
        AtomicLong database = new AtomicLong(10);
        AtomicLong nonZeroWrites = new AtomicLong();
        Store store = new Store(database) {
            @Override public long add(long delta) {
                if (delta != 0) nonZeroWrites.incrementAndGet();
                return super.add(delta);
            }
        };
        AdBlockCounts counts = new AdBlockCounts(store, error -> fail(error.toString()));
        try (counts) {
            AdBlockCounts.Tab regular = counts.new Tab();
            AdBlockCounts.Tab incognito = counts.new Tab(false);
            assertTrue(regular.persistent());
            assertFalse(incognito.persistent());
            incognito.completed("allowed");
            incognito.completed("blocked");
            incognito.completed("blocked");
            assertEquals(2, incognito.blocked());
            assertEquals(0, regular.blocked());
        }
        assertEquals(0, nonZeroWrites.get());
        assertEquals(10, database.get());
        assertEquals(10, counts.total());
    }
    @Test public void overlappingInstancesAddTheirOwnDeltasAndNeverOverwriteEachOther() {
        AtomicLong database = new AtomicLong(100);
        try (AdBlockCounts first = new AdBlockCounts(new Store(database), error -> fail(error.toString()));
             AdBlockCounts second = new AdBlockCounts(new Store(database), error -> fail(error.toString()))) {
            AdBlockCounts.Tab one = first.new Tab(), two = second.new Tab();
            for (int i = 0; i < 500; i++) { one.completed("blocked"); two.completed("blocked"); }
        }
        assertEquals(1100, database.get());
    }
}
