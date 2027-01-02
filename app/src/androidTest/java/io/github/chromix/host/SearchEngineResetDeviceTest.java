// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;
import android.test.AndroidTestCase;

public final class SearchEngineResetDeviceTest extends AndroidTestCase {
    public void testBuiltInRebuildIsAtomicAndKeepsCustomPolicyAndStarterRows() {
        try (SQLiteDatabase db = SQLiteDatabase.create(null)) {
            db.execSQL("CREATE TABLE keywords(prepopulate_id INTEGER, starter_pack_id INTEGER, created_by_policy INTEGER)");
            db.execSQL("INSERT INTO keywords VALUES (1,0,0),(0,0,0),(2,1,0),(3,0,1)");
            db.execSQL("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)");
            db.execSQL("INSERT INTO meta VALUES ('Builtin Keyword Version','159'),('Builtin Keyword Country','CN')");
            db.execSQL("CREATE TRIGGER fail_meta BEFORE DELETE ON meta BEGIN SELECT RAISE(ABORT,'rollback'); END");
            var ops = SearchEngineReset.sqliteWebDataOps(db);
            try {
                SearchEngineReset.resetWebData(ops);
                fail("metadata failure");
            } catch (SQLiteException expected) {
                assertEquals(4L, DatabaseUtils.queryNumEntries(db, "keywords"));
                assertEquals(1L, DatabaseUtils.queryNumEntries(db, "meta", "value='159'"));
            }
            db.execSQL("DROP TRIGGER fail_meta");
            assertEquals(1, SearchEngineReset.resetWebData(ops));
            assertEquals(3L, DatabaseUtils.queryNumEntries(db, "keywords"));
            assertEquals(0L, DatabaseUtils.queryNumEntries(db, "keywords", "prepopulate_id=1"));
            assertEquals(1L, DatabaseUtils.queryNumEntries(db, "meta"));
            assertEquals(1L, DatabaseUtils.queryNumEntries(db, "meta", "key='Builtin Keyword Version' AND value='0'"));
            assertEquals(0, SearchEngineReset.resetWebData(ops));
        }
    }
}
