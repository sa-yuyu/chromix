package io.github.chromix.script;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.stream.Collectors;

/** Invoked by the host regression driver with Chrome stopped, under the database owner's UID. */
public final class ColdStartFixture {
    // app_process loads only the test APK. Keep the persisted key independent of module classes.
    private static final String STARTUP_NEW_TAB = "ui:startup_new_tab";

    public static void main(String[] args) {
        String id = args[2];
        if (!id.matches("chromix-cold-[0-9a-f]{32}")) throw new IllegalArgumentException("Invalid fixture ID");
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(args[0], null, SQLiteDatabase.OPEN_READWRITE)) {
            switch (args[1]) {
                case "startup-get" -> {
                    try (Cursor rows = db.rawQuery("SELECT enabled FROM policy WHERE key = ?",
                            new String[]{STARTUP_NEW_TAB})) {
                        System.out.println(rows.moveToFirst() ? rows.getInt(0) : 0);
                    }
                }
                case "startup-off", "startup-on" -> {
                    ContentValues row = new ContentValues();
                    row.put("enabled", args[1].equals("startup-on") ? 1 : 0);
                    if (db.update("policy", row, "key = ?", new String[]{STARTUP_NEW_TAB}) != 1) {
                        throw new IllegalStateException("Startup setting missing");
                    }
                }
                case "install", "warm-install" -> {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                    ContentValues row = new ContentValues();
                    row.put("id", id);
                    row.put("source", reader.lines().collect(Collectors.joining("\n")));
                    row.put("enabled", 1);
                    if (args[1].equals("warm-install")) System.out.println(installWarm(db, row));
                    else db.insertOrThrow("scripts", null, row);
                }
                case "remove", "warm-remove" -> remove(db, id, args[1].equals("warm-remove"));
                default -> throw new IllegalArgumentException("Unknown operation");
            }
        }
    }

    // Installation and cleanup run in different processes. A single named snapshot prevents
    // overlapping runs from taking ownership of each other's enabled scripts.
    static int installWarm(SQLiteDatabase db, ContentValues row) {
        String[] owner = {row.getAsString("id")};
        db.beginTransaction();
        try {
            db.insertOrThrow("scripts", null, row);
            db.execSQL("CREATE TABLE chromix_warm_scripts AS "
                    + "SELECT id, enabled, id = ? AS fixture FROM scripts WHERE enabled <> 0", owner);
            ContentValues off = new ContentValues();
            off.put("enabled", 0);
            int isolated = db.update("scripts", off, "enabled <> 0 AND id <> ?", owner);
            db.setTransactionSuccessful();
            return isolated;
        } finally { db.endTransaction(); }
    }

    static void remove(SQLiteDatabase db, String id, boolean warm) {
        String[] argsId = {id};
        db.beginTransaction();
        try {
            if (warm) {
                if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM sqlite_master "
                        + "WHERE type='table' AND name='chromix_warm_scripts'", null) == 0) return;
                if (DatabaseUtils.longForQuery(db, "SELECT count(*) FROM chromix_warm_scripts "
                        + "WHERE fixture=1 AND id=?", argsId) != 1) {
                    throw new IllegalStateException("Another warm navigation fixture owns the snapshot");
                }
                db.execSQL("UPDATE scripts SET enabled=(SELECT enabled FROM chromix_warm_scripts "
                        + "WHERE id=scripts.id) WHERE id IN (SELECT id FROM chromix_warm_scripts WHERE fixture=0)");
                db.execSQL("DROP TABLE chromix_warm_scripts");
            }
            db.delete("script_values", "script_id = ?", argsId);
            db.delete("script_value_changes", "script_id = ?", argsId);
            db.delete("script_assets", "script_id = ?", argsId);
            db.delete("scripts", "id = ?", argsId);
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
}
