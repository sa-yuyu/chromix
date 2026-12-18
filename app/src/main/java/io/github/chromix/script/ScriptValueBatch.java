// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** An immutable view of one script's encoded GM values. Only changed keys need validation. */
final class ScriptValueBatch {
    private final LinkedHashMap<String, String> entries;
    final long totalBytes;

    private ScriptValueBatch(LinkedHashMap<String, String> entries, long totalBytes) {
        this.entries = entries;
        this.totalBytes = totalBytes;
    }

    static ScriptValueBatch empty() {
        return new ScriptValueBatch(new LinkedHashMap<>(), 0);
    }

    // Existing rows already contain encoded values. Do not rewrite them on read.
    static ScriptValueBatch stored(JSONObject values) throws JSONException {
        LinkedHashMap<String, String> entries = new LinkedHashMap<>();
        long bytes = 0;
        for (var keys = values.keys(); keys.hasNext();) {
            String key = keys.next();
            String value = values.getString(key);
            if (ScriptValues.UNDEFINED.equals(value)) continue;
            entries.put(key, value);
            bytes += ScriptValues.entryBytes(key, value);
        }
        return new ScriptValueBatch(entries, bytes);
    }

    JSONObject json() throws JSONException {
        JSONObject result = new JSONObject();
        for (Map.Entry<String, String> entry : entries.entrySet()) {
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    ScriptValueBatch change(JSONObject set, JSONArray remove) throws Exception {
        LinkedHashMap<String, String> next = new LinkedHashMap<>(entries);
        long bytes = totalBytes;
        if (set != null) {
            for (var keys = set.keys(); keys.hasNext();) {
                String key = keys.next();
                String value = ScriptValues.validateEntry(key, set.get(key));
                // A setValue grant covers resetting a key, including in a mixed setValues batch.
                boolean clear = ScriptValues.UNDEFINED.equals(value);
                String previous = clear ? next.remove(key) : next.put(key, value);
                if (previous != null) bytes -= ScriptValues.entryBytes(key, previous);
                if (!clear) bytes += ScriptValues.entryBytes(key, value);
                // A restore has no removals, so it can stop at the first excess.
                if (remove == null && entries.isEmpty()) checkQuota(next.size(), bytes);
            }
        }
        if (remove != null) {
            for (int i = 0; i < remove.length(); i++) {
                if (!(remove.get(i) instanceof String key)) throw new IllegalArgumentException("无效的存储键");
                String previous = next.remove(key);
                if (previous != null) bytes -= ScriptValues.entryBytes(key, previous);
            }
        }
        checkQuota(next.size(), bytes);
        return entries.equals(next) ? this : new ScriptValueBatch(next, bytes);
    }

    private static void checkQuota(int size, long bytes) {
        if (size > ScriptValues.MAX_KEYS) throw new IllegalArgumentException("脚本存储键数量超过 1024 上限");
        if (bytes > ScriptValues.MAX_TOTAL_BYTES) throw new IllegalArgumentException("脚本存储总大小超过 8 MiB 上限");
    }
}
