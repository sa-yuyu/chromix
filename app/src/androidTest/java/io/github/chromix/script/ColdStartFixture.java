package io.github.chromix.script;

import android.content.ContentValues;
import android.database.Cursor;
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
                case "install" -> {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
                    ContentValues row = new ContentValues();
                    row.put("id", id);
                    row.put("source", reader.lines().collect(Collectors.joining("\n")));
                    row.put("enabled", 1);
                    db.insertOrThrow("scripts", null, row);
                }
                case "remove" -> {
                    db.beginTransaction();
                    try {
                        String[] argsId = {id};
                        db.delete("script_values", "script_id = ?", argsId);
                        db.delete("script_value_changes", "script_id = ?", argsId);
                        db.delete("script_assets", "script_id = ?", argsId);
                        db.delete("scripts", "id = ?", argsId);
                        db.setTransactionSuccessful();
                    } finally { db.endTransaction(); }
                }
                default -> throw new IllegalArgumentException("Unknown operation");
            }
        }
    }
}
