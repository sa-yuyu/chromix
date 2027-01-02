// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.script.ScriptStore;
import java.io.File;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/** Rebuild only Chromium's prepopulated engines before native WebDataService starts. */
final class SearchEngineReset {
    static final String META_BUILTIN_VERSION = "Builtin Keyword Version";
    static final String META_BUILTIN_COUNTRY = "Builtin Keyword Country";

    private static final Set<String> REQUIRED_COLUMNS = Set.of("prepopulate_id", "starter_pack_id", "created_by_policy");
    // TemplateURLData uses a positive prepopulate_id for built-ins. A restart may occur
    // long after confirmation, so never repeat the live deletion of custom engines.
    private static final String BUILT_INS = "prepopulate_id > 0 AND starter_pack_id = 0 AND created_by_policy = 0";

    private SearchEngineReset() {}

    interface WebDataOps {
        boolean hasTable(String name);
        Set<String> tableColumns(String table);
        int deleteKeywords(String whereClause);
        void setMeta(String key, String value);
        void deleteMeta(String key);
        void runInTransaction(Runnable work);
    }

    static boolean applyPending(Context context, ScriptStore store) {
        if (context == null || store == null || !ChromixPolicy.PACKAGE.equals(context.getPackageName())) return false;
        try {
            String request = store.searchEngineResetRequest();
            if (request == null) return false;
            int deleted = apply(request, () -> rebuild(webDataFile(context)), store::completeSearchEngineReset);
            HookInstaller.log("SEARCH_ENGINE_WEBDATA_RESET status="
                    + (deleted >= 0 ? "ok" : "skipped") + " deleted=" + Math.max(0, deleted));
            return deleted >= 0;
        } catch (Throwable failure) {
            HookInstaller.log("SEARCH_ENGINE_WEBDATA_RESET_FAILED type=" + failure.getClass().getName());
            return false;
        }
    }

    // The two databases commit independently. A crash before acknowledgement leaves a
    // retryable built-in rebuild. A stale completion must not clear a newer request.
    static int apply(String request, IntSupplier rebuild, Predicate<String> complete) {
        if (request == null) return -1;
        int deleted = rebuild.getAsInt();
        return deleted >= 0 && complete.test(request) ? deleted : -1;
    }

    private static int rebuild(File file) {
        if (!file.isFile()) return -1;
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
            return resetWebData(sqliteWebDataOps(db));
        }
    }

    static int resetWebData(WebDataOps ops) {
        if (ops == null || !ops.hasTable("keywords") || !ops.hasTable("meta")) return -1;
        if (!ops.tableColumns("keywords").containsAll(REQUIRED_COLUMNS)) return -1;
        int[] deleted = new int[1];
        ops.runInTransaction(() -> {
            deleted[0] = ops.deleteKeywords(BUILT_INS);
            ops.setMeta(META_BUILTIN_VERSION, "0");
            ops.deleteMeta(META_BUILTIN_COUNTRY);
        });
        return deleted[0];
    }

    private static File webDataFile(Context context) {
        return new File(new File(context.getDir("chrome", Context.MODE_PRIVATE), "Default"), "Web Data");
    }

    static WebDataOps sqliteWebDataOps(SQLiteDatabase db) {
        return new WebDataOps() {
            @Override public boolean hasTable(String name) {
                try (Cursor c = db.rawQuery(
                        "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?",
                        new String[]{name})) {
                    return c.moveToFirst();
                }
            }

            @Override public Set<String> tableColumns(String table) {
                Set<String> columns = new LinkedHashSet<>();
                if (!"keywords".equals(table)) return columns;
                try (Cursor c = db.rawQuery("PRAGMA table_info(keywords)", null)) {
                    while (c.moveToNext()) {
                        String name = c.getString(1);
                        if (name != null && !name.isEmpty()) columns.add(name);
                    }
                }
                return columns;
            }

            @Override public int deleteKeywords(String whereClause) {
                return db.delete("keywords", whereClause, null);
            }

            @Override public void setMeta(String key, String value) {
                ContentValues values = new ContentValues();
                values.put("key", key);
                values.put("value", value);
                db.replaceOrThrow("meta", null, values);
            }

            @Override public void deleteMeta(String key) {
                db.delete("meta", "key = ?", new String[]{key});
            }

            @Override public void runInTransaction(Runnable work) {
                db.beginTransaction();
                try {
                    work.run();
                    db.setTransactionSuccessful();
                } finally {
                    db.endTransaction();
                }
            }
        };
    }
}
