package io.github.chromix.adblock;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockScriptletsTest {
    @Test public void partialCleanupFailureStillAttemptsEveryRegistration() {
        List<String> ids = new ArrayList<>(List.of("main", "isolated")), attempted = new ArrayList<>();
        CompletableFuture<Void> result = AdBlockScriptlets.removeAll(ids, id -> {
            attempted.add(id);
            if (id.equals("main")) throw new IllegalStateException("writer closed");
            return CompletableFuture.completedFuture(null);
        }, Runnable::run);
        assertThrows(CompletionException.class, result::join);
        assertEquals(List.of("main", "isolated"), attempted);
        assertEquals(List.of("main"), ids);
    }
    @Test public void unfinishedRemovalDoesNotDelaySendingOthersAndOnlyAcknowledgedIdsDisappear() {
        List<String> ids = new ArrayList<>(List.of("main", "isolated")), attempted = new ArrayList<>();
        CompletableFuture<Void> delayed = new CompletableFuture<>();
        CompletableFuture<Void> result = AdBlockScriptlets.removeAll(ids, id -> {
            attempted.add(id);
            return id.equals("main") ? delayed : CompletableFuture.completedFuture(null);
        }, Runnable::run);
        assertEquals(List.of("main", "isolated"), attempted);
        assertEquals(List.of("main"), ids); assertFalse(result.isDone());
        delayed.complete(null); result.join(); assertTrue(ids.isEmpty());
    }
    @Test public void rejectedProtocolResponseCanBeRetriedWithoutRemovingConfirmedIdsAgain() {
        List<String> ids = new ArrayList<>(List.of("main", "isolated"));
        CompletableFuture<Void> rejected = new CompletableFuture<>(); rejected.completeExceptionally(new IllegalStateException("timeout"));
        assertThrows(CompletionException.class, () -> AdBlockScriptlets.removeAll(ids,
                id -> id.equals("main") ? rejected : CompletableFuture.completedFuture(null), Runnable::run).join());
        assertEquals(List.of("main"), ids);
        AdBlockScriptlets.removeAll(ids, id -> { assertEquals("main", id); return CompletableFuture.completedFuture(null); }, Runnable::run).join();
        assertTrue(ids.isEmpty());
    }
    @Test public void emptyCleanupRequiresNoProtocolCommand() {
        AdBlockScriptlets.removeAll(new ArrayList<>(), id -> { throw new AssertionError(); }, Runnable::run).join();
    }
    @Test public void lateRemovalKeepsNewRegistrationWithReusedRendererId() {
        List<String> ids = new ArrayList<>(List.of("4"));
        CompletableFuture<Void> reply = new CompletableFuture<>();
        CompletableFuture<Void> removed = AdBlockScriptlets.removeAll(ids, id -> reply, Runnable::run);
        ids.add("4");
        reply.complete(null);
        removed.join();
        assertEquals(List.of("4"), ids);
    }
    @Test public void alreadyRemovedSessionOrIdentifierErrorsDropStaleIdsCleanly() {
        List<String> ids = new ArrayList<>(List.of("gone-session", "stale-id", "missing-binding"));
        CompletableFuture<Void> goneSession = new CompletableFuture<>();
        goneSession.completeExceptionally(new java.io.IOException("Chrome 拒绝协议调用（-32001: Session with given id not found）"));
        CompletableFuture<Void> staleId = new CompletableFuture<>();
        staleId.completeExceptionally(new java.io.IOException("Chrome 拒绝协议调用（-32000: Invalid identifier）"));
        CompletableFuture<Void> missingBinding = new CompletableFuture<>();
        missingBinding.completeExceptionally(new java.io.IOException("Chrome 拒绝协议调用（-32000: Binding does not exist）"));
        AdBlockScriptlets.removeAll(ids, id -> switch (id) {
            case "gone-session" -> goneSession;
            case "stale-id" -> staleId;
            default -> missingBinding;
        }, Runnable::run).join();
        assertTrue(ids.isEmpty());
    }
    @Test public void unchangedOrEmptyScriptletProgramsReuseExistingRegistrations() throws Exception {
        JSONObject enabledA = new JSONObject().put("enabled", true).put("disabledSites", new JSONArray());
        JSONObject enabledB = new JSONObject().put("enabled", true).put("disabledSites", new JSONArray().put("example.com"));
        JSONObject disabled = new JSONObject().put("enabled", false);
        String sigA = AdBlockScriptlets.configSignature(enabledA);
        String sigB = AdBlockScriptlets.configSignature(enabledB);
        String sigDisabled = AdBlockScriptlets.configSignature(disabled);

        assertFalse(AdBlockScriptlets.canReuseRegistrations(false, "", "", sigA, "", "", sigA, 0));
        assertTrue(AdBlockScriptlets.canReuseRegistrations(true, "", "", sigA, "", "", sigA, 0));
        assertTrue(AdBlockScriptlets.canReuseRegistrations(true, "", "", sigA, "", "", sigDisabled, 0));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "", "", sigA, "", "", sigA, 1));
        assertTrue(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "m()", "", sigA, 1));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "m()", "", sigB, 1));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "n()", "", sigA, 1));
        assertFalse(AdBlockScriptlets.canReuseRegistrations(true, "m()", "", sigA, "m()", "", sigA, 0));
    }
    @Test public void reconnectBackoffStepsUpAndPreservesStartupFastPath() {
        assertEquals(500L, AdBlockService.reconnectDelayMs(1, 5_000L, true));
        assertEquals(500L, AdBlockService.reconnectDelayMs(3, 14_999L, true));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(3, 15_000L, true));
        assertEquals(300L, AdBlockService.reconnectDelayMs(1, 5_000L, false));
        assertEquals(1500L, AdBlockService.reconnectDelayMs(2, 5_000L, false));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(3, 5_000L, false));
        assertEquals(5000L, AdBlockService.reconnectDelayMs(8, 20_000L, false));
    }
}
