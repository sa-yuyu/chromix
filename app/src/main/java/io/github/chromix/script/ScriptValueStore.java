// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.script.ScriptStore.Entry;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Publish a GM batch only after endTransaction succeeds, under the owning store lock. */
final class ScriptValueStore {
    private final ScriptStore store;

    ScriptValueStore(ScriptStore store) { this.store = store; }

    private volatile long revision;
    long revision() { return revision; }

    void invalidate(String id) {
        if (id == null) valuesCache.evictAll();
        else valuesCache.remove(id);
        revision++;
    }

    private final android.util.LruCache<String, ScriptValueBatch> valuesCache = new android.util.LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, ScriptValueBatch value) {
            return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, value.totalBytes));
        }
    };

    private ScriptValueBatch cachedValues(String id) throws JSONException {
        ScriptValueBatch cached = valuesCache.get(id);
        if (cached != null) return cached;
        ScriptValueBatch loaded = readValues(store.getReadableDatabase(), id);
        valuesCache.put(id, loaded);
        return loaded;
    }

    static ScriptValueBatch readValues(SQLiteDatabase db, String id) throws JSONException {
        String payload = ScriptStore.readLargeText(db, "script_values", "payload",
                "script_id", id, Integer.MAX_VALUE);
        return payload == null ? ScriptValueBatch.empty() : ScriptValueBatch.stored(new JSONObject(payload));
    }

    JSONObject values(String id) throws JSONException {
        return cachedValues(id).json();
    }

    JSONObject changeValues(String id, JSONObject set, JSONArray remove) throws Exception {
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        ScriptValueBatch next;
        JSONObject result;
        try {
            if (store.find(id) == null) throw new IllegalStateException("脚本已删除");
            ScriptValueBatch base = cachedValues(id);
            next = base.change(set, remove);
            result = next.json();
            if (next == base) return result;
            writeValues(db, id, result);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        valuesCache.put(id, next);
        revision++;
        return result;
    }

    static void writeValues(SQLiteDatabase db, String id, JSONObject values) {
        ContentValues row = new ContentValues();
        row.put("script_id", id); row.put("payload", values.toString());
        if (db.insertWithOnConflict("script_values", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("脚本数据保存失败");
        }
    }
}
