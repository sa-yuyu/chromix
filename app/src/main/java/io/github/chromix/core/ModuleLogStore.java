// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

/** Browser-process log store. Existing history is migrated in the helper's upgrade transaction. */
public final class ModuleLogStore extends SQLiteOpenHelper implements ModuleLog.Store {
    private static final int SCHEMA_VERSION = 3;
    private static final int MAX_STORED_ROWS = ModuleLog.LIMIT_EVENTS + ModuleLog.LIMIT_REQUESTS + ModuleLog.LIMIT_OUTPUTS + 200;
    private Map<Long, ModuleLog.Saved> written = new HashMap<>();

    public ModuleLogStore(Context context) {
        this(context, new File(context.getNoBackupFilesDir(), "chrome_module_log.db").getAbsolutePath());
    }

    public ModuleLogStore(Context context, String name) {
        super(context.getApplicationContext() == null ? context : context.getApplicationContext(), name, null, SCHEMA_VERSION);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
        db.execSQL("PRAGMA synchronous = NORMAL");
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE history ("
                + "id INTEGER PRIMARY KEY, "
                + "ordering INTEGER NOT NULL, "
                + "time INTEGER NOT NULL, "
                + "level TEXT NOT NULL, "
                + "kind TEXT NOT NULL, "
                + "source TEXT NOT NULL, "
                + "title TEXT NOT NULL, "
                + "status TEXT NOT NULL, "
                + "context TEXT NOT NULL, "
                + "target_url TEXT NOT NULL, "
                + "rule TEXT NOT NULL, "
                + "details TEXT NOT NULL, "
                + "count INTEGER NOT NULL, "
                + "subject TEXT NOT NULL, script_id TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE INDEX idx_history_ordering ON history(ordering DESC)");
        db.execSQL("CREATE INDEX idx_history_filter ON history(source, level, ordering DESC)");
        db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY CHECK(id = 1), recording INTEGER NOT NULL, "
                + "diagnostic INTEGER NOT NULL DEFAULT 0, retain_scripts INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("INSERT INTO settings (id, recording) VALUES (1, 0)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int before, int after) {
        if (before != 2 || after != 3) throw new IllegalStateException("Unsupported log schema");
        db.execSQL("ALTER TABLE settings ADD COLUMN diagnostic INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE settings ADD COLUMN retain_scripts INTEGER NOT NULL DEFAULT 0");
        db.execSQL("ALTER TABLE history ADD COLUMN script_id TEXT NOT NULL DEFAULT ''");
        // Old network failures were events. Old GM_log rows never stored an ID; keep those global.
        db.execSQL("UPDATE history SET kind='REQUEST', context='GM 请求' WHERE source='SCRIPT' "
                + "AND kind='EVENT' AND status GLOB 'HTTP [45][0-9][0-9]'");
        db.execSQL("UPDATE history SET script_id=subject WHERE source='SCRIPT' AND kind='ERROR' "
                + "AND subject NOT IN ('', 'runtime') AND details IN ('TypeError','RangeError','ReferenceError',"
                + "'SyntaxError','URIError','EvalError','DOMException','AggregateError','Error')");
    }

    @Override public ModuleLog.History read() {
        SQLiteDatabase db = getReadableDatabase();
        var rows = new ArrayList<ModuleLog.Saved>();
        Map<Long, ModuleLog.Saved> existing = new HashMap<>();
        boolean recording = false, diagnostic = false, retainScripts = false;
        db.beginTransaction();
        try {
            try (Cursor cursor = db.rawQuery("SELECT recording, diagnostic, retain_scripts FROM settings WHERE id = 1", null)) {
                if (cursor.moveToFirst()) {
                    recording = cursor.getInt(0) != 0;
                    diagnostic = cursor.getInt(1) != 0;
                    retainScripts = cursor.getInt(2) != 0;
                }
            }
            try (Cursor cursor = db.rawQuery(
                    "SELECT id, ordering, time, level, kind, source, title, status, context, target_url, rule, details, count, subject, script_id "
                            + "FROM history ORDER BY ordering ASC LIMIT " + MAX_STORED_ROWS, null)) {
                while (cursor.moveToNext()) {
                    ModuleLog.Level level = parseEnum(ModuleLog.Level.class, cursor.getString(3), ModuleLog.Level.INFO);
                    ModuleLog.Kind kind = parseEnum(ModuleLog.Kind.class, cursor.getString(4), ModuleLog.Kind.EVENT);
                    ModuleLog.Source source = parseEnum(ModuleLog.Source.class, cursor.getString(5), ModuleLog.Source.MODULE);
                    var entry = new ModuleLog.Entry(
                            cursor.getLong(0), cursor.getLong(1), cursor.getLong(2),
                            level, kind, source,
                            cursor.getString(6), cursor.getString(7), cursor.getString(8),
                            cursor.getString(9), cursor.getString(10), cursor.getString(11),
                            cursor.getLong(12), cursor.getString(14));
                    var saved = new ModuleLog.Saved(kind, cursor.getString(13), entry);
                    rows.add(saved);
                    existing.put(entry.id(), saved);
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        written = existing;
        return new ModuleLog.History(recording, diagnostic, retainScripts, rows);
    }

    @Override public void write(ModuleLog.History history) {
        SQLiteDatabase db = getWritableDatabase();
        Map<Long, ModuleLog.Saved> next = new HashMap<>();
        for (ModuleLog.Saved row : history.rows()) next.put(row.entry().id(), row);
        db.beginTransaction();
        try {
            // Incremental diff write: only delete removed IDs and upsert modified entries.
            for (long id : written.keySet()) {
                if (!next.containsKey(id)) db.delete("history", "id = ?", new String[]{Long.toString(id)});
            }
            for (ModuleLog.Saved saved : history.rows()) {
                ModuleLog.Entry row = saved.entry();
                if (saved.equals(written.get(row.id()))) continue;
                ContentValues values = new ContentValues();
                values.put("id", row.id());
                values.put("ordering", row.order());
                values.put("time", row.time());
                values.put("level", row.level().name());
                values.put("kind", saved.kind().name());
                values.put("source", row.source().name());
                values.put("title", row.title());
                values.put("status", row.status());
                values.put("context", row.context());
                values.put("target_url", row.targetUrl());
                values.put("rule", row.rule());
                values.put("details", row.details());
                values.put("count", row.count());
                values.put("subject", saved.subject());
                values.put("script_id", row.scriptId());
                db.insertWithOnConflict("history", null, values, SQLiteDatabase.CONFLICT_REPLACE);
            }
            db.execSQL("UPDATE settings SET recording = ?, diagnostic = ?, retain_scripts = ? WHERE id = 1",
                    new Object[]{history.recording() ? 1 : 0, history.diagnostic() ? 1 : 0, history.retainScripts() ? 1 : 0});
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        written = next;
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String name, E fallback) {
        if (name == null) return fallback;
        try { return Enum.valueOf(type, name); }
        catch (IllegalArgumentException ignored) { return fallback; }
    }
}
