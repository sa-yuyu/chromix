package io.github.chromix.script;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptEarlyCleanupTest {
    @Test public void missingFlushBlocksReadyEvenWhenScriptsAreRegistered() {
        var target = new ScriptEarlyRuntime.Target("", "");
        target.childDiscovery = CompletableFuture.completedFuture(new JSONObject());
        target.initialized = true;
        target.registrations.put("script", "registered");
        assertFalse(target.ready());
        assertTrue(target.needsRepair());
        target.pageFlushRegistration = "replacement";
        assertFalse(target.needsRepair());
        assertTrue(target.ready());
    }

    @Test public void childRegistrationFailureNeedsRepairWithoutRediscovery() {
        var target = new ScriptEarlyRuntime.Target("child", "");
        target.childDiscovery = CompletableFuture.completedFuture(new JSONObject());
        target.initialized = true;
        target.pageFlushRegistration = "flush";
        target.failure = "registration";
        assertTrue(target.needsRepair());
        assertFalse(target.discoveryFailed());
        assertFalse(target.ready());
        target.failure = null;
        assertTrue(target.ready());
    }

    @Test public void failedDiscoveryCanRecoverOnTheSameInitializedTarget() {
        for (String session : List.of("", "child")) {
            var target = new ScriptEarlyRuntime.Target(session, "");
            target.pageFlushRegistration = "flush";
            target.initialized = true;
            target.childDiscovery = new CompletableFuture<>();
            target.childDiscovery.completeExceptionally(new java.io.IOException("temporary"));
            assertTrue(target.discoveryFailed());
            assertFalse(target.ready());
            target.childDiscovery = new CompletableFuture<>();
            assertFalse(target.discoveryFailed());
            assertFalse(target.ready());
            target.childDiscovery.complete(new JSONObject());
            assertTrue(target.ready());
        }
    }

    @Test public void discoveryBeforeInitializationStillWaitsForRegistration() {
        var target = new ScriptEarlyRuntime.Target("iframe", "");
        target.pageFlushRegistration = "flush";
        target.childDiscovery = CompletableFuture.completedFuture(new JSONObject());
        assertFalse(target.ready());
        target.initialized = true;
        assertTrue(target.ready());
    }

    private record Call(String session, String method, Map<String, Object> arguments) { }

    @Test public void releasesRegistrationsAndResumesChildrenBeforeDetaching() {
        ScriptEarlyRuntime.Target root = new ScriptEarlyRuntime.Target("", "");
        ScriptEarlyRuntime.Target child = new ScriptEarlyRuntime.Target("iframe", "");
        ScriptEarlyRuntime.Target nested = new ScriptEarlyRuntime.Target("nested", "iframe");
        child.waitingForDebugger = nested.waitingForDebugger = true;
        for (ScriptEarlyRuntime.Target target : List.of(root, child, nested)) {
            target.registrations.put("script", target.session + "-script");
            target.pagePrimRegistration = target.session + "-prim";
            target.pageFlushRegistration = target.session + "-flush";
            target.anchorRegistration = target.session + "-anchor";
        }
        List<Call> calls = new ArrayList<>();
        ScriptEarlyRuntime.releaseTargets(List.of(root, child, nested), "wake", (session, method, arguments) -> {
            calls.add(new Call(session, method, arguments));
            return CompletableFuture.completedFuture(null);
        }).join();

        assertEquals("Runtime.runIfWaitingForDebugger", calls.get(0).method);
        assertEquals("Runtime.runIfWaitingForDebugger", calls.get(1).method);
        for (ScriptEarlyRuntime.Target target : List.of(root, child, nested)) {
            for (String suffix : List.of("-script", "-prim", "-flush", "-anchor"))
                assertTrue(calls.contains(new Call(target.session, "Page.removeScriptToEvaluateOnNewDocument",
                        Map.of("identifier", target.session + suffix))));
            assertTrue(calls.contains(new Call(target.session, "Runtime.removeBinding", Map.of("name", "wake"))));
            assertTrue(calls.contains(new Call(target.session, "Runtime.disable", Map.of())));
            assertTrue(calls.contains(new Call(target.session, "Page.disable", Map.of())));
        }
        int firstDetach = -1, lastRemoval = -1;
        for (int i = 0; i < calls.size(); i++) {
            if (calls.get(i).method.equals("Target.setAutoAttach") && firstDetach == -1) firstDetach = i;
            if (calls.get(i).method.equals("Page.removeScriptToEvaluateOnNewDocument")) lastRemoval = i;
        }
        assertTrue(lastRemoval < firstDetach);
        assertEquals(new Call("", "Target.setAutoAttach",
                Map.of("autoAttach", false, "waitForDebuggerOnStart", false, "flatten", true)), calls.get(calls.size() - 1));
    }

    @Test public void missingTargetAndWriterErrorsDoNotSkipOtherCleanup() {
        ScriptEarlyRuntime.Target root = new ScriptEarlyRuntime.Target("", "");
        ScriptEarlyRuntime.Target child = new ScriptEarlyRuntime.Target("gone", "");
        child.anchorRegistration = "old-anchor";
        root.registrations.put("script", "root-script");
        List<Call> calls = new ArrayList<>();
        ScriptEarlyRuntime.releaseTargets(List.of(root, child), "wake", (session, method, arguments) -> {
            calls.add(new Call(session, method, arguments));
            if (method.equals("Runtime.removeBinding")) throw new RejectedExecutionException();
            CompletableFuture<Object> response = new CompletableFuture<>();
            if (session.equals("gone")) response.completeExceptionally(new IllegalStateException("target detached"));
            else response.complete(null);
            return response;
        }).join();
        assertTrue(calls.contains(new Call("", "Page.removeScriptToEvaluateOnNewDocument", Map.of("identifier", "root-script"))));
        assertEquals("Target.setAutoAttach", calls.get(calls.size() - 1).method);
        assertEquals("", calls.get(calls.size() - 1).session);
    }

    @Test public void unresponsiveCommandDoesNotDelaySendingResumeAndDetach() {
        ScriptEarlyRuntime.Target child = new ScriptEarlyRuntime.Target("paused", "");
        child.waitingForDebugger = true;
        CompletableFuture<Void> slow = new CompletableFuture<>();
        List<String> methods = new ArrayList<>();
        CompletableFuture<Void> cleanup = ScriptEarlyRuntime.releaseTargets(List.of(child), "wake", (session, method, arguments) -> {
            methods.add(method);
            return method.equals("Runtime.removeBinding") ? slow : CompletableFuture.completedFuture(null);
        });
        assertFalse(cleanup.isDone());
        assertEquals("Runtime.runIfWaitingForDebugger", methods.get(0));
        assertEquals("Target.setAutoAttach", methods.get(methods.size() - 1));
        slow.completeExceptionally(new IllegalStateException("timeout"));
        cleanup.join();
    }

    @Test public void normalChildrenAreCleanedWithoutDebuggerResume() {
        ScriptEarlyRuntime.Target child = new ScriptEarlyRuntime.Target("running", "");
        ScriptEarlyRuntime.releaseTargets(List.of(child), "wake", (session, method, args) -> {
            assertNotEquals("Runtime.runIfWaitingForDebugger", method);
            if (method.equals("Target.setAutoAttach")) assertEquals(false, args.get("waitForDebuggerOnStart"));
            return CompletableFuture.completedFuture(null);
        }).join();
    }

    @Test public void targetWithoutCompletedInitializationStillReleasesAutoAttach() {
        ScriptEarlyRuntime.Target child = new ScriptEarlyRuntime.Target("new-iframe", "");
        List<String> methods = new ArrayList<>();
        ScriptEarlyRuntime.releaseTargets(List.of(child), "wake", (session, method, arguments) -> {
            methods.add(method);
            assertEquals("new-iframe", session);
            return CompletableFuture.completedFuture(null);
        }).join();
        assertFalse(methods.contains("Page.removeScriptToEvaluateOnNewDocument"));
        assertFalse(methods.contains("Runtime.runIfWaitingForDebugger"));
        assertTrue(methods.contains("Target.setAutoAttach"));
        assertTrue(ScriptEarlyRuntime.releaseTargets(List.of(), "wake", (session, method, args) -> {
            throw new AssertionError("empty cleanup must not send commands");
        }).isDone());
    }

    @Test public void appliesNativePagePrimAndFlushInheritance() {
        ScriptEarlyRuntime.Target inherited = new ScriptEarlyRuntime.Target("child-oopif", "");
        assertTrue(ScriptEarlyRuntime.applyInherited(inherited, Map.of(
                "__page_prim__", "id-prim",
                "__page_runtime__", "id-runtime",
                "__page_flush__", "id-flush",
                "__anchor__", "id-anchor",
                "announce-1", "id-script-1")));
        assertEquals("id-prim", inherited.pagePrimRegistration);
        assertEquals("id-runtime", inherited.pageRuntimeRegistration);
        assertEquals("id-flush", inherited.pageFlushRegistration);
        assertEquals("id-anchor", inherited.anchorRegistration);
        assertEquals("id-script-1", inherited.registrations.get("announce-1"));

        List<Call> calls = new ArrayList<>();
        ScriptEarlyRuntime.releaseTargets(List.of(inherited), "wake", (session, method, arguments) -> {
            calls.add(new Call(session, method, arguments));
            return CompletableFuture.completedFuture(null);
        }).join();
        assertTrue(calls.contains(new Call("child-oopif", "Page.removeScriptToEvaluateOnNewDocument",
                Map.of("identifier", "id-runtime"))));
    }

    @Test public void framesTrackDefaultContextsAndSessionDocumentsForLateInjection() {
        ScriptFrames frames = new ScriptFrames();
        frames.navigate("", "top", "", "loader-top", "https://example.test/", true);
        ScriptFrames.Document top = frames.document("top");
        assertNotNull(top);
        assertNull(frames.defaultContext(top));
        frames.created("", 1, "top", "u-iso", false);
        assertNull(frames.defaultContext(top));
        frames.created("", 2, "top", "u-def", true);
        assertEquals("u-def", frames.defaultContext(top).uniqueId);

        frames.navigate("child-s", "sub", "top", "loader-sub", "https://sub.test/", false);
        ScriptFrames.Document sub = frames.document("sub");
        assertNotNull(sub);
        assertTrue(frames.liveDocument(sub));
        assertEquals(List.of(top), frames.sessionDocuments(""));
        assertEquals(List.of(sub), frames.sessionDocuments("child-s"));

        frames.detached("child-s", "sub", true);
        assertFalse(frames.liveDocument(sub));
        assertTrue(frames.sessionDocuments("child-s").isEmpty());
    }

    @Test public void valuesOnlyRefreshDefersBrieflyWhileConfigChangesApplyImmediately() {
        assertTrue(ScriptEarlyRuntime.shouldDeferValuesRefresh(false, true, 0L));
        assertTrue(ScriptEarlyRuntime.shouldDeferValuesRefresh(false, true, ScriptEarlyRuntime.VALUES_REFRESH_DEBOUNCE_MS - 1));
        assertFalse(ScriptEarlyRuntime.shouldDeferValuesRefresh(false, true, ScriptEarlyRuntime.VALUES_REFRESH_DEBOUNCE_MS));
        assertFalse(ScriptEarlyRuntime.shouldDeferValuesRefresh(true, true, 0L));
        assertFalse(ScriptEarlyRuntime.shouldDeferValuesRefresh(false, false, 0L));
    }

    @Test public void preparationFailurePreventsRetryStormsForWritersAndDeterministicErrors() {
        assertFalse(ScriptEarlyRuntime.canRetryPreparation(false, 0L, 10_000L));
        assertFalse(ScriptEarlyRuntime.canRetryPreparation(true, 10_000L, 9_999L));
        assertTrue(ScriptEarlyRuntime.canRetryPreparation(true, 10_000L, 10_000L));

        assertFalse(ScriptEarlyRuntime.shouldRefreshForWriters(false, false, 0L, 0L, 10_000L));
        assertFalse(ScriptEarlyRuntime.shouldRefreshForWriters(false, true, 10_500L, 0L, 10_000L));
        assertTrue(ScriptEarlyRuntime.shouldRefreshForWriters(false, true, 10_000L, 0L, 10_000L));
        assertTrue(ScriptEarlyRuntime.shouldRefreshForWriters(true, false, Long.MAX_VALUE, 0L, 10_000L));
        assertFalse(ScriptEarlyRuntime.shouldRefreshForWriters(true, true, 10_000L, 10_300L, 10_000L));
    }
}
