// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.script.ScriptStore.Entry;
import java.util.List;
import java.util.UUID;

/** One undo handle owns the temporary tables until commit or explicit release. */
final class ScriptDeletion {
    // TEMP tables live on the writable connection. Always access them in a write transaction.
    // Copy large dependency payloads inside SQLite, without passing them through CursorWindow.
    private final String prefix = "undo_" + UUID.randomUUID().toString().replace("-", "") + "_";
    private final ScriptStore store;
    final String id;
    private final String name, namespace;
    private boolean released;

    ScriptDeletion(ScriptStore store, Entry entry) {
        this.store = store;
        id = entry.id;
        name = entry.script.name;
        namespace = entry.script.namespace;
    }

    private void capture(SQLiteDatabase db) {
        db.execSQL("CREATE TEMP TABLE " + prefix + "scripts AS SELECT rowid AS position, * FROM scripts WHERE id = ?", new Object[]{id});
        for (String table : RELATED_TABLES) {
            db.execSQL("CREATE TEMP TABLE " + prefix + table + " AS SELECT * FROM " + table + " WHERE script_id = ?", new Object[]{id});
        }
        db.execSQL("CREATE TEMP TABLE " + prefix + "policy AS SELECT * FROM policy WHERE key LIKE ?", new Object[]{"script:" + id + ":%"});
    }

    void restore() {
        if (released) throw new IllegalStateException("脚本已删除");
        List<Entry> current = store.all();
        if (current.stream().anyMatch(e -> e.id.equals(id)
                || (name.equals(e.script.name) && namespace.equals(e.script.namespace))))
            throw new IllegalStateException("已存在同名、同命名空间脚本，请编辑原脚本");
        if (current.size() >= ScriptStore.MAX_SCRIPTS) throw new IllegalArgumentException("最多保存 100 个脚本");
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            // SQLite may reuse the last rowid if a new script was installed after deletion.
            db.execSQL("INSERT INTO scripts(rowid,id,source,enabled,source_url,updated_at) SELECT "
                    + "CASE WHEN position IN (SELECT rowid FROM scripts) THEN NULL ELSE position END,"
                    + "id,source,enabled,source_url,updated_at FROM temp." + prefix + "scripts");
            for (String table : RELATED_TABLES) {
                db.execSQL("INSERT INTO " + table + " SELECT * FROM temp." + prefix + table);
            }
            db.execSQL("INSERT INTO policy SELECT * FROM temp." + prefix + "policy");
            drop(db);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        released = true;
    }

    private void drop(SQLiteDatabase db) {
        db.execSQL("DROP TABLE temp." + prefix + "scripts");
        for (String table : RELATED_TABLES) db.execSQL("DROP TABLE temp." + prefix + table);
        db.execSQL("DROP TABLE temp." + prefix + "policy");
    }

    void close() {
        if (released) return;
        SQLiteDatabase db = store.getWritableDatabase();
        db.beginTransaction();
        try {
            drop(db);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        released = true;
    }

    private static final List<String> RELATED_TABLES = List.of(
            "script_values", "script_value_changes", "script_assets", "script_rules");

    static void delete(SQLiteDatabase db, String id, ScriptDeletion undo) {
        db.beginTransaction();
        try {
            if (undo != null) undo.capture(db);
            db.delete("scripts", "id = ?", new String[]{id});
            for (String table : RELATED_TABLES) db.delete(table, "script_id = ?", new String[]{id});
            db.delete("policy", "key LIKE ?", new String[]{"script:" + id + ":%"});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
