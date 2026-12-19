// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.content.ContentValues;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.util.LruCache;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** A full snapshot plus a bounded sequence of committed GM edits, under the store lock. */
final class ScriptValueStore {
    private static final int MAX_EDITS = 64;
    private static final int MAX_EDIT_BYTES = 256 * 1024;
    private final ScriptStore store;
    private volatile long revision;

    ScriptValueStore(ScriptStore store) { this.store = store; }

    static void createChanges(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS script_value_changes ("
                + "seq INTEGER PRIMARY KEY AUTOINCREMENT, script_id TEXT NOT NULL, payload TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS script_value_order ON script_value_changes(script_id, seq)");
    }

    long revision() { return revision; }

    void invalidate(String id) {
        if (id == null) valuesCache.evictAll();
        else valuesCache.remove(id);
        revision++;
    }

    private static final class State {
        final ScriptValueBatch values;
        long sequence;
        int edits, bytes;
        // The same bounds as the durable journal apply. Compaction, invalidation and
        // eviction all start a new base. Never expose a mutable patch to a connection.
        String base;
        final java.util.List<String> changes = new java.util.ArrayList<>();

        State(ScriptValueBatch values) { this.values = values; }
    }

    private final LruCache<String, State> valuesCache = new LruCache<>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, State state) {
            // The base initially shares the current serialized text. After the first
            // patch it can outlive that text, even when a large value was deleted.
            long retained = state.changes.isEmpty() ? 0 : state.base.length() + 2L * state.bytes;
            return (int) Math.max(1L, Math.min(Integer.MAX_VALUE,
                    retained + 2 * state.values.totalBytes + 80L * state.values.size()));
        }
    };

    private State cached(String id) throws JSONException {
        State cached = valuesCache.get(id);
        if (cached != null) return cached;
        SQLiteDatabase db = store.getReadableDatabase();
        db.beginTransactionNonExclusive();
        State loaded;
        try {
            loaded = load(db, id);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        valuesCache.put(id, loaded);
        return loaded;
    }

    // Read the snapshot and its journal in the same transaction, including backup export.
    private static State load(SQLiteDatabase db, String id) throws JSONException {
        String payload = ScriptStore.readLargeText(db, "script_values", "payload",
                "script_id", id, Integer.MAX_VALUE);
        State state = new State(payload == null ? ScriptValueBatch.empty()
                : ScriptValueBatch.stored(new JSONObject(payload)));
        try (var rows = db.rawQuery("SELECT seq,payload FROM script_value_changes "
                + "WHERE script_id=? ORDER BY seq", new String[]{id})) {
            while (rows.moveToNext()) {
                state.sequence = rows.getLong(0);
                if (rows.isNull(1)) continue;
                String patch = rows.getString(1);
                state.values.replay(new JSONObject(patch));
                state.edits++;
                state.bytes += ScriptValues.utf8Length(patch);
            }
        }
        return state;
    }

    static ScriptValueBatch readValues(SQLiteDatabase db, String id) throws JSONException {
        return load(db, id).values;
    }

    JSONObject values(String id) throws JSONException { return cached(id).values.json(); }

    String valuesText(String id) throws JSONException { return cached(id).values.text(); }

    record Registration(String base, String changes, long revision) {}

    Registration registration(String id) throws JSONException {
        State state = cached(id);
        if (state.base == null) state.base = state.values.text();
        String changes = state.changes.isEmpty() ? null : "[" + String.join(",", state.changes) + "]";
        return new Registration(state.base, changes, revision);
    }

    // A second store may have committed between calls. Check the durable sequence inside
    // the write transaction so a stale cache cannot erase peer keys or bypass the byte quota.
    private State current(SQLiteDatabase db, String id) throws JSONException {
        State cached = valuesCache.get(id);
        if (cached != null) {
            try (SQLiteStatement query = db.compileStatement(
                    "SELECT coalesce(max(seq),0) FROM script_value_changes WHERE script_id=?")) {
                query.bindString(1, id);
                if (cached.sequence == query.simpleQueryForLong()) return cached;
            }
            valuesCache.remove(id);
        }
        return load(db, id);
    }

    /** Returns only the requested keys, including null tombstones, for the writer's reply. */
    JSONObject changeValues(String id, JSONObject set, JSONArray remove) throws Exception {
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        State state;
        ScriptValueBatch.Edit edit;
        long sequence;
        int bytes = 0;
        String patch = null;
        try {
            try (var row = db.rawQuery("SELECT 1 FROM scripts WHERE id=?", new String[]{id})) {
                if (!row.moveToFirst()) throw new IllegalStateException("脚本已删除");
            }
            state = current(db, id);
            edit = state.values.plan(set, remove);
            if (!edit.changed()) return edit.patch();
            if (state.edits < MAX_EDITS && edit.patch().length() < state.values.size()) {
                patch = edit.patch().toString();
                int length = ScriptValues.utf8Length(patch);
                if (length + state.bytes <= MAX_EDIT_BYTES) bytes = length;
            }
            if (bytes != 0) {
                sequence = append(db, id, patch);
            } else {
                state = new State(state.values.copyWith(edit));
                sequence = writeSnapshot(db, id, state.values.text());
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        // LruCache must see the old weight on removal, before the in-place edit.
        valuesCache.remove(id);
        if (bytes != 0) {
            state.values.apply(edit);
            state.edits++;
            state.bytes += bytes;
            if (state.base != null) state.changes.add(patch);
        }
        state.sequence = sequence;
        valuesCache.put(id, state);
        revision++;
        return edit.patch();
    }

    private static long append(SQLiteDatabase db, String id, String payload) {
        ContentValues row = new ContentValues();
        row.put("script_id", id);
        row.put("payload", payload);
        return db.insertOrThrow("script_value_changes", null, row);
    }

    static void writeValues(SQLiteDatabase db, String id, JSONObject values) {
        writeSnapshot(db, id, values.toString());
    }

    private static long writeSnapshot(SQLiteDatabase db, String id, String payload) {
        ContentValues row = new ContentValues();
        row.put("script_id", id);
        row.put("payload", payload);
        if (db.insertWithOnConflict("script_values", null, row, SQLiteDatabase.CONFLICT_REPLACE) < 0) {
            throw new IllegalStateException("脚本数据保存失败");
        }
        db.delete("script_value_changes", "script_id=?", new String[]{id});
        // A null row marks a new snapshot even if no edits follow it.
        return append(db, id, null);
    }
}
