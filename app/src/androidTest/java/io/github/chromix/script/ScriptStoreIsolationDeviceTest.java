package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.test.AndroidTestCase;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

public final class ScriptStoreIsolationDeviceTest extends AndroidTestCase {
    private static final String SOURCE = "// ==UserScript==\n// @name undo\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";

    public void testWarmNavigationIsolatesOtherEarlyScriptsAndRestoresOnReopen() {
        String file = "warm-" + java.util.UUID.randomUUID() + ".db";
        String base = "http://127.0.0.1:1234/warm/";
        String id = "chromix-cold-" + "a".repeat(32);
        String other, disabled;
        try {
            try (ScriptStore store = new ScriptStore(getContext(), file)) {
                other = store.save(null, SOURCE, true);
                disabled = store.save(null, SOURCE.replace("@name undo", "@name disabled"), false);
                ScriptEarlyRuntime runtime = new ScriptEarlyRuntime(store, null, new JSONObject());
                try {
                    assertFalse(runtime.hasEarlyMainScript(base + "unmatched"));
                    assertTrue(runtime.needsRegistration(base + "unmatched"));
                } finally { runtime.close(); }
            }
            for (boolean noframes : new boolean[]{false, true}) {
                var row = new android.content.ContentValues();
                row.put("id", id);
                row.put("enabled", 1);
                row.put("source", "// ==UserScript==\n// @name warm\n// @include " + base + "match/*\n"
                        + (noframes ? "// @noframes\n" : "")
                        + "// @run-at document-start\n// @inject-into content\n// ==/UserScript==\nvoid 0;");
                try (ScriptStore store = new ScriptStore(getContext(), file)) {
                    assertEquals(1, ColdStartFixture.installWarm(store.getWritableDatabase(), row));
                }
                try (ScriptStore store = new ScriptStore(getContext(), file)) {
                    assertFalse(store.find(other).enabled);
                    assertFalse(store.find(disabled).enabled);
                    ScriptEarlyRuntime runtime = new ScriptEarlyRuntime(store, null, new JSONObject());
                    try {
                        assertTrue(runtime.needsRegistration(base + "match/cold"));
                        assertEquals(!noframes, runtime.needsRegistration(base + "unmatched"));
                        store.policy("global", false);
                        assertFalse(runtime.needsRegistration(base + "match/cold"));
                        assertFalse(runtime.needsRegistration(base + "unmatched"));
                        store.policy("global", true);
                    } finally { runtime.close(); }
                }
                try (ScriptStore store = new ScriptStore(getContext(), file)) {
                    ColdStartFixture.remove(store.getWritableDatabase(), id, true);
                }
                try (ScriptStore store = new ScriptStore(getContext(), file)) {
                    assertNull(store.find(id));
                    assertTrue(store.find(other).enabled);
                    assertFalse(store.find(disabled).enabled);
                }
            }
        } finally { getContext().deleteDatabase(file); }
    }

    public void testSearchResetSurvivesReopenAndOnlyAcknowledgesCurrentRequest() {
        String file = "reset-" + java.util.UUID.randomUUID() + ".db";
        try {
            String first;
            try (ScriptStore store = new ScriptStore(getContext(), file)) {
                assertNull(store.searchEngineResetRequest());
                ModuleSettings.writeModuleSettingInTx(store.getWritableDatabase(), "pending_search_engine_reset", "true");
                assertEquals("true", store.searchEngineResetRequest());
                assertTrue(store.completeSearchEngineReset("true"));
                store.scheduleSearchEngineReset();
                first = store.searchEngineResetRequest();
                assertNotNull(first);
            }
            try (ScriptStore store = new ScriptStore(getContext(), file)) {
                assertEquals(first, store.searchEngineResetRequest());
                store.scheduleSearchEngineReset();
                String second = store.searchEngineResetRequest();
                assertNotNull(second);
                assertFalse(store.completeSearchEngineReset(first));
                assertEquals(second, store.searchEngineResetRequest());
                assertTrue(store.completeSearchEngineReset(second));
                assertNull(store.searchEngineResetRequest());
                assertFalse(store.completeSearchEngineReset(second));
            }
        } finally { getContext().deleteDatabase(file); }
    }

    public void testUndoPreservesDataAndOrderAcrossReopen() throws Exception {
        String file = "undo-" + java.util.UUID.randomUUID() + ".db";
        String before, id;
        try {
            try (ScriptStore store = new ScriptStore(getContext(), file)) {
                id = store.installOnline(null, SOURCE, "https://example.test/script.user.js");
                store.enable(id, false);
                store.save(null, SOURCE.replace("@name undo", "@name next"), true);
                store.changeValues(id, new JSONObject().put("key", "{\"value\":42}"), null);
                store.addExclusion(id, "/#private$/");
                store.policy("script:" + id + ":example.test", false);
                store.policy(ScriptStore.cookiePermission(id), true);
                store.cacheAssets(store.find(id), new JSONObject().put("format", ScriptDependencies.CACHE_FORMAT)
                        .put("payload", "x".repeat(3 * 1024 * 1024)));
                before = store.backup();
                try (var deleted = store.deleteForUndo(id)) {
                    assertNull(store.find(id));
                    assertEquals(0, store.values(id).length());
                    assertTrue(store.exclusions(id).rules.isEmpty());
                    assertTrue(store.allowed("script:" + id + ":example.test"));
                    assertFalse(store.optedIn(ScriptStore.cookiePermission(id)));
                    deleted.restore();
                }
                assertEquals(before, store.backup());
                assertTrue(store.optedIn(ScriptStore.cookiePermission(id)));
                assertFalse(store.allowed("script:" + id + ":example.test"));
            }
            try (ScriptStore reopened = new ScriptStore(getContext(), file)) {
                assertEquals(before, reopened.backup());
                assertEquals(id, reopened.all().get(0).id);
                assertEquals(3 * 1024 * 1024, reopened.assets(reopened.find(id)).getString("payload").length());
            }
        } finally { getContext().deleteDatabase(file); }
    }

    public void testUndoRejectsConflictAndRollsBackPartialRestore() throws Exception {
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            String id = store.save(null, SOURCE, true);
            store.addExclusion(id, "/#private$/");
            try (var deleted = store.deleteForUndo(id)) {
                String replacement = store.save(null, SOURCE, false);
                try { deleted.restore(); fail("duplicate identity"); }
                catch (IllegalStateException expected) { assertFalse(store.find(replacement).enabled); }
                store.delete(replacement);
                store.getWritableDatabase().execSQL("CREATE TRIGGER fail_undo BEFORE INSERT ON script_rules BEGIN SELECT RAISE(ABORT,'test'); END");
                try { deleted.restore(); fail("trigger"); }
                catch (android.database.sqlite.SQLiteException expected) {
                    assertEquals(0, android.database.DatabaseUtils.queryNumEntries(store.getReadableDatabase(), "scripts"));
                }
                store.getWritableDatabase().execSQL("DROP TRIGGER fail_undo");
                deleted.restore();
            }
            store.deleteForUndo(id).close();
            assertNull(store.find(id));
            try { store.save(id, SOURCE, true); fail("stale save recreated deleted script"); }
            catch (IllegalArgumentException expected) { assertTrue(store.all().isEmpty()); }
        }
    }

    public void testPolicyMissWaitsForWriterAndRechecksCache() throws Exception {
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            store.getWritableDatabase();
            assertTrue(store.allowed("unset"));
            assertFalse(store.optedIn("unset"));
            var read = new java.util.concurrent.FutureTask<>(() -> store.allowed("global"));
            Thread reader = new Thread(read);
            synchronized (store) {
                reader.start();
                long deadline = android.os.SystemClock.uptimeMillis() + 2000;
                while (reader.getState() != Thread.State.BLOCKED && !read.isDone()
                        && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(5);
                assertEquals(Thread.State.BLOCKED, reader.getState());
                store.policy("global", false);
            }
            assertFalse(read.get(2, java.util.concurrent.TimeUnit.SECONDS));
            assertFalse(store.allowed("global"));
        }
    }

    public void testChromeSettingsMissWaitsForWriterAndHitsStayNonBlocking() throws Exception {
        // Return an already open connection so SQLiteOpenHelper's own lock cannot mask a race.
        try (SQLiteOpenHelper helper = new SQLiteOpenHelper(getContext(), null, null, 1) {
            private final SQLiteDatabase opened = getWritableDatabase();
            @Override public void onCreate(SQLiteDatabase db) { ModuleSettings.createModuleSettings(db); }
            @Override public void onUpgrade(SQLiteDatabase db, int from, int to) { }
            @Override public SQLiteDatabase getReadableDatabase() { return opened; }
        }) {
            ModuleSettings settings = new ModuleSettings(helper);
            for (String key : new String[]{"disableWebRtc", "disableQuic", "externalDownloader", "externalDownloaderEnabled"}) {
                java.util.concurrent.Callable<Object> read = () -> switch (key) {
                    case "disableWebRtc" -> settings.webRtcBlocked();
                    case "disableQuic" -> settings.quicDisabled();
                    case "externalDownloader" -> settings.externalDownloader();
                    default -> settings.externalDownloaderEnabled();
                };
                Object expected = key.equals("externalDownloader") ? "com.example.download" : true;
                FutureTask<Object> miss = new FutureTask<>(read);
                Thread reader = new Thread(miss);
                synchronized (helper) {
                    settings.invalidateChrome();
                    reader.start();
                    long deadline = android.os.SystemClock.uptimeMillis() + 2000;
                    while (reader.getState() != Thread.State.BLOCKED && !miss.isDone()
                            && android.os.SystemClock.uptimeMillis() < deadline) Thread.sleep(5);
                    assertEquals(key, Thread.State.BLOCKED, reader.getState());
                    ModuleSettings.writeModuleSettingInTx(helper.getWritableDatabase(), key, expected.toString());
                    settings.invalidateChrome();
                }
                assertEquals(key, expected, miss.get(2, TimeUnit.SECONDS));
                synchronized (helper) {
                    FutureTask<Object> hit = new FutureTask<>(read);
                    new Thread(hit).start();
                    assertEquals(key, expected, hit.get(2, TimeUnit.SECONDS));
                }
            }
        }
    }

    public void testIndependentStoresAndNativeDiagnostics() throws Exception {
        try (ScriptStore first = new ScriptStore(getContext(), null); ScriptStore second = new ScriptStore(getContext(), null)) {
            String source = "// ==UserScript==\n// @name unrelated\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
            String id = first.save(null, source, false);
            String before = first.backup();
            nativeChecks(getContext(), second);
            assertTrue(second.all().isEmpty()); assertNull(second.find(id));
            assertEquals(before, first.backup()); assertFalse(first.find(id).enabled);
        }
    }

    private static void nativeChecks(android.content.Context context, ScriptStore isolated) throws Exception {
        String source = "// ==UserScript==\n// @name 内置规则验证\n// @namespace store-isolation\n"
                + "// @include /^https:\\/\\/example\\.test\\/items\\/\\d+(?:#.*)?$/\n// @exclude /#private$/\n// ==/UserScript==\nvoid 0;";
        String id = isolated.save(null, source, true);
        String allowed = "https://example.test/items/42#public", excluded = "https://example.test/items/42#private";
        require(isolated.runnable(isolated.find(id), allowed), "正则 include 未匹配");
        require(!isolated.runnable(isolated.find(id), excluded), "exclude 未优先处理片段");
        isolated.addExclusion(id, "/#public$/");
        require(!isolated.runnable(isolated.find(id), allowed), "自定义排除未生效");
        isolated.save(id, source + "\n// 更新", true);
        require(!isolated.runnable(isolated.find(id), allowed), "源码更新丢失自定义排除");
        isolated.changeValues(id, new JSONObject().put("key", "{\"value\":42}"), new JSONArray());
        String backup = isolated.backup();
        try (ScriptStore restored = new ScriptStore(context, null)) {
            restored.restore(backup);
            require(restored.find(id).script.source.equals(source + "\n// 更新"), "备份源码变化");
            require(!restored.runnable(restored.find(id), allowed), "备份排除丢失");
            require(Integer.valueOf(42).equals(new JSONObject(restored.values(id).getString("key")).get("value")), "备份 GM 数据丢失");
            String before = restored.backup();
            try { restored.restore("{}"); throw new IllegalStateException("无效备份意外通过"); }
            catch (IllegalArgumentException | org.json.JSONException expected) { require(before.equals(restored.backup()), "无效备份改变原数据"); }
        }
        isolated.removeExclusion(id, "/#public$/");
        require(isolated.runnable(isolated.find(id), allowed), "删除排除未恢复匹配"); isolated.delete(id);
    }

    private static void require(boolean condition, String message) {
        assertTrue(message, condition);
    }

    public void testFailedInstallAndValueBatchPreserveCachedStateAndRevisions() throws Exception {
        String file = "rollback-" + java.util.UUID.randomUUID() + ".db";
        String id;
        try {
            try (ScriptStore store = new ScriptStore(getContext(), file)) {
                id = store.save(null, SOURCE, true);
                var base = store.find(id);
                var values = new JSONObject().put("stable", "{\"value\":42}");
                store.changeValues(id, values, null);
                store.cacheAssets(base, new JSONObject().put("format", ScriptDependencies.CACHE_FORMAT)
                        .put("payload", "old"));
                long scripts = store.scriptConfigurationRevision(), gm = store.valuesRevision();
                store.changeValues(id, values, null);
                try {
                    store.changeValues(id, new JSONObject().put("stable", "{}"), new JSONArray().put(5));
                    fail("invalid removal accepted");
                } catch (IllegalArgumentException expected) { }
                store.getWritableDatabase().execSQL("CREATE TRIGGER reject_assets BEFORE INSERT ON script_assets "
                        + "BEGIN SELECT RAISE(ABORT,'test'); END");
                try {
                    store.installOnline(base, SOURCE + "\nvoid 1;", "https://example.test/test.user.js", "{}");
                    fail("asset failure ignored");
                } catch (android.database.sqlite.SQLiteException | IllegalStateException expected) { }
                assertTrue(base.sameContent(store.find(id)));
                assertEquals("old", store.assets(base).getString("payload"));
                assertEquals(values.toString(), store.values(id).toString());
                assertEquals(scripts, store.scriptConfigurationRevision());
                assertEquals(gm, store.valuesRevision());
                store.enable(id, false);
                store.saveEdited(base, SOURCE + "\nvoid 2;");
                assertFalse(store.find(id).enabled);
                assertEquals(scripts + 2, store.scriptConfigurationRevision());
                assertEquals(gm, store.valuesRevision());
            }
            try (ScriptStore reopened = new ScriptStore(getContext(), file)) {
                assertFalse(reopened.find(id).enabled);
                assertTrue(reopened.find(id).script.source.contains("void 2;"));
                assertEquals(1, reopened.values(id).length());
                assertEquals("{\"value\":42}", reopened.values(id).getString("stable"));
            }
        } finally { getContext().deleteDatabase(file); }
    }
}
