// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** A frame advances its value snapshot only after the bridge acknowledges delivery. */
final class ScriptValueSync {
    private final Map<String, JSONObject> snapshots = new HashMap<>();
    private final Map<JSONObject, Long> confirmations = new LinkedHashMap<>();
    private long revision = -1;
    private final boolean enabled;
    private final String injectedId;
    private long injectedRevision;

    ScriptValueSync() { this(null, -1); }

    ScriptValueSync(ScriptStore.Entry entry, long injectedRevision) {
        enabled = entry == null || entry.script.usesValues;
        injectedId = entry == null ? null : entry.id;
        this.injectedRevision = injectedRevision;
    }

    void invalidate() { revision = injectedRevision = -1; }
    void reset() { snapshots.clear(); invalidate(); }
    boolean known(String id) { return snapshots.containsKey(id); }

    void awaitPublication(JSONObject reply, long written) { confirmations.put(reply, written); }
    boolean awaitingPublication() { return !confirmations.isEmpty(); }
    boolean expire(JSONObject reply) { return confirmations.remove(reply) != null; }

    void cancelPublication(Consumer<JSONObject> cancelTimeout) {
        confirmations.keySet().forEach(cancelTimeout);
        confirmations.clear();
    }

    void publish(long installed, Consumer<JSONObject> deliver) {
        var it = confirmations.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            if (entry.getValue() > installed) break;
            JSONObject reply = entry.getKey();
            it.remove();
            deliver.accept(reply);
        }
    }

    record Delta(long revision, JSONObject changes, Map<String, JSONObject> pending) {}

    Delta pending(ScriptStore store, java.util.Set<String> ids, java.util.function.Predicate<String> allowed) throws Exception {
        long current = store.valuesRevision();
        JSONObject changes = new JSONObject();
        Map<String, JSONObject> pending = new HashMap<>();
        // The renderer skips keys with outstanding writes. Keep peer changes pending until
        // the exchange that delivers the write acknowledgements before applying the diff.
        if (enabled && !awaitingPublication() && current != revision) {
            for (String id : ids) if (allowed.test(id)) {
                JSONObject next = store.values(id);
                pending.put(id, next);
                // Keep a baseline for later peer diffs even when this registration
                // already delivered the data. A retired registration can arrive late.
                if (current == injectedRevision && id.equals(injectedId) && current == store.valuesRevision()) continue;
                changes.put(id, ScriptValues.difference(snapshots.get(id), next));
            }
        }
        // Retry skipped scripts on the next exchange, even if no other frame writes again.
        long delivered = pending.size() == ids.size() ? current : revision;
        return new Delta(delivered, changes, pending);
    }

    void acknowledge(long delivered, Map<String, JSONObject> pending) {
        if (injectedId != null && pending.containsKey(injectedId)) injectedRevision = -1;
        revision = delivered;
        snapshots.putAll(pending);
    }

    void write(ScriptStore store, String scriptId, JSONObject set, JSONArray remove, JSONObject reply) throws Exception {
        long beforeRevision = store.valuesRevision();
        JSONObject patch = store.changeValues(scriptId, set, remove);
        reply.put("valuePatch", patch);
        // The renderer applies this reply before the next diff. Mirror only its keys:
        // the store may contain peer changes this frame has never seen.
        JSONObject snapshot = snapshots.get(scriptId);
        if (snapshot == null) return; // The next exchange sends a full snapshot.
        for (var keys = patch.keys(); keys.hasNext();) {
            String name = keys.next();
            if (patch.isNull(name)) snapshot.remove(name);
            else snapshot.put(name, patch.get(name));
        }
        if (revision == beforeRevision && store.valuesRevision() == beforeRevision + 1) {
            revision = beforeRevision + 1;
        }
    }
}
