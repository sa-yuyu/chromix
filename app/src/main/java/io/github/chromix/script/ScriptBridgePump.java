// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.os.Handler;
import io.github.chromix.script.ScriptEngine.Instance;
import io.github.chromix.script.ScriptEngine.PendingCookieRead;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Main-thread scheduler. Only an acknowledged exchange can retire its snapshot of pending replies. */
final class ScriptBridgePump {
    private final ScriptEngine engine;
    private final Handler main;
    private final ScriptStore store;
    private final ScriptRequests requests;
    private final ScriptDiagnostics diagnostics;

    ScriptBridgePump(ScriptEngine engine, Handler main, ScriptStore store, ScriptRequests requests, ScriptDiagnostics diagnostics) {
        this.engine = engine;
        this.main = main;
        this.store = store;
        this.requests = requests;
        this.diagnostics = diagnostics;
    }

    static long delayMs(boolean wakePending, boolean bridge, boolean buffered, boolean hidden, boolean busy) {
        if (wakePending) return 0;
        if (!bridge) return 5000;
        if (buffered) return 0;
        if (hidden) return 2500;
        return busy ? 100 : 1000;
    }

    void clearPump(Instance instance) {
        if (instance.scheduledPump != null) main.removeCallbacks(instance.scheduledPump);
        instance.scheduledPump = null; instance.exchanging = false; instance.wakePending = false;
    }

    private void schedulePump(Instance instance, int epoch, long delay) {
        if (!instance.active(epoch)) return;
        if (instance.scheduledPump != null) main.removeCallbacks(instance.scheduledPump);
        instance.scheduledPump = () -> { instance.scheduledPump = null; pump(instance, epoch); };
        main.postDelayed(instance.scheduledPump, delay);
    }

    void wake(Instance instance) {
        if (instance.exchanging) instance.wakePending = true;
        else schedulePump(instance, instance.epoch, 0);
    }

    void pump(Instance instance, int epoch) {
        if (!instance.active(epoch)) return;
        if (!store.allowed("global")) { engine.stopInstance(instance); return; }
        if (!engine.currentInstance(instance)) { engine.suspendInstance(instance); return; }
        if (instance.exchanging) return;
        if (instance.scheduledPump != null) main.removeCallbacks(instance.scheduledPump);
        instance.scheduledPump = null;
        instance.exchanging = true;
        try {
            if (!instance.bridge) {
                exchange(instance, epoch, -1, new JSONObject(), java.util.Collections.emptyList());
                return;
            }
            requests.drain(instance);
            ScriptValueSync.Delta delta = instance.values.pending(store, instance.sources.keySet(),
                    id -> engine.authorized(instance, id) != null);
            java.util.List<JSONObject> delivered = new java.util.ArrayList<>(instance.replies);
            java.util.List<PendingCookieRead> deliveredCookies = new java.util.ArrayList<>(instance.pendingCookieReads);
            for (PendingCookieRead pending : deliveredCookies) {
                delivered.add(engine.materializeCookieRead(instance, pending));
            }
            exchange(instance, epoch, delta.revision(), delta.changes(), delivered, deliveredCookies, delta.pending());
        } catch (Exception failure) { diagnostics.instanceError(instance, "脚本通信失败"); engine.stopInstance(instance); }
    }

    private void exchange(Instance instance, int epoch, long revision, JSONObject changes,
            java.util.List<JSONObject> delivered) throws Exception {
        exchange(instance, epoch, revision, changes, delivered, java.util.Collections.emptyList(), java.util.Collections.emptyMap());
    }

    private void exchange(Instance instance, int epoch, long revision, JSONObject changes,
            java.util.List<JSONObject> delivered, java.util.List<PendingCookieRead> deliveredCookies,
            Map<String, JSONObject> snapshots) throws Exception {
        JSONArray replies = new JSONArray(delivered);
        JSONArray fullValues = new JSONArray();
        for (String id : snapshots.keySet()) {
            if (changes.has(id) && !instance.values.known(id)) fullValues.put(id);
        }
        JSONArray arguments = new JSONArray().put(instance.token).put(replies).put(changes).put(instance.batch).put(true).put(fullValues);
        long policyRevision = store.scriptConfigurationRevision();
        ScriptBridgeWire.exchange(instance.token, Long.toString(++instance.wireSequence), arguments,
                (method, args, callback) -> {
                    if (instance.epoch != epoch || !engine.currentInstance(instance)) { callback.accept(null); return; }
                    if (store.scriptConfigurationRevision() != policyRevision) { callback.accept(null); return; }
                    engine.evaluateBridge(instance, method, args, true, callback);
                }, value -> {
            if (!instance.active(epoch)) return;
            instance.exchanging = false;
            if (!engine.currentInstance(instance)) { engine.suspendInstance(instance); return; }
            if (value == null) {
                // The renderer may already have applied the diff, even if its reply was lost.
                // A later change back to the old value would disappear from the next diff.
                instance.values.reset();
                // Hidden/frozen renderers may not answer in five seconds. Retain replies and
                // the last batch acknowledgement so requests can be replayed on recovery.
                ScriptDiagnostics.missed(instance);
                schedulePump(instance, epoch, 1000);
                return;
            }
            try {
                JSONObject result = value instanceof String ? new JSONObject((String) value) : null;
                if (result == null || !instance.token.equals(result.optString("token"))) { engine.stopInstance(instance); return; }
                instance.transfers.acknowledge(delivered);
                instance.replies.removeAll(delivered);
                instance.pendingCookieReads.removeAll(deliveredCookies);
                instance.values.acknowledge(revision, snapshots);
                ScriptDiagnostics.acknowledged(instance, result);
                JSONArray incoming = result.getJSONArray("requests");
                if (incoming.length() > 16) throw new IllegalArgumentException("Too many bridge operations");
                if (instance.bridge) for (int i = 0; i < incoming.length(); i++) requests.handle(instance, incoming.getJSONObject(i));
                long batch = result.getLong("batch");
                if (batch > instance.batch) diagnostics.record(instance, result);
                instance.batch = batch;
                boolean hasOutbound = !instance.replies.isEmpty() || !instance.pendingCookieReads.isEmpty();
                // Throttle background polling only when there is nothing ready to deliver.
                boolean buffered = hasOutbound || instance.transfers.ready();
                boolean busy = incoming.length() > 0 || instance.transfers.busy();
                long delay = delayMs(instance.wakePending, instance.bridge, buffered, result.optBoolean("hidden"), busy);
                instance.wakePending = false;
                schedulePump(instance, epoch, delay);
            } catch (Exception failure) { diagnostics.instanceError(instance, "脚本通信中断，请刷新页面"); engine.stopInstance(instance); }
        });
    }
}
