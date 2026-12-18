// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.os.Handler;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.CdpTargets;
import io.github.chromix.core.IframeAttachPolicy;
import io.github.chromix.core.ScriptDevTools;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.script.ScriptEarlyRuntime.Connection;
import io.github.chromix.script.ScriptEarlyRuntime.Target;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Owns recursive discovery and the bounded release of attached child targets. */
final class ScriptChildTargets {
    private static final int IFRAME_WAIT_MS = 500;
    private final Connection connection;
    private final Handler main;
    private final ExecutorService preparation;

    ScriptChildTargets(Connection connection, Handler main, ExecutorService preparation) {
        this.connection = connection;
        this.main = main;
        this.preparation = preparation;
    }

    void discoverChildren(Target target, ScriptDevTools cdp) {
        // Child attachment events can arrive before this command is acknowledged.
        // Let other sessions register while Chrome finishes discovering descendants.
        var options = new java.util.HashMap<>(IframeAttachPolicy.ENABLE);
        target.pauseChildren = connection.earlyFrames();
        if (target.pauseChildren) {
            // Chrome may pause dedicated workers even when the target filter hides them.
            // Receive their attachment so attached() can resume them without injecting scripts.
            options.put("waitForDebuggerOnStart", true);
            options.put("filter", List.of(Map.of("type", "iframe", "exclude", false),
                    Map.of("type", "worker", "exclude", false), Map.of("exclude", true)));
        }
        var discovery = cdp.commandAsync(target.session, "Target.setAutoAttach",
                new JSONObject(options), 10000, false);
        target.childDiscovery = discovery;
        discovery.whenComplete((response, error) -> main.post(() -> {
            if (connection.disposed || connection.client != cdp || connection.targets.get(target.session) != target
                    || target.childDiscovery != discovery) return;
            if (error == null) {
                connection.notifyIfReady(cdp);
                return;
            }
            if (!target.session.isEmpty() && CdpErrors.isGoneTarget(error)) {
                connection.evictTarget(target);
                return;
            }
            // Discovery is retried independently of Page/Runtime initialization.
            if (target.session.isEmpty()) connection.failure = "跨进程 iframe 自动连接不可用：" + CdpErrors.message(error);
            connection.retryAfter = System.currentTimeMillis() + ScriptEarlyRuntime.reconnectBackoffMs(false, false, ++connection.disconnectStreak);
            connection.revision = -1;
        }));
    }

    private void resume(Target target, ScriptDevTools cdp) {
        if (!target.claimResume() || cdp.isClosed()) return;
        cdp.commandAsync(target.session, "Runtime.runIfWaitingForDebugger",
                new JSONObject(), 1500, false).whenComplete((v, error) -> {
            if (error != null && !CdpErrors.isGoneTarget(error))
                cdp.close("iframe 恢复失败：" + CdpErrors.message(error));
        });
    }

    void attached(JSONObject params, String parent) throws Exception {
        CdpTargets.Attachment attachment = CdpTargets.attached(parent, params);
        if (attachment == null) return;
        String session = attachment.session();
        ScriptDevTools cdp = connection.client;
        if (cdp == null) return; // An idle teardown already owns and closes the previous socket.
        Target target = new Target(session, parent);
        target.waitingForDebugger = attachment.paused();
        if (!attachment.iframe() || !connection.needed()) {
            resume(target, cdp);
            return;
        }
        Runnable release = () -> resume(target, cdp);
        boolean scheduled = false;
        try {
            // Native inheritance only needs Page.enable queued. Pure CDP needs registration replies.
            target.initialPageEnable = cdp.commandAsync(session, "Page.enable", new JSONObject(), 10000, false);
            ScriptEarlyRuntime.applyInherited(target, NativeDevToolsBridge.takeInherited(session));
            boolean wait = target.waitingForDebugger && !target.nativelyInherited && connection.earlyFrames();
            if (!wait || !main.postDelayed(release, IFRAME_WAIT_MS)) release.run();
            connection.targets.put(session, target);
            discoverChildren(target, cdp);
            preparation.execute(() -> {
                try {
                    synchronized (connection.registrationLock) {
                        if (connection.disposed || connection.client != cdp || connection.targets.get(session) != target || !connection.needed()) return;
                        if (!target.initialized) connection.initialize(target);
                    }
                    main.post(() -> connection.notifyIfReady(cdp));
                } catch (Exception error) {
                    if (connection.client == cdp && connection.targets.get(session) == target) {
                        if (CdpErrors.isAlreadyRemoved(error)) {
                            connection.evictTarget(target);
                        } else {
                            target.failure = "iframe 预注册失败：" + CdpErrors.message(error);
                            connection.revision = -1;
                        }
                    }
                } finally {
                    if (wait) {
                        main.removeCallbacks(release);
                        release.run();
                    }
                }
            });
            scheduled = true;
        } finally {
            // Setup or submission may fail before the worker takes responsibility.
            if (!scheduled) {
                main.removeCallbacks(release);
                release.run();
            }
        }
    }

    void detached(String session) {
        Set<String> removed = CdpTargets.subtree(session, connection.targets.values());
        for (String id : removed) { connection.targets.remove(id); connection.frames.clearSession(id); }
        ScriptDevTools cdp = connection.client;
        if (cdp != null) cdp.sessionsDetached(removed);
        connection.prune();
        main.post(() -> connection.notifyIfReady(cdp));
    }
}
