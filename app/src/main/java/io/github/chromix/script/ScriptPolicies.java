// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.core.RemoteUrls;
import org.json.JSONArray;
import org.json.JSONException;
import java.util.ArrayList;
import java.util.List;

/** Policy reads and exclusion rules share ScriptStore's write lock. */
final class ScriptPolicies {
    private final ScriptStore store;

    ScriptPolicies(ScriptStore store) { this.store = store; }

    private final java.util.concurrent.ConcurrentHashMap<String, Integer> policyCache = new java.util.concurrent.ConcurrentHashMap<>();
    List<String> disabledSites(String id) {
        List<String> result = new ArrayList<>(legacyExcludedSites(id));
        try (Cursor c = store.getReadableDatabase().rawQuery("SELECT key FROM policy WHERE enabled = 0 AND key LIKE 'site:%'", null)) {
            while (c.moveToNext()) result.add(c.getString(0).substring(5));
        }
        return result;
    }
    private final java.util.Map<String, ScriptExclusions> exclusions = new java.util.HashMap<>();
    ScriptExclusions exclusions(String id) {
        ScriptExclusions cached = exclusions.get(id);
        if (cached != null) return cached;
        ScriptExclusions loaded = readExclusions(store.getReadableDatabase(), id);
        exclusions.put(id, loaded);
        return loaded;
    }

    static ScriptExclusions readExclusions(SQLiteDatabase db, String id) {
        try (Cursor c = db.query("script_rules", new String[]{"exclude_match"},
                "script_id = ?", new String[]{id}, null, null, null)) {
            return parseExclusions(c.moveToFirst() ? new JSONArray(c.getString(0)) : new JSONArray());
        } catch (JSONException invalid) { throw new IllegalStateException("保存的排除规则无效", invalid); }
    }

    static ScriptExclusions parseExclusions(JSONArray array) throws JSONException {
        if (array.length() > ScriptExclusions.MAX_RULES) throw new IllegalArgumentException("排除规则数量超过限制");
        List<String> rules = new ArrayList<>();
        for (int i = 0; i < array.length(); i++) {
            Object value = array.get(i);
            if (!(value instanceof String)) throw new IllegalArgumentException("排除规则必须是字符串");
            rules.add((String) value);
        }
        return new ScriptExclusions(rules);
    }

    void saveExclusions(String id, List<String> rules) {
        ScriptExclusions next = new ScriptExclusions(rules);
        if (store.find(id) == null) throw new IllegalStateException("脚本已删除");
        writeExclusions(store.getWritableDatabase(), id, next);
        exclusions.put(id, next);
    }

    static void writeExclusions(SQLiteDatabase db, String id, ScriptExclusions rules) {
        ContentValues row = new ContentValues(); row.put("script_id", id);
        row.put("exclude_match", new JSONArray(rules.rules).toString());
        if (db.insertWithOnConflict("script_rules", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("排除规则保存失败");
        }
    }

    List<String> legacyExcludedSites(String id) {
        List<String> sites = new ArrayList<>();
        String prefix = "script:" + id + ":";
        try (Cursor c = store.getReadableDatabase().query("policy", new String[]{"key"},
                "key LIKE ? AND enabled = 0", new String[]{prefix + "%"}, null, null, "key")) {
            while (c.moveToNext()) {
                String site = c.getString(0).substring(prefix.length());
                if (!site.isEmpty() && site.equals(RemoteUrls.site("https://" + site + "/"))) sites.add(site);
            }
        }
        return sites;
    }

    boolean policyValue(String key, boolean defaultValue) {
        Integer cached = policyCache.get(key);
        int value = cached != null ? cached : loadPolicy(key);
        return value == -1 ? defaultValue : value != 0;
    }

    // Recheck after taking the writer lock. A cached hit never blocks a reader.
    private int loadPolicy(String key) {
        synchronized (store) {
            Integer cached = policyCache.get(key);
            if (cached != null) return cached;
            try (Cursor c = store.getReadableDatabase().query("policy", new String[]{"enabled"},
                    "key = ?", new String[]{key}, null, null, null)) {
                int val = c.moveToFirst() ? (c.getInt(0) != 0 ? 1 : 0) : -1;
                if (policyCache.size() > 512) policyCache.clear();
                policyCache.put(key, val);
                return val;
            }
        }
    }

    static void writePolicyInTx(SQLiteDatabase db, String key, boolean enabled) {
        ContentValues row = new ContentValues(); row.put("key", key); row.put("enabled", enabled ? 1 : 0);
        if (db.insertWithOnConflict("policy", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("设置保存失败");
        }
    }

    static boolean isScriptPolicyKey(String key) {
        return key.equals("global") || key.equals(ScriptStore.COOKIE_HTTP_ONLY)
                || ScriptStore.isIncognitoPolicyKey(key)
                || key.startsWith("site:") || key.startsWith("script:");
    }

    void policy(String key, boolean enabled) {
        writePolicyInTx(store.getWritableDatabase(), key, enabled);
        policyCache.put(key, enabled ? 1 : 0);
    }

    void invalidatePolicies() { policyCache.clear(); }

    void invalidate(String id) {
        if (id == null) exclusions.clear();
        else exclusions.remove(id);
        invalidatePolicies();
    }
}
