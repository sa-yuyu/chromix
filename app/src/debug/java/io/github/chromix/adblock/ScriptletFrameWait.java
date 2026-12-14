// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpTargets;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.ScriptDevTools;
import io.github.chromix.host.NativeDevToolsBridge.ScriptSpec;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Debug Scriptlet self-test only. Never change the filtering client's worker policy. */
final class ScriptletFrameWait {
    // Blink sets pause_child_workers_on_start_ before TargetHandler filters attachments.
    // Keep dedicated workers visible solely to release them, including in nested frames.
    private static final Map<String, Object> WAIT_TARGETS = Map.of(
            "autoAttach", true, "flatten", true, "waitForDebuggerOnStart", true,
            "filter", List.of(Map.of("type", "iframe", "exclude", false),
                    Map.of("type", "worker", "exclude", false), Map.of("exclude", true)));
    // A congested filtering queue must not block the fail-open timer.
    private final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(
            task -> ReloadWorkers.thread(task, "Adblock-test-wait"));
    private final ScriptDevTools client;
    private volatile List<ScriptSpec> scripts = List.of();
    private final Map<String, CdpTargets.Attachment> sessions = new HashMap<>();

    static ScriptletFrameWait open(int tabId) throws Exception {
        ScriptletFrameWait wait = new ScriptletFrameWait(tabId);
        try {
            wait.client.command("Target.setAutoAttach", new JSONObject(WAIT_TARGETS));
            return wait;
        } catch (Exception e) { wait.close(); throw e; }
    }

    private ScriptletFrameWait(int tabId) throws Exception {
        client = new ScriptDevTools(tabId, this::receive, ignored -> loop.shutdownNow());
    }

    void update(List<ScriptSpec> specs) { scripts = List.copyOf(specs); }

    private void receive(JSONObject message) {
        String method = message.optString("method");
        if (!method.startsWith("Target.") && !method.equals("Inspector.detached")) return;
        long start = System.nanoTime();
        try { loop.execute(() -> {
            try { event(message, start); }
            catch (RuntimeException failure) { close(); }
        }); }
        catch (RejectedExecutionException e) { close(); }
    }

    private void event(JSONObject message, long start) {
        if (client.isClosed()) return;
        String method = message.optString("method"), parent = message.optString("sessionId");
        JSONObject params = message.optJSONObject("params");
        if (params == null) return;
        String removed = CdpTargets.detached(method, parent, params);
        if (!removed.isEmpty()) {
            Set<String> ids = CdpTargets.subtree(removed, sessions.values());
            ids.forEach(sessions::remove);
            client.sessionsDetached(ids);
            return;
        }
        if (!method.equals("Target.attachedToTarget")) return;
        CdpTargets.Attachment child = CdpTargets.attached(parent, params);
        if (child == null) { close(); return; }
        if ("worker".equals(child.type())) {
            if (child.paused()) {
                client.commandAsync(child.session(), "Runtime.runIfWaitingForDebugger", new JSONObject(), 100, true)
                        .whenComplete((v, error) -> {
                            if (error == null) android.util.Log.i("ChromixFrameWait", "worker paused=true resumed=true");
                            else if (!CdpErrors.isGoneTarget(error)) close();
                        });
            }
            return;
        }
        if (sessions.size() >= 48) { close(); return; }
        if (sessions.putIfAbsent(child.session(), child) != null) return;
        if (!child.iframe() || child.targetId().isEmpty()) {
            android.util.Log.w("ChromixFrameWait", "unexpected target");
            close(); return;
        }
        // Keep Page.enable, all preloads, recursive discovery and resume on one writer.
        // Do not await renderer replies while its execution is suspended.
        List<ScriptSpec> snapshot = scripts;
        if (child.paused() && !snapshot.isEmpty()) {
            client.commandAsync(child.session(), "Page.enable", new JSONObject(), 1000, false);
            for (ScriptSpec spec : snapshot) {
                Map<String, Object> preload = new HashMap<>();
                preload.put("source", spec.source);
                if (!spec.worldName.isEmpty()) preload.put("worldName", spec.worldName);
                client.commandAsync(child.session(), "Page.addScriptToEvaluateOnNewDocument",
                        new JSONObject(preload), 1000, false);
            }
        }
        CompletableFuture<Void> written = new CompletableFuture<>();
        client.commandAsync(child.session(), "Target.setAutoAttach", new JSONObject(WAIT_TARGETS),
                1000, false, () -> written.complete(null)).whenComplete((v, error) -> {
                    if (error != null) written.completeExceptionally(error);
                });
        if (!child.paused()) return;
        long remaining = TimeUnit.MILLISECONDS.toNanos(100) - (System.nanoTime() - start);
        var deadline = loop.schedule(this::close, Math.max(0, remaining), TimeUnit.NANOSECONDS);
        written.whenCompleteAsync((v, error) -> {
            if (client.isClosed() || sessions.get(child.session()) != child) { deadline.cancel(false); return; }
            android.util.Log.i("ChromixFrameWait", "waitUs=" + (System.nanoTime() - start) / 1000
                    + " ready=" + (error == null && !snapshot.isEmpty()) + " nested=" + !parent.isEmpty());
            client.commandAsync(child.session(), "Runtime.runIfWaitingForDebugger", new JSONObject(), 500, true,
                    () -> deadline.cancel(false)).whenComplete((ignored, failure) -> {
                        deadline.cancel(false);
                        if (failure != null && !CdpErrors.isGoneTarget(failure)) close();
                    });
        }, loop);
    }

    void close() { client.close(); loop.shutdownNow(); }
}
