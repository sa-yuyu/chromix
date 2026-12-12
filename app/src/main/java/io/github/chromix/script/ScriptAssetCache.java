// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptStore.Entry;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONException;
import org.json.JSONObject;

/** All writes run under ScriptStore's lock, using the caller's database and transaction. */
final class ScriptAssetCache {
    private ScriptAssetCache() {}

    static String payload(SQLiteDatabase db, Entry entry) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM script_assets WHERE script_id = ? AND source = ?",
                new String[]{entry.id, entry.script.source})) {
            if (!c.moveToFirst()) return null;
        }
        return ScriptStore.readLargeText(db, "script_assets", "payload", "script_id", entry.id, ScriptDependencies.MAX_CACHE_BYTES);
    }

    static JSONObject decodeAssets(String payload) throws JSONException {
        if (payload == null) return null;
        JSONObject assets = new JSONObject(payload);
        return assets.optInt("format") == ScriptDependencies.CACHE_FORMAT ? assets : null;
    }

    private static ContentValues row(String id, String source, String payload) {
        ContentValues row = new ContentValues();
        row.put("script_id", id);
        row.put("source", source);
        row.put("payload", payload);
        return row;
    }

    static void insert(SQLiteDatabase db, String id, String source, String payload) {
        db.insertOrThrow("script_assets", null, row(id, source, payload));
    }

    static void replace(SQLiteDatabase db, Entry entry, JSONObject assets) {
        db.insertWithOnConflict("script_assets", null, row(entry.id, entry.script.source, assets.toString()),
                SQLiteDatabase.CONFLICT_REPLACE);
    }
}
