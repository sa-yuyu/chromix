// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import org.json.JSONException;
import org.json.JSONObject;

/** Commands for one flattened session. Owners commit IDs on their own queue after checking liveness. */
public record CdpScriptRegistry(CdpClient client, String session) {
    static final String ADD = "Page.addScriptToEvaluateOnNewDocument";
    public static final String REMOVE = "Page.removeScriptToEvaluateOnNewDocument";

    public static JSONObject parameters(String source, String world, boolean runImmediately) {
        try {
            JSONObject params = new JSONObject().put("source", source).put("runImmediately", runImmediately);
            if (world != null && !world.isEmpty()) params.put("worldName", world);
            return params;
        } catch (JSONException failure) { throw new IllegalArgumentException(failure); }
    }

    public static String optionalIdentifier(JSONObject reply) {
        return reply == null || reply.isNull("identifier") ? "" : reply.optString("identifier");
    }

    public static String identifier(JSONObject reply) {
        String id = optionalIdentifier(reply);
        if (id.isEmpty()) throw new IllegalStateException("脚本注册未获确认");
        return id;
    }

    public String add(JSONObject params) throws Exception {
        return identifier(client.command(session, ADD, params));
    }

    public CompletableFuture<JSONObject> addAsync(JSONObject params, long timeoutMs, boolean closeOnTimeout,
                                                  Runnable onWritten) {
        // Return the original future so cancellation still reaches the writer.
        return client.commandAsync(session, ADD, params, timeoutMs, closeOnTimeout, onWritten);
    }

    private static JSONObject removal(String id) {
        try { return new JSONObject().put("identifier", id); }
        catch (JSONException failure) { throw new IllegalArgumentException(failure); }
    }

    public void remove(String id) throws Exception {
        client.command(session, REMOVE, removal(id));
    }

    public CompletableFuture<JSONObject> removeAsync(String id, long timeoutMs, boolean closeOnTimeout) {
        return client.commandAsync(session, REMOVE, removal(id), timeoutMs, closeOnTimeout);
    }

    public CompletableFuture<Void> removeAll(List<String> ids, long timeoutMs, Executor loop) {
        return removeAll(ids, id -> removeAsync(id, timeoutMs, false), loop);
    }

    // Keep unconfirmed IDs for retry even if other removals succeeded.
    static CompletableFuture<Void> removeAll(List<String> registrations,
            java.util.function.Function<String, CompletableFuture<?>> remove, Executor loop) {
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (String id : new ArrayList<>(registrations)) {
            try {
                pending.add(remove.apply(id).handleAsync((ignored, err) -> {
                    if (err == null || CdpErrors.isAlreadyRemoved(err)) {
                        registrations.remove(id);
                        return null;
                    }
                    throw err instanceof CompletionException ce ? ce : new CompletionException(err);
                }, loop));
            } catch (RuntimeException failure) {
                if (CdpErrors.isAlreadyRemoved(failure)) {
                    registrations.remove(id);
                } else {
                    CompletableFuture<Void> rejected = new CompletableFuture<>();
                    rejected.completeExceptionally(failure); pending.add(rejected);
                }
            }
        }
        return CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0]));
    }
}
