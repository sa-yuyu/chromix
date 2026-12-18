// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

/** A frame advances its value snapshot only after the bridge acknowledges delivery. */
final class ScriptValueSync {
    private final Map<String, JSONObject> snapshots = new HashMap<>();
    private long revision = -1;

    void invalidate() { revision = -1; }
    void reset() { snapshots.clear(); invalidate(); }
    boolean known(String id) { return snapshots.containsKey(id); }

    record Delta(long revision, JSONObject changes, Map<String, JSONObject> pending) {}

    Delta pending(ScriptStore store, java.util.Set<String> ids, java.util.function.Predicate<String> allowed) throws Exception {
        long current = store.valuesRevision();
        JSONObject changes = new JSONObject();
        Map<String, JSONObject> pending = new HashMap<>();
        if (current != revision) {
            for (String id : ids) if (allowed.test(id)) {
                JSONObject next = store.values(id);
                pending.put(id, next);
                changes.put(id, ScriptValues.difference(snapshots.get(id), next));
            }
        }
        // Retry skipped scripts on the next exchange, even if no other frame writes again.
        long delivered = pending.size() == ids.size() ? current : revision;
        return new Delta(delivered, changes, pending);
    }

    void acknowledge(long delivered, Map<String, JSONObject> pending) {
        revision = delivered;
        snapshots.putAll(pending);
    }

    void write(ScriptStore store, String scriptId, JSONObject set, JSONArray remove, JSONObject reply) throws Exception {
        long beforeRevision = store.valuesRevision();
        JSONObject saved = store.changeValues(scriptId, set, remove), patch = new JSONObject();
        for (java.util.Iterator<String> keys = set.keys(); keys.hasNext();) {
            String name = keys.next(); patch.put(name, saved.opt(name) == null ? JSONObject.NULL : saved.get(name));
        }
        for (int i = 0; i < remove.length(); i++) patch.put(remove.getString(i), JSONObject.NULL);
        reply.put("valuePatch", patch);
        // The reply covers only this write. Preserve unseen writes from other documents for the next diff.
        if (revision == beforeRevision && store.valuesRevision() == beforeRevision + 1
                && snapshots.containsKey(scriptId)) {
            snapshots.put(scriptId, saved);
            revision = beforeRevision + 1;
        }
    }
}
