// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.script.ScriptStore.Entry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One validated userscripts section. All database access uses the caller's transaction. */
final class ScriptBackup {
    private record Identity(String name, String namespace) {
        static Identity of(Entry entry) {
            return new Identity(entry.script.name, entry.script.namespace);
        }
    }

    private record Item(Entry entry, JSONObject values, ScriptExclusions exclusions) {}

    private final List<Item> items = new ArrayList<>();
    final Map<String, Boolean> policies = new LinkedHashMap<>();
    int strippedHttpOnlyPermissions;
    int strippedIncognitoPermissions;

    private ScriptBackup() {}

    int size() { return items.size(); }

    static JSONObject export(SQLiteDatabase db) throws JSONException {
        JSONObject root = new JSONObject();
        JSONArray scripts = new JSONArray();
        for (Entry e : ScriptEntries.readInTx(db)) scripts.put(new JSONObject().put("id", e.id)
                .put("source", e.script.source).put("enabled", e.enabled).put("sourceUrl", e.sourceUrl)
                .put("updatedAt", e.updatedAt).put("values", ScriptValueStore.readValues(db, e.id).json())
                .put("excludeMatch", new JSONArray(ScriptPolicies.readExclusions(db, e.id).rules)));
        root.put("scripts", scripts);
        JSONObject policies = new JSONObject();
        try (Cursor c = db.query("policy", new String[]{"key", "enabled"}, null, null, null, null, null)) {
            while (c.moveToNext()) {
                String key = c.getString(0);
                if (!ScriptPolicies.isScriptPolicyKey(key)) continue;
                policies.put(key, c.getInt(1) != 0);
            }
        }
        return root.put("policies", policies);
    }

    static ScriptBackup parse(JSONObject root) throws JSONException {
        JSONArray scripts = root.getJSONArray("scripts");
        if (scripts.length() > ScriptStore.MAX_SCRIPTS) throw new IllegalArgumentException("备份超过 100 个脚本");
        ScriptBackup backup = new ScriptBackup();
        Set<String> ids = new HashSet<>();
        Set<Identity> identities = new HashSet<>();
        for (int i = 0; i < scripts.length(); i++) {
            JSONObject item = scripts.getJSONObject(i);
            String id = UUID.fromString(item.getString("id")).toString();
            Object source = item.get("source"), enabled = item.get("enabled");
            if (!(source instanceof String) || !(enabled instanceof Boolean)) {
                throw new IllegalArgumentException("备份中的脚本字段无效");
            }
            Object sourceUrl = item.has("sourceUrl") ? item.get("sourceUrl") : "";
            if (!(sourceUrl instanceof String)) throw new IllegalArgumentException("备份中的来源地址无效");
            Object updatedAt = item.has("updatedAt") ? item.get("updatedAt") : 0L;
            if (!(updatedAt instanceof Integer || updatedAt instanceof Long)
                    || ((Number) updatedAt).longValue() < 0 || ((Number) updatedAt).longValue() > 253402300799999L) {
                throw new IllegalArgumentException("备份中的更新时间无效");
            }
            Entry entry = new Entry(id, (String) source, (Boolean) enabled, (String) sourceUrl,
                    ((Number) updatedAt).longValue());
            if (!ids.add(id) || !identities.add(Identity.of(entry))) {
                throw new IllegalArgumentException("备份中包含重复脚本");
            }
            var exclusions = ScriptPolicies.parseExclusions(item.has("excludeMatch")
                    ? item.getJSONArray("excludeMatch") : new JSONArray());
            try {
                var values = ScriptValues.validate(item.has("values")
                        ? item.getJSONObject("values") : new JSONObject());
                backup.items.add(new Item(entry, values, exclusions));
            } catch (Exception failure) { throw new IllegalArgumentException("备份中的脚本存储无效", failure); }
        }
        JSONObject policies = root.getJSONObject("policies");
        java.util.Iterator<String> keys = policies.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object enabled = policies.get(key);
            if (key.length() > 600 || !ScriptPolicies.isScriptPolicyKey(key) || !(enabled instanceof Boolean)) {
                throw new IllegalArgumentException("备份中的设置无效");
            }
            // Strip sensitive HttpOnly cookie grants on backup restore; require explicit local opt-in.
            if (key.equals(ScriptStore.COOKIE_HTTP_ONLY) || key.endsWith(":permission:cookieHttpOnly")) {
                if (Boolean.TRUE.equals(enabled)) backup.strippedHttpOnlyPermissions++;
                continue;
            }
            // Strip sensitive incognito grants on backup restore; require explicit local opt-in.
            if (ScriptStore.isIncognitoPolicyKey(key)) {
                boolean isNonDefault = key.equals(ScriptStore.INCOGNITO_ADBLOCK)
                        ? Boolean.FALSE.equals(enabled)
                        : Boolean.TRUE.equals(enabled);
                if (isNonDefault) backup.strippedIncognitoPermissions++;
                continue;
            }
            if (key.startsWith("script:") && !ids.contains(policyId(key))) continue;
            backup.policies.put(key, (Boolean) enabled);
        }
        return backup;
    }

    private static String policyId(String key) {
        int start = "script:".length();
        int end = key.indexOf(':', start);
        return end > start ? key.substring(start, end) : "";
    }

    void restoreInTx(SQLiteDatabase db, boolean merge) throws JSONException {
        Map<Identity, Entry> existing = new HashMap<>();
        Set<String> used = new HashSet<>();
        if (merge) {
            for (Entry local : ScriptEntries.readInTx(db)) {
                existing.put(Identity.of(local), local);
                used.add(local.id);
            }
        } else {
            db.delete("scripts", null, null);
            // Chrome settings own the ui: policies.
            db.delete("policy", "key NOT LIKE 'ui:%'", null);
            db.delete("script_values", null, null);
            db.delete("script_value_changes", null, null);
            db.delete("script_assets", null, null);
            db.delete("script_rules", null, null);
        }

        Map<String, String> targets = new HashMap<>();
        for (Item item : items) {
            Entry previous = existing.get(Identity.of(item.entry));
            String id = previous == null ? item.entry.id : previous.id;
            if (previous == null) {
                if (used.size() >= ScriptStore.MAX_SCRIPTS) throw new IllegalArgumentException("合并后超过 100 个脚本上限");
                while (!used.add(id)) id = UUID.randomUUID().toString();
            }
            targets.put(item.entry.id, id);
            if (merge) db.delete("script_assets", "script_id = ?", new String[]{id});
            write(db, id, previous, item);
        }
        for (var policy : policies.entrySet()) {
            String key = policy.getKey();
            if (merge && key.startsWith("script:")) {
                String id = policyId(key);
                key = "script:" + targets.get(id) + key.substring("script:".length() + id.length());
            }
            ScriptPolicies.writePolicyInTx(db, key, policy.getValue());
        }
    }

    private static void write(SQLiteDatabase db, String id, Entry previous, Item item) throws JSONException {
        JSONObject values = item.values;
        ScriptExclusions rules = item.exclusions;
        if (previous != null) {
            values = mergeValues(ScriptValueStore.readValues(db, id).json(), values);
            var combined = new LinkedHashSet<>(ScriptPolicies.readExclusions(db, id).rules);
            combined.addAll(rules.rules);
            if (combined.size() > ScriptExclusions.MAX_RULES) {
                throw new IllegalArgumentException("合并后排除规则数量超过限制");
            }
            rules = new ScriptExclusions(new ArrayList<>(combined));
        }
        Entry entry = item.entry;
        ContentValues row = new ContentValues();
        row.put("id", id);
        row.put("source", entry.script.source);
        row.put("enabled", entry.enabled ? 1 : 0);
        row.put("source_url", entry.sourceUrl);
        row.put("updated_at", entry.updatedAt);
        ScriptEntries.persistScript(db, row, previous);
        ScriptValueStore.writeValues(db, id, values);
        ScriptPolicies.writeExclusions(db, id, rules);
    }

    private static JSONObject mergeValues(JSONObject local, JSONObject incoming) throws JSONException {
        for (var keys = incoming.keys(); keys.hasNext();) {
            String key = keys.next();
            local.put(key, incoming.get(key));
        }
        try {
            return ScriptValues.validate(local);
        } catch (Exception failure) {
            throw new IllegalArgumentException("合并后脚本存储无效或超过限制", failure);
        }
    }
}
