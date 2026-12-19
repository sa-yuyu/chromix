// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Owned by the store lock. Only detached JSON and immutable text leave the store. */
final class ScriptValueBatch {
    private final JSONObject entries = new JSONObject();
    long totalBytes;
    private String serialized;

    static ScriptValueBatch empty() { return new ScriptValueBatch(); }

    static ScriptValueBatch stored(JSONObject values) throws JSONException {
        ScriptValueBatch batch = empty();
        batch.replay(values);
        return batch;
    }

    // Stored strings are already normalized. A null patch entry deletes a key.
    void replay(JSONObject patch) throws JSONException {
        for (var keys = patch.keys(); keys.hasNext();) {
            String key = keys.next();
            String raw = patch.isNull(key) ? null : patch.getString(key);
            String previous = (String) entries.opt(key);
            if (previous != null) totalBytes -= ScriptValues.entryBytes(key, previous);
            if (raw == null || ScriptValues.UNDEFINED.equals(raw)) entries.remove(key);
            else {
                entries.put(key, raw);
                totalBytes += ScriptValues.entryBytes(key, raw);
            }
        }
        serialized = null;
    }

    int size() { return entries.length(); }

    String text() {
        if (serialized == null) serialized = entries.toString();
        return serialized;
    }

    JSONObject json() throws JSONException {
        JSONObject result = new JSONObject();
        for (var keys = entries.keys(); keys.hasNext();) {
            String key = keys.next();
            result.put(key, entries.get(key));
        }
        return result;
    }

    record Edit(JSONObject patch, long bytes, boolean changed) {}

    // Prepare the exact acknowledgement, including no-ops and explicit deletions.
    // The live entries must remain untouched until SQLite has committed.
    Edit plan(JSONObject set, JSONArray remove) throws Exception {
        JSONObject patch = new JSONObject();
        if (set != null) {
            for (var keys = set.keys(); keys.hasNext();) {
                String key = keys.next();
                String raw = ScriptValues.validateEntry(key, set.get(key));
                patch.put(key, ScriptValues.UNDEFINED.equals(raw) ? JSONObject.NULL : raw);
            }
        }
        if (remove != null) {
            for (int i = 0; i < remove.length(); i++) {
                if (!(remove.get(i) instanceof String key)) throw new IllegalArgumentException("无效的存储键");
                patch.put(key, JSONObject.NULL);
            }
        }
        long bytes = totalBytes;
        boolean changed = false;
        for (var keys = patch.keys(); keys.hasNext();) {
            String key = keys.next();
            String old = (String) entries.opt(key);
            String raw = patch.isNull(key) ? null : patch.getString(key);
            if (java.util.Objects.equals(old, raw)) continue;
            changed = true;
            if (old != null) bytes -= ScriptValues.entryBytes(key, old);
            if (raw != null) bytes += ScriptValues.entryBytes(key, raw);
        }
        if (bytes > ScriptValues.MAX_TOTAL_BYTES) throw new IllegalArgumentException("脚本存储总大小超过 8 MiB 上限");
        return new Edit(patch, bytes, changed);
    }

    ScriptValueBatch copyWith(Edit edit) throws JSONException {
        if (!edit.changed) return this;
        ScriptValueBatch next = new ScriptValueBatch();
        for (var keys = entries.keys(); keys.hasNext();) {
            String key = keys.next();
            if (edit.patch.has(key) && edit.patch.isNull(key)) continue;
            next.entries.put(key, entries.get(key));
        }
        next.apply(edit);
        return next;
    }

    void apply(Edit edit) throws JSONException {
        JSONObject patch = edit.patch;
        for (var keys = patch.keys(); keys.hasNext();) {
            String key = keys.next();
            if (patch.isNull(key)) entries.remove(key);
            else entries.put(key, patch.get(key));
        }
        totalBytes = edit.bytes;
        serialized = null;
    }

    ScriptValueBatch change(JSONObject set, JSONArray remove) throws Exception {
        return copyWith(plan(set, remove));
    }
}
