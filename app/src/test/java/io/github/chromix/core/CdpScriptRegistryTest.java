// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class CdpScriptRegistryTest {
    @Test public void mainWorldAndIsolatedWorldKeepSeparateExecutionPolicies() throws Exception {
        JSONObject main = CdpScriptRegistry.parameters("page()", "", false);
        JSONObject isolated = CdpScriptRegistry.parameters("anchor()", "private", true);
        assertFalse(main.has("worldName"));
        assertFalse(main.getBoolean("runImmediately"));
        assertEquals("private", isolated.getString("worldName"));
        assertTrue(isolated.getBoolean("runImmediately"));
        assertThrows(IllegalStateException.class, () -> CdpScriptRegistry.identifier(new JSONObject()));
        assertThrows(IllegalStateException.class, () -> CdpScriptRegistry.identifier(
                new JSONObject().put("identifier", JSONObject.NULL)));
    }

    @Test public void partialCleanupFailureStillAttemptsEveryRegistration() {
        List<String> ids = new ArrayList<>(List.of("main", "isolated")), attempted = new ArrayList<>();
        CompletableFuture<Void> result = CdpScriptRegistry.removeAll(ids, id -> {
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
        CompletableFuture<Void> result = CdpScriptRegistry.removeAll(ids, id -> {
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
        assertThrows(CompletionException.class, () -> CdpScriptRegistry.removeAll(ids,
                id -> id.equals("main") ? rejected : CompletableFuture.completedFuture(null), Runnable::run).join());
        assertEquals(List.of("main"), ids);
        CdpScriptRegistry.removeAll(ids, id -> { assertEquals("main", id); return CompletableFuture.completedFuture(null); }, Runnable::run).join();
        assertTrue(ids.isEmpty());
    }
    @Test public void emptyCleanupRequiresNoProtocolCommand() {
        CdpScriptRegistry.removeAll(new ArrayList<>(), id -> { throw new AssertionError(); }, Runnable::run).join();
    }
    @Test public void lateRemovalKeepsNewRegistrationWithReusedRendererId() {
        List<String> ids = new ArrayList<>(List.of("4"));
        CompletableFuture<Void> reply = new CompletableFuture<>();
        CompletableFuture<Void> removed = CdpScriptRegistry.removeAll(ids, id -> reply, Runnable::run);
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
        CdpScriptRegistry.removeAll(ids, id -> switch (id) {
            case "gone-session" -> goneSession;
            case "stale-id" -> staleId;
            default -> missingBinding;
        }, Runnable::run).join();
        assertTrue(ids.isEmpty());
    }
}
