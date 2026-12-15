package io.github.chromix.script;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;

/** Uses the module test application's data, never Chrome's database. */
public final class ScriptStoreDeviceTest extends AndroidTestCase {
    private ScriptStore store;
    private String source(String name) {
        return "// ==UserScript==\n// @name " + name + "\n// @namespace tests\n"
                + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
    }
    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase("chrome_userscripts.db");
        store = new ScriptStore(getContext());
    }
    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase("chrome_userscripts.db"); super.tearDown();
    }
    public void testFailedAdBlockWriteDoesNotPublishConfigOrRevision() throws Exception {
        var db = store.getWritableDatabase();
        String original = store.adBlockConfig().toJson().toString();
        long revision = store.adBlockRevision();
        String rule = "||blocked.test^";
        db.execSQL("CREATE TEMP TRIGGER reject_adblock BEFORE INSERT ON module_settings "
                + "WHEN NEW.section='adblock' BEGIN SELECT RAISE(ABORT, 'test rollback'); END");
        try {
            store.updateAdBlockField("customRules", rule, original, () -> true);
            fail("Expected write to abort");
        } catch (android.database.sqlite.SQLiteConstraintException expected) {
            assertTrue(expected.getMessage().contains("test rollback"));
            assertFalse(db.inTransaction());
        } finally {
            db.execSQL("DROP TRIGGER reject_adblock");
        }
        assertEquals(revision, store.adBlockRevision());
        assertEquals(original, store.adBlockConfig().toJson().toString());
        try (var cursor = db.rawQuery("SELECT payload FROM module_settings WHERE section='adblock'", null)) {
            assertTrue(cursor.moveToFirst());
            assertEquals(original, cursor.getString(0));
        }
        store.updateAdBlockField("customRules", rule, original, () -> true);
        assertEquals(revision + 1, store.adBlockRevision());
        assertEquals(rule, store.adBlockConfig().toJson().getString("customRules"));
    }

    public void testSaveUpdatePersistenceAndDuplicateIdentity() {
        String id = store.save(null, source("one"), true);
        store.close(); store = new ScriptStore(getContext());
        assertEquals("one", store.find(id).script.name);
        assertTrue(store.runnable(store.find(id), "https://example.test/page"));
        assertFalse(store.runnable(store.find(id), "https://other.test/page"));
        try { store.save(null, source("one"), true); fail("Duplicate identity accepted"); }
        catch (IllegalArgumentException expected) { }
        store.save(id, source("renamed"), false);
        assertEquals(1, store.all().size()); assertFalse(store.find(id).enabled);
    }
    public void testUpdatesKeepDefaultOrderAfterReopen() {
        String first = store.save(null, source("one"), true);
        String middle = store.save(null, source("two"), false);
        String last = store.save(null, source("three"), true);
        String updated = source("two") + "\n// updated";
        String origin = "https://example.test/two.user.js";
        store.installOnline(store.find(middle), updated, origin);
        assertEquals(middle, store.all().get(1).id);
        store.installOnline(store.find(middle), updated, origin);
        store.save(first, source("renamed"), true);
        store.close();
        store = new ScriptStore(getContext());
        var entries = store.all();
        assertEquals(3, entries.size());
        assertEquals(first, entries.get(0).id);
        assertEquals("renamed", entries.get(0).script.name);
        assertEquals(middle, entries.get(1).id);
        assertEquals(updated, entries.get(1).script.source);
        assertEquals(origin, entries.get(1).sourceUrl);
        assertFalse(entries.get(1).enabled);
        assertEquals(last, entries.get(2).id);
    }

    public void testPolicyLayersAndDeleteCleanup() {
        String id = store.save(null, source("one"), true);
        String url = "https://example.test/page";
        for (String key : new String[]{"global", "site:example.test", "script:" + id + ":example.test"}) {
            store.policy(key, false); assertFalse(store.runnable(store.find(id), url));
            store.policy(key, true); assertTrue(store.runnable(store.find(id), url));
        }
        store.policy("script:" + id + ":example.test", false);
        store.delete(id); assertNull(store.find(id));
        assertTrue(store.allowed("script:" + id + ":example.test"));
    }
    public void testBackupRoundTripKeepsIdsSourceAndPolicies() throws Exception {
        String id = store.save(null, source("one"), true);
        store.policy("global", false);
        String backup = store.backup();
        store.save(null, source("two"), true);
        assertEquals(1, store.restore(backup));
        assertEquals(1, store.all().size()); assertEquals(source("one"), store.find(id).script.source);
        assertFalse(store.allowed("global"));
    }
    public void testMalformedRestoreRollsBackScriptsAndPolicies() throws Exception {
        String id = store.save(null, source("original"), true); store.policy("global", false);
        JSONObject damaged = new JSONObject(store.backup());
        damaged.getJSONObject("userscripts").getJSONArray("scripts").put(new JSONObject().put("id", "not-a-uuid").put("source", source("bad")).put("enabled", true));
        try { store.restore(damaged.toString()); fail("Invalid restore accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(1, store.all().size()); assertEquals("original", store.find(id).script.name);
        assertFalse(store.allowed("global"));
    }
    public void testDuplicateBackupAndUnsupportedScriptFailClosed() throws Exception {
        String id = store.save(null, source("one"), true);
        JSONObject backup = new JSONObject(store.backup());
        JSONArray entries = backup.getJSONObject("userscripts").getJSONArray("scripts"); entries.put(entries.getJSONObject(0));
        try { store.restore(backup.toString()); fail("Duplicate restore accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(1, store.all().size());
        store.save(id, source("one").replace("// @namespace", "// @unwrap\n// @namespace"), true);
        assertFalse(store.runnable(store.find(id), "https://example.test/page"));
    }

    public void testPreviewAndInvalidFieldDoNotChangeData() throws Exception {
        String id = store.save(null, source("original"), false);
        store.policy("global", false);
        String before = store.backup();
        assertEquals(1, ScriptStore.validateBackup(before));
        assertEquals(before, store.backup());
        JSONObject damaged = new JSONObject(before);
        damaged.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).put("enabled", "true");
        try { store.restore(damaged.toString()); fail("Coerced boolean accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(before, store.backup());
        store.save(id, source("original") + "\n// updated", false);
        assertFalse(store.find(id).enabled); assertFalse(store.allowed("global"));
    }

    public void testInsertFailureRollsBackWholeRestore() throws Exception {
        store.save(null, source("original"), true); store.policy("global", false);
        String before = store.backup();
        store.getWritableDatabase().execSQL("CREATE TRIGGER fail_restore BEFORE INSERT ON scripts "
                + "BEGIN SELECT RAISE(ABORT, 'test insert failure'); END");
        try { store.restore(before); fail("Insert failure ignored"); }
        catch (android.database.sqlite.SQLiteException expected) { }
        finally { store.getWritableDatabase().execSQL("DROP TRIGGER fail_restore"); }
        assertEquals(before, store.backup());
    }
}
