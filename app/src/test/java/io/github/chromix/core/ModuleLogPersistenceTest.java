package io.github.chromix.core;

import org.junit.Test;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static io.github.chromix.core.ModuleLog.Source.*;
import static org.junit.Assert.*;

public class ModuleLogPersistenceTest {
    private static class Store implements ModuleLog.Store {
        volatile ModuleLog.History saved = new ModuleLog.History(false, List.of());
        volatile boolean closed;
        final AtomicInteger writes = new AtomicInteger();
        public ModuleLog.History read() { return saved; }
        public void write(ModuleLog.History history) { writes.incrementAndGet(); saved = history; }
        public void close() { closed = true; }
    }

    private static void await(CountDownLatch latch) {
        try { assertTrue("Timed out", latch.await(5, TimeUnit.SECONDS)); }
        catch (InterruptedException error) { Thread.currentThread().interrupt(); throw new AssertionError(error); }
    }

    private static void attach(ModuleLog log, Store store) {
        log.attach(store, error -> { throw new AssertionError(error); });
    }

    @Test public void reloadRestoresEveryBucketAndMergesErrorsWithEarlyEvents() {
        Store store = new Store();
        long outputTime;
        try (ModuleLog first = new ModuleLog()) {
            first.recording(true);
            first.enabled(ModuleLog.Scope.SCRIPT, true);
            first.event(MODULE, "loaded", "version");
            first.error(SCRIPT, "script-id", "script", "TypeError", 2);
            first.networkResult("GM", 200, "result");
            first.begin(1, "https://example.com/pending?token=secret", "", "", "script");
            first.scriptOutput("script", "https://example.com/?token=secret", "hello");
            outputTime = first.recent(SCRIPT).get(0).time();
            attach(first, store);
        }
        assertTrue(store.closed);
        assertEquals(3, store.saved.rows().size());
        assertTrue(store.saved.rows().stream().noneMatch(row -> row.kind() == ModuleLog.Kind.REQUEST));
        Store reopened = new Store(); reopened.saved = store.saved;
        try (ModuleLog second = new ModuleLog()) {
            second.event(MODULE, "reloaded", "version");
            second.error(SCRIPT, "script-id", "script", "TypeError", 3);
            attach(second, reopened);
            second.close();
            assertTrue(second.recording());
            assertEquals(4, second.recent(null).size());
            assertEquals(5, second.recent(SCRIPT).get(0).count());
            assertTrue(second.recent(ADBLOCK).isEmpty());
            assertEquals(outputTime, second.recent(SCRIPT).stream()
                    .filter(row -> row.context().equals("GM_log")).findFirst().orElseThrow().time());
            assertFalse(second.recent(null).toString().contains("secret"));
        }
    }

    @Test public void requestStartedDuringLoadKeepsItsCompletionIdentity() {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1), savedSignal = new CountDownLatch(1);
        Store store = new Store() {
            @Override public ModuleLog.History read() { reading.countDown(); await(release); return super.read(); }
            @Override public void write(ModuleLog.History history) { super.write(history); savedSignal.countDown(); }
        };
        try (ModuleLog seed = new ModuleLog()) {
            seed.recording(true); seed.begin(1, "https://old.test/", "", "", "script");
            store.saved = new ModuleLog.History(true, List.of(new ModuleLog.Saved(ModuleLog.Kind.REQUEST,
                    "", seed.recent(ADBLOCK).get(0))));
        }
        ModuleLog current = new ModuleLog();
        try {
            attach(current, store); await(reading);
            current.recording(true);
            long id = current.begin(2, "https://new.test/", "", "", "image");
            release.countDown(); await(savedSignal);
            current.complete(id, "已拦截", "rule");
            assertEquals(id, current.recent(ADBLOCK).get(0).id());
            assertEquals("已拦截", current.recent(ADBLOCK).get(0).status());
            assertEquals(ModuleLog.RequestStatus.BLOCKED, current.recent(ADBLOCK).get(0).requestStatus());
            assertEquals("已中断", current.recent(ADBLOCK).get(1).status());
        } finally { release.countDown(); current.close(); }
        assertEquals(1, store.saved.rows().size());
        assertEquals("已中断", store.saved.rows().get(0).entry().status());
    }

    @Test public void clearAndRecordingChoiceDuringLoadOverrideDiskState() {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1);
        Store store = new Store() {
            @Override public ModuleLog.History read() { reading.countDown(); await(release); return super.read(); }
        };
        ModuleLog seed = new ModuleLog(); seed.recording(true); seed.event(MODULE, "old", "");
        store.saved = seed.history();
        ModuleLog current = new ModuleLog();
        try {
            attach(current, store); await(reading);
            current.recording(true);
            long id = current.begin(2, "https://new.test/", "", "", "script");
            current.clear(); current.complete(id, "已拦截", "late result");
            current.recording(false); current.event(MODULE, "after clear", "");
        } finally { release.countDown(); current.close(); }
        assertFalse(store.saved.recording());
        assertEquals(1, store.saved.rows().size());
        assertEquals("after clear", store.saved.rows().get(0).entry().title());
    }

    @Test public void clearDuringWriteCannotResurrectTheOlderSnapshot() {
        CountDownLatch writing = new CountDownLatch(1), release = new CountDownLatch(1);
        Store store = new Store() {
            @Override public void write(ModuleLog.History history) {
                if (writes.get() == 0) { writing.countDown(); await(release); }
                super.write(history);
            }
        };
        ModuleLog current = new ModuleLog();
        try {
            current.event(MODULE, "old", ""); attach(current, store); await(writing);
            current.clear(); current.enabled(ModuleLog.Scope.SCRIPT, true); current.scriptOutput("new", "", "output");
        } finally { release.countDown(); current.close(); }
        assertEquals(1, store.saved.rows().size());
        assertEquals("new", store.saved.rows().get(0).entry().title());
    }

    @Test public void scopedClearDuringLoadPreservesOtherScriptsAndNewEvents() {
        CountDownLatch reading = new CountDownLatch(1), release = new CountDownLatch(1);
        Store store = new Store() {
            @Override public ModuleLog.History read() { reading.countDown(); await(release); return super.read(); }
        };
        ModuleLog seed = new ModuleLog();
        seed.enabled(ModuleLog.Scope.SCRIPT, true);
        seed.scriptOutput("one", "same", "", "remove");
        seed.scriptError("one", "same", "TypeError", 2);
        seed.scriptOutput("two", "same", "", "retain");
        seed.event(MODULE, "old", "");
        store.saved = seed.history();
        ModuleLog current = new ModuleLog();
        try {
            attach(current, store); await(reading);
            current.enabled(ModuleLog.Scope.MODULE, true);
            current.clear(new ModuleLog.Filter(ModuleLog.Scope.SCRIPT, "one", null, null, null, ""));
            current.scriptOutput("one", "same", "", "after clear");
        } finally { release.countDown(); current.close(); }
        assertTrue(store.saved.diagnostic());
        assertTrue(store.saved.retainScripts());
        assertEquals(3, store.saved.rows().size());
        assertEquals("retain", store.saved.rows().get(0).entry().details());
        assertEquals("after clear", store.saved.rows().get(2).entry().details());
    }

    @Test public void scriptRetentionAppliesToFutureRowsAndSurvivesRestart() {
        ModuleLog current = new ModuleLog();
        current.scriptOutput("id", "name", "", "memory only");
        current.enabled(ModuleLog.Scope.SCRIPT, true);
        current.scriptError("id", "name", "TypeError", 1);
        current.scriptOutput("id", "name", "", "kept");
        current.enabled(ModuleLog.Scope.SCRIPT, false);
        current.scriptError("id", "name", "TypeError", 3);
        current.scriptOutput("id", "name", "", "transient");
        assertEquals(5, current.recent(null).size());
        ModuleLog next = new ModuleLog();
        next.restore(current.history());
        assertFalse(next.enabled(ModuleLog.Scope.SCRIPT));
        assertEquals(2, next.recent(null).size());
        assertEquals("kept", next.recent(null).get(0).details());
        assertEquals(1, next.recent(null).get(1).count());
        next.clear(new ModuleLog.Filter(ModuleLog.Scope.SCRIPT, "id", null, null, null, ""));
        assertTrue(next.history().rows().isEmpty());
    }

    @Test public void failedReadDoesNotReplaceSavedHistory() {
        CountDownLatch failed = new CountDownLatch(1);
        Store store = new Store() {
            @Override public ModuleLog.History read() { throw new IllegalStateException("Disk unavailable"); }
        };
        ModuleLog seed = new ModuleLog(); seed.event(MODULE, "saved", ""); store.saved = seed.history();
        try (ModuleLog current = new ModuleLog()) {
            current.event(MODULE, "new", ""); current.attach(store, error -> failed.countDown()); await(failed);
            assertFalse(current.storageProblem().isEmpty());
        }
        assertEquals(0, store.writes.get());
        assertEquals("saved", store.saved.rows().get(0).entry().title());
    }

    @Test public void failedWriteRetriesWithoutDuplicatingRestoredErrors() {
        CountDownLatch failed = new CountDownLatch(1);
        Store store = new Store() {
            boolean once = true;
            @Override public void write(ModuleLog.History history) {
                if (once) { once = false; throw new IllegalStateException("Disk busy"); }
                super.write(history);
            }
        };
        ModuleLog seed = new ModuleLog(); seed.error(MODULE, "hook", "error", "TypeError", 2);
        store.saved = seed.history();
        try (ModuleLog current = new ModuleLog()) {
            current.error(MODULE, "hook", "error", "TypeError", 3);
            current.attach(store, error -> failed.countDown()); await(failed);
            current.error(MODULE, "hook", "error", "TypeError", 4);
        }
        assertEquals(1, store.saved.rows().size());
        assertEquals(9, store.saved.rows().get(0).entry().count());
    }

    @Test public void restoredAndNewHistoryShareTheExistingIndependentLimits() {
        Store store = new Store();
        for (int generation = 0; generation < 2; generation++) {
            Store next = new Store(); next.saved = store.saved;
            try (ModuleLog current = new ModuleLog()) {
                current.recording(true);
                current.enabled(ModuleLog.Scope.SCRIPT, true);
                for (int i = 0; i < 300; i++) current.event(MODULE, "event", "x".repeat(20_000));
                for (int i = 0; i < 1200; i++) current.networkResult("request", 200, "details");
                for (int i = 0; i < 200; i++) current.scriptOutput("script", "", "output");
                attach(current, next);
            }
            store = next;
        }
        assertEquals(ModuleLog.LIMIT_EVENTS + ModuleLog.LIMIT_OUTPUTS, store.saved.rows().size());
        assertEquals(ModuleLog.LIMIT_EVENTS, store.saved.rows().stream().filter(row -> row.kind() == ModuleLog.Kind.EVENT).count());
        assertEquals(0, store.saved.rows().stream().filter(row -> row.kind() == ModuleLog.Kind.REQUEST).count());
        assertEquals(ModuleLog.LIMIT_OUTPUTS, store.saved.rows().stream().filter(row -> row.kind() == ModuleLog.Kind.OUTPUT).count());
        assertTrue(store.saved.rows().stream().allMatch(row -> row.entry().details().length() <= 16 * 1024));
    }
}
