package io.github.chromix.adblock;


import io.github.chromix.core.CdpErrors;
import io.github.chromix.script.ScriptEarlyRuntime;
import java.util.*;
import java.util.concurrent.*;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockFrameTargetsTest {
    private static final class Fixture implements AutoCloseable {
        final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor();
        final List<String> calls = new CopyOnWriteArrayList<>();
        final Map<String, CompletableFuture<Void>> prepares = new ConcurrentHashMap<>();
        final Map<String, CompletableFuture<Void>> cleanups = new ConcurrentHashMap<>();
        final Map<String, CompletableFuture<Void>> responses = new ConcurrentHashMap<>();
        final java.util.concurrent.atomic.AtomicInteger aborts = new java.util.concurrent.atomic.AtomicInteger();
        final AdBlockFrameTargets targets = new AdBlockFrameTargets(new AdBlockFrameTargets.Transport() {
            public CompletableFuture<?> command(String session, String method, Map<String, Object> p) {
                if (method.equals("Target.setAutoAttach")) assertEquals(false, p.get("waitForDebuggerOnStart"));
                calls.add(session + ":" + method + ":" + p.getOrDefault("autoAttach", p.getOrDefault("sessionId", "")));
                return responses.getOrDefault(session + ":" + method, CompletableFuture.completedFuture(null));
            }
            public void abort() { aborts.incrementAndGet(); }
        }, new AdBlockFrameTargets.Registrations() {
            public CompletableFuture<?> prepare(String session, String parent, String frame) {
                calls.add(session + ":prepare"); return prepares.computeIfAbsent(session, key -> new CompletableFuture<>());
            }
            public CompletableFuture<?> remove(String session) {
                calls.add(session + ":remove"); return cleanups.getOrDefault(session, CompletableFuture.completedFuture(null));
            }
            public void detached(String session) { calls.add(session + ":detached"); }
        }, loop, 80);
        void run(Runnable task) throws Exception { loop.submit(task).get(2, TimeUnit.SECONDS); }
        void await(java.util.function.BooleanSupplier condition) throws Exception {
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!condition.getAsBoolean()) {
                if (System.nanoTime() > until) fail("timed out: " + calls);
                Thread.sleep(5);
            }
        }
        void start() throws Exception { loop.submit(() -> targets.enable()).get(2, TimeUnit.SECONDS).get(2, TimeUnit.SECONDS); }
        void attach(String id, String parent, String type) throws Exception { run(() -> targets.attached(id, parent, type, id, false)); }
        @Override public void close() { loop.shutdownNow(); }
    }
    @Test public void recursiveAttachDoesNotWaitForRegistrationOrPauseFrames() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("child", "", "iframe");
            assertFalse(f.calls.contains("child:Runtime.runIfWaitingForDebugger:"));
            assertTrue(f.calls.contains("child:Target.setAutoAttach:true"));
            f.prepares.get("child").complete(null);
            f.await(() -> f.targets.connected == 1);
            assertTrue(f.calls.contains("child:Target.setAutoAttach:true"));
            assertFalse(f.calls.contains("child:Runtime.runIfWaitingForDebugger:"));
            f.attach("nested", "child", "iframe"); f.prepares.get("nested").complete(null);
            f.await(() -> f.targets.connected == 2); assertEquals(0, f.targets.waiting);
            f.run(() -> f.targets.close()); f.await(() -> f.targets.connected == 0 && f.targets.released == 2);
            assertTrue(f.calls.contains("child:Target.detachFromTarget:nested"));
            assertEquals(0, f.aborts.get());
        }
    }
    @Test public void slowSetupDetachesWithoutPausingOrResuming() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("slow", "", "iframe");
            f.await(() -> f.targets.released == 1);
            assertFalse(f.calls.contains("slow:Runtime.runIfWaitingForDebugger:"));
            assertTrue(f.calls.contains("slow:remove")); assertEquals(0, f.targets.waiting);
            f.prepares.get("slow").complete(null); f.run(() -> {});
            assertEquals(1, Collections.frequency(f.calls, "slow:Target.setAutoAttach:true"));
            assertEquals(1, f.targets.failures);
        }
    }
    @Test public void shutdownDoesNotWaitForSetupBeforeDetaching() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("pending", "", "iframe"); f.run(() -> f.targets.close());
            f.await(() -> f.targets.released == 1);
            assertFalse(f.calls.contains("pending:Runtime.runIfWaitingForDebugger:"));
            f.prepares.get("pending").complete(null); f.run(() -> {});
            assertEquals(1, Collections.frequency(f.calls, "pending:Target.setAutoAttach:true"));
        }
    }
    @Test public void unsupportedLateAttachmentsAndOrphansAreReleasedWithoutRegistration() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("other", "", "page"); f.attach("orphan", "missing", "iframe");
            f.run(() -> f.targets.close()); f.attach("late", "", "iframe");
            f.await(() -> f.targets.released == 3);
            assertTrue(f.prepares.isEmpty()); assertEquals(0, f.targets.connected); assertEquals(0, f.targets.waiting);
        }
    }
    @Test public void workersRegisterWithoutNestedAutoAttach() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("w1", "", "worker");
            f.await(() -> f.prepares.containsKey("w1"));
            f.prepares.get("w1").complete(null);
            f.await(() -> f.targets.connected == 1);
            assertFalse(f.calls.contains("w1:Target.setAutoAttach:true"));
            f.run(() -> f.targets.close());
            f.await(() -> f.targets.released == 1);
        }
    }
    @Test public void failedFetchReleasesOnlyAffectedTargetOnce() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start();
            for (String id : List.of("bad", "sibling")) {
                f.attach(id, "", "iframe"); f.prepares.get(id).complete(null);
            }
            f.await(() -> f.targets.connected == 2);
            f.run(() -> { f.targets.retire("bad"); f.targets.retire("bad"); });
            f.await(() -> f.targets.released == 1);
            assertEquals(1, f.targets.connected);
            assertEquals(1, Collections.frequency(f.calls, ":Target.detachFromTarget:bad"));
            assertFalse(f.calls.contains("sibling:remove"));
            assertEquals(0, f.aborts.get());
        }
    }
    @Test public void unconfirmedWorkerDetachResetsConnection() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("w", "", "worker"); f.prepares.get("w").complete(null);
            f.responses.put(":Target.detachFromTarget", AdBlockFrameTargets.failed(new TimeoutException()));
            f.run(() -> f.targets.retire("w"));
            f.await(() -> f.aborts.get() == 1);
            assertTrue(f.calls.contains("w:remove"));
        }
    }
    @Test public void stalledCleanupAbortsConnectionAndDoesNotLeaveAnAwaiter() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.cleanups.put("stuck", new CompletableFuture<>()); f.attach("stuck", "", "iframe");
            f.run(() -> f.targets.close()); f.await(() -> f.aborts.get() > 0);
            assertFalse(f.calls.contains("stuck:Runtime.runIfWaitingForDebugger:"));
            assertEquals(0, f.targets.waiting);
        }
    }
    @Test public void parentDestructionRemovesNestedRegistrationsAndDisarmsDeadlines() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("parent", "", "iframe"); f.prepares.get("parent").complete(null);
            f.await(() -> f.targets.connected == 1); f.attach("nested", "parent", "iframe");
            f.run(() -> f.targets.detached("parent")); f.prepares.get("nested").complete(null); f.run(() -> {});
            assertEquals(0, f.targets.connected); assertEquals(0, f.targets.waiting);
            assertTrue(f.calls.contains("nested:detached")); assertEquals(0, f.aborts.get());
        }
    }
    @Test public void failedPreparationNeverLeavesIframeWaiting() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("failed", "", "iframe");
            f.prepares.get("failed").completeExceptionally(new IllegalStateException("registration rejected"));
            f.await(() -> f.targets.released == 1); assertEquals(0, f.targets.waiting);
            assertEquals(1, f.targets.failures); assertFalse(f.calls.contains("failed:Runtime.runIfWaitingForDebugger:"));
        }
    }
    @Test public void unexpectedPausedAttachmentIsResumedBeforePreparation() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.run(() -> f.targets.attached("paused", "", "iframe", "paused", true));
            assertTrue(f.calls.indexOf("paused:Runtime.runIfWaitingForDebugger:") < f.calls.indexOf("paused:prepare"));
            f.prepares.get("paused").complete(null); f.await(() -> f.targets.connected == 1);
            f.run(() -> f.targets.close()); f.await(() -> f.targets.released == 1);
            assertEquals(1, Collections.frequency(f.calls, "paused:Runtime.runIfWaitingForDebugger:"));
        }
    }
    @Test public void failedEmergencyResumeAbortsWithoutWaitingForPreparation() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start();
            f.responses.put("paused:Runtime.runIfWaitingForDebugger",
                    AdBlockFrameTargets.failed(new IllegalStateException("resume rejected")));
            f.run(() -> f.targets.attached("paused", "", "iframe", "paused", true));
            f.await(() -> f.aborts.get() > 0);
            assertFalse(f.prepares.get("paused").isDone());
        }
    }
    @Test public void cleanupPrecedesParentDetachAndReenableWaitsForCleanup() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start(); f.attach("parent", "", "iframe"); f.prepares.get("parent").complete(null);
            f.await(() -> f.targets.connected == 1);
            f.attach("nested", "parent", "iframe"); f.prepares.get("nested").complete(null);
            f.await(() -> f.targets.connected == 2);
            CompletableFuture<Void> cleanup = new CompletableFuture<>(); f.cleanups.put("nested", cleanup);
            f.run(() -> f.targets.disable());
            f.run(() -> f.targets.enable());
            assertFalse(f.calls.contains("parent:Target.setAutoAttach:false"));
            assertFalse(f.calls.contains(":Target.setAutoAttach:false"));
            cleanup.complete(null);
            f.await(() -> Collections.frequency(f.calls, ":Target.setAutoAttach:true") == 2);
            assertTrue(f.calls.indexOf("parent:Target.detachFromTarget:nested") < f.calls.indexOf("parent:Target.setAutoAttach:false"));
            assertTrue(f.calls.indexOf(":Target.detachFromTarget:parent") < f.calls.indexOf(":Target.setAutoAttach:false"));
            assertEquals(0, f.aborts.get());
        }
    }
    @Test public void failedWorkerPreparationAndCleanupNeverAbortsPageSession() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start();
            f.cleanups.put("w1", AdBlockFrameTargets.failed(new IllegalStateException("Chrome 拒绝协议调用（-32601）")));
            f.attach("w1", "", "worker");
            f.await(() -> f.prepares.containsKey("w1"));
            f.prepares.get("w1").completeExceptionally(new IllegalStateException("Chrome 拒绝协议调用（-32601）"));
            f.await(() -> f.targets.released == 1);
            assertFalse(f.calls.contains("w1:Target.setAutoAttach:false"));
            assertTrue(f.calls.contains(":Target.detachFromTarget:w1"));
            assertEquals(0, f.aborts.get());
        }
    }
    @Test public void vanishedIframeSessionErrorDuringRetireDoesNotAbortPageSession() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start();
            f.responses.put("vanished:Target.setAutoAttach",
                    AdBlockFrameTargets.failed(new java.io.IOException("Chrome 拒绝协议调用（-32001: Session with given id not found）")));
            f.attach("vanished", "", "iframe");
            f.await(() -> f.targets.released == 1);
            assertEquals(0, f.aborts.get());
            assertEquals(0, f.targets.connected);
            assertEquals(0, f.targets.waiting);
        }
    }
    @Test public void earlyReconnectBackoffIsFastDuringStartupAndWarmup() {
        assertEquals(80L, ScriptEarlyRuntime.reconnectBackoffMs(true, true, 1));
        assertEquals(80L, ScriptEarlyRuntime.reconnectBackoffMs(true, false, 5));
        assertEquals(250L, ScriptEarlyRuntime.reconnectBackoffMs(false, true, 1));
        assertEquals(300L, ScriptEarlyRuntime.reconnectBackoffMs(false, false, 1));
        assertEquals(1500L, ScriptEarlyRuntime.reconnectBackoffMs(false, false, 2));
        assertEquals(5000L, ScriptEarlyRuntime.reconnectBackoffMs(false, false, 3));
        assertEquals(5000L, ScriptEarlyRuntime.reconnectBackoffMs(false, false, 8));
    }

    @Test public void retiredDocumentsDoNotTearDownSiblingSessions() throws Exception {
        try (Fixture f = new Fixture()) {
            f.start();
            f.attach("sibling", "", "iframe");
            f.prepares.get("sibling").complete(null);
            int detached = 0;
            for (Throwable cause : List.of(
                    new AdBlockCosmetics.PickerException(AdBlockCosmetics.PickerException.Reason.STYLE_UNAVAILABLE, "no sheet"),
                    new CdpErrors.ProtocolException(-32000, "Cannot find context with specified id"),
                    new CdpErrors.ProtocolException(-32000, "No style sheet with given id found"))) {
                String id = "gone" + detached;
                f.attach(id, "", "iframe");
                f.prepares.get(id).complete(null);
                f.await(() -> f.targets.connected == 2);
                f.cleanups.put(id, AdBlockCosmetics.documentCleanup(
                        AdBlockFrameTargets.failed(new CompletionException(cause))).thenApply(ignored -> null));
                f.run(() -> f.targets.retire(id));
                int count = ++detached;
                f.await(() -> f.targets.released == count);
                assertEquals(0, f.aborts.get());
                assertEquals(1, f.targets.connected);
            }
            assertFalse(f.calls.contains("sibling:remove"));
        }
        for (Throwable error : List.of(new TimeoutException(),
                new CdpErrors.ProtocolException(-32000, "Internal error"))) {
            assertThrows(CompletionException.class,
                    () -> AdBlockCosmetics.documentCleanup(AdBlockFrameTargets.failed(error)).join());
        }
    }
}
