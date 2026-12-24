package io.github.chromix.core;

import android.test.AndroidTestCase;
import io.github.chromix.script.ScriptStore;
import java.io.ByteArrayInputStream;
import java.util.EnumSet;
import static io.github.chromix.core.ModuleLog.Source.*;

/** Isolated instrumentation database; never accesses Chrome's own logs. */
public final class ModuleLogStoreDeviceTest extends AndroidTestCase {
    private static final String NAME = "module-log-test.db";
    private ModuleLogStore store;

    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase(NAME); store = new ModuleLogStore(getContext(), NAME);
    }
    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase(NAME); super.tearDown();
    }

    public void testReopenPreservesDataTimestampsAndRecordingAndClearIsDurable() {
        ModuleLog log = new ModuleLog();
        log.recording(true); log.event(MODULE, "loaded", "version");
        log.enabled(ModuleLog.Scope.MODULE, true);
        log.enabled(ModuleLog.Scope.SCRIPT, true);
        log.error(SCRIPT, "id", "script", "TypeError", 3);
        log.scriptOutput("id", "script", "https://example.test/?secret=hidden", "hello");
        long request = log.begin(1, "https://example.test/ad?secret=hidden", "", "", "script");
        log.complete(request, "已拦截", "rule");
        ModuleLog.History history = log.history();
        assertTrue(store.read().rows().isEmpty()); store.write(history);
        store.close(); store = new ModuleLogStore(getContext(), NAME);
        assertEquals(history, store.read());
        assertFalse(store.read().toString().contains("hidden"));
        log.clear(); store.write(log.history());
        store.close(); store = new ModuleLogStore(getContext(), NAME);
        assertTrue(store.read().rows().isEmpty()); assertTrue(store.read().recording());
    }

    public void testReportAfterReopenIncludesTraceButExcludesRawOutput() {
        ModuleLog log = new ModuleLog();
        log.enabled(ModuleLog.Scope.SCRIPT, true);
        log.scriptOutput("id", "private-name", "https://example.invalid", "private-body");
        log.mark(765, "AD-CONNECT", "generation=2");
        log.trace(ADBLOCK, ModuleLog.Level.WARN, "AD-DISCONNECT", log.nextTrace(), 765,
                "private-title", "", "stage=connect status=ECONNREFUSED");
        store.write(log.history());
        store.close();
        store = new ModuleLogStore(getContext(), NAME);
        ModuleLog restored = new ModuleLog();
        restored.restore(store.read());
        String report = restored.diagnosticReport(true, true);
        assertTrue(report.contains("tab=765"));
        assertTrue(report.contains("status=ECONNREFUSED"));
        assertTrue(report.contains("event=AD-CONNECT"));
        assertFalse(report.contains("private-"));
        assertFalse(report.contains("example.invalid"));
    }

    public void testV2MigrationPreservesRowsWithoutAssigningOldOutputByName() {
        try (var db = getContext().openOrCreateDatabase(NAME, 0, null)) {
            db.execSQL("CREATE TABLE settings (id INTEGER PRIMARY KEY, recording INTEGER NOT NULL)");
            db.execSQL("INSERT INTO settings VALUES (1,1)");
            db.execSQL("CREATE TABLE history (id INTEGER PRIMARY KEY, ordering INTEGER, time INTEGER, "
                    + "level TEXT, kind TEXT, source TEXT, title TEXT, status TEXT, context TEXT, "
                    + "target_url TEXT, rule TEXT, details TEXT, count INTEGER, subject TEXT)");
            db.execSQL("INSERT INTO history VALUES "
                    + "(1,1,0,'INFO','OUTPUT','SCRIPT','same','输出','GM_log','','','old',1,''),"
                    + "(2,2,0,'ERROR','ERROR','SCRIPT','same','异常','','','','TypeError',1,'script-id'),"
                    + "(3,3,0,'WARN','EVENT','SCRIPT','GM','HTTP 404','','','','missing',1,''),"
                    + "(4,4,0,'ERROR','ERROR','SCRIPT','host','异常','','','','io',1,'runtime')");
            db.setVersion(2);
        }
        ModuleLog log = new ModuleLog();
        log.restore(store.read());
        assertTrue(log.recording());
        assertFalse(log.enabled(ModuleLog.Scope.MODULE));
        assertFalse(log.enabled(ModuleLog.Scope.SCRIPT));
        assertEquals(4, log.history().rows().size());
        assertEquals(1, log.count(new ModuleLog.Filter(ModuleLog.Scope.NETWORK, "", null, null, null, "")));
        assertEquals(1, log.count(new ModuleLog.Filter(ModuleLog.Scope.MODULE, "", null, null, null, "")));
        log.clear(new ModuleLog.Filter(ModuleLog.Scope.SCRIPT, "script-id", null, null, null, ""));
        store.write(log.history());
        store.close();
        store = new ModuleLogStore(getContext(), NAME);
        assertEquals(log.history(), store.read());
        assertEquals("old", log.history().rows().get(0).entry().details());
    }

    public void testFailedTransactionKeepsRowsSettingsAndRetryCacheConsistent() {
        ModuleLog log = new ModuleLog(); log.event(MODULE, "old", "");
        ModuleLog.History before = log.history();
        store.read(); store.write(before);
        log.clear(); log.recording(true); log.event(MODULE, "replacement", "");
        store.getWritableDatabase().execSQL("CREATE TRIGGER reject_log BEFORE INSERT ON history "
                + "BEGIN SELECT RAISE(ABORT, 'test'); END");
        try { store.write(log.history()); fail("Failed write accepted"); }
        catch (android.database.sqlite.SQLiteException expected) { }
        finally { store.getWritableDatabase().execSQL("DROP TRIGGER reject_log"); }
        try (ModuleLogStore reader = new ModuleLogStore(getContext(), NAME)) { assertEquals(before, reader.read()); }
        // Do not read through the writer: retry must use the cache retained after rollback.
        store.write(log.history());
        try (ModuleLogStore reader = new ModuleLogStore(getContext(), NAME)) { assertEquals(log.history(), reader.read()); }
    }

    public void testRestartedModelFlushesStartupAndHistoryWithoutIdCollisions() {
        ModuleLog first = new ModuleLog(); first.recording(true); first.event(MODULE, "old", "");
        first.attach(store, error -> { throw new AssertionError(error); }); first.close();
        store = new ModuleLogStore(getContext(), NAME);
        ModuleLog second = new ModuleLog(); second.event(MODULE, "new", "");
        second.attach(store, error -> { throw new AssertionError(error); }); second.close();
        store = new ModuleLogStore(getContext(), NAME);
        assertEquals(2, store.read().rows().size()); assertTrue(store.read().recording());
        assertEquals("old", store.read().rows().get(0).entry().title());
        assertEquals("new", store.read().rows().get(1).entry().title());
    }

    public void testSettingsBackupsNeitherIncludeNorRestoreLogs() throws Exception {
        try (ScriptStore settings = new ScriptStore(getContext(), null)) {
            var parts = EnumSet.allOf(BackupArchive.Part.class);
            String json = settings.backup(); byte[] zip = settings.backup(parts);
            var sections = BackupArchive.read(new ByteArrayInputStream(zip)).sections();
            ModuleLog log = new ModuleLog(); log.recording(true); log.event(MODULE, "private log", "value");
            store.read(); store.write(log.history());
            assertEquals(json, settings.backup());
            assertEquals(sections, BackupArchive.read(new ByteArrayInputStream(settings.backup(parts))).sections());
            settings.restore(json); assertEquals(log.history(), store.read());
            settings.restore(ScriptStore.previewBackup(new ByteArrayInputStream(zip), parts));
            assertEquals(log.history(), store.read());
        }
    }
}
