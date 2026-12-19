package io.github.chromix.script;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.List;

/** Tests only the module test application's database, never Chrome's private data. */
public final class ScriptExclusionsDeviceTest extends AndroidTestCase {
    private ScriptStore store;
    private static final String SOURCE = "// ==UserScript==\n// @name Exclusions\n// @version 1\n"
            + "// @match *://*.example.com/*\n// ==/UserScript==\nvoid 0;";
    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase("chrome_userscripts.db"); store = new ScriptStore(getContext());
    }
    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase("chrome_userscripts.db"); super.tearDown();
    }

    public void testScopePersistenceUpdatesAndDeletionDoNotModifySource() throws Exception {
        String id = store.save(null, SOURCE, true);
        String other = store.save(null, SOURCE.replace("@name Exclusions", "@name Other"), true);
        long updated = store.find(id).updatedAt;
        store.addExclusion(id, "*://example.com/private/*");
        store.addExclusion(id, "*://EXAMPLE.COM/private/*");
        assertEquals(1, store.exclusions(id).rules.size());
        assertEquals(SOURCE, store.find(id).script.source); assertEquals(updated, store.find(id).updatedAt);
        assertFalse(store.runnable(store.find(id), "https://example.com/private/a"));
        assertTrue(store.runnable(store.find(id), "https://example.com/public"));
        assertTrue(store.runnable(store.find(other), "https://example.com/private/a"));
        assertFalse(store.runnable(store.find(id), "https://elsewhere.test/private/a"));
        store.installOnline(store.find(id), SOURCE.replace("@version 1", "@version 2"), "https://example.com/test.user.js");
        store.close(); store = new ScriptStore(getContext());
        assertFalse(store.runnable(store.find(id), "https://example.com/private/a"));
        store.replaceExclusion(id, "*://example.com/private/*", "*://example.com/other/*");
        assertTrue(store.runnable(store.find(id), "https://example.com/private/a"));
        assertFalse(store.runnable(store.find(id), "https://example.com/other/a"));
        store.delete(id); assertTrue(store.exclusions(id).rules.isEmpty());
        try { store.addExclusion(id, "*://*/*"); fail(); } catch (IllegalStateException expected) { }
    }

    public void testWholeBackupRoundTripAndOldBackupDefault() throws Exception {
        String id = store.save(null, SOURCE, true);
        store.policy("script:" + id + ":old.example.com", false);
        store.policy(ScriptStore.cookiePermission(id), false);
        String old = store.backup();
        store.addExclusion(id, "*://example.com/news/*");
        String backup = store.backup();
        store.delete(id); store.restore(backup);
        JSONObject expectedUserscripts = new JSONObject(backup).getJSONObject("userscripts");
        expectedUserscripts.getJSONObject("policies").remove(ScriptStore.cookiePermission(id));
        assertEquals(expectedUserscripts.toString(),
                new JSONObject(store.backup()).getJSONObject("userscripts").toString());
        assertFalse(store.optedIn(ScriptStore.cookiePermission(id)));
        assertEquals(List.of("old.example.com"), store.legacyExcludedSites(id));
        assertTrue(store.excluded(id, "https://old.example.com/"));
        JSONObject legacy = new JSONObject(old);
        legacy.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).remove("excludeMatch");
        store.restore(legacy.toString());
        assertTrue(store.exclusions(id).rules.isEmpty());
        assertTrue(store.excluded(id, "https://old.example.com/"));
        store.policy("script:" + id + ":old.example.com", true);
        assertTrue(store.legacyExcludedSites(id).isEmpty());
    }

    public void testRegexRulesSurviveBackupUpdatesAndEditingWithoutChangingSource() throws Exception {
        String id = store.save(null, SOURCE, true);
        long updated = store.find(id).updatedAt;
        store.addExclusion(id, "/\\/private(?:[/?#]|$)/");
        store.addExclusion(id, "/#blocked$/");
        assertEquals(SOURCE, store.find(id).script.source); assertEquals(updated, store.find(id).updatedAt);
        assertFalse(store.runnable(store.find(id), "https://example.com/private/a"));
        assertFalse(store.runnable(store.find(id), "https://example.com/public#BLOCKED"));
        assertTrue(store.runnable(store.find(id), "https://example.com/public"));
        String backup = store.backup(); store.delete(id); store.restore(backup);
        assertEquals(new JSONObject(backup).getJSONObject("userscripts").toString(),
                new JSONObject(store.backup()).getJSONObject("userscripts").toString());
        assertEquals(2, store.exclusions(id).regexPrograms().size());
        store.installOnline(store.find(id), SOURCE.replace("@version 1", "@version 2"), "https://example.com/test.user.js");
        store.replaceExclusion(id, "/#blocked$/", "/#hidden$/");
        assertTrue(store.runnable(store.find(id), "https://example.com/public#blocked"));
        assertFalse(store.runnable(store.find(id), "https://example.com/public#hidden"));
        store.removeExclusion(id, "/#hidden$/");
        assertTrue(store.runnable(store.find(id), "https://example.com/public#hidden"));
        String before = store.backup();
        JSONObject invalid = new JSONObject(before);
        invalid.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0)
                .put("excludeMatch", new JSONArray().put("/[/"));
        try { store.restore(invalid.toString()); fail(); } catch (IllegalArgumentException expected) { }
        assertEquals(before, store.backup());
    }

    public void testInvalidBackupAndStorageFailureRollBackEverything() throws Exception {
        String id = store.save(null, SOURCE, true); store.addExclusion(id, "*://example.com/news/*");
        String before = store.backup();
        for (Object malformed : new Object[]{"not an array", new JSONArray().put(false), new JSONArray().put("https://*evil.com/*")}) {
            JSONObject backup = new JSONObject(before);
            backup.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).put("excludeMatch", malformed);
            try { store.restore(backup.toString()); fail(); } catch (IllegalArgumentException | org.json.JSONException expected) { }
            assertEquals(before, store.backup());
        }
        JSONObject backup = new JSONObject(before);
        backup.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0)
                .put("source", SOURCE.replace("@version 1", "@version 9"));
        store.getWritableDatabase().execSQL("CREATE TRIGGER reject_rules BEFORE INSERT ON script_rules BEGIN SELECT RAISE(ABORT, 'test'); END");
        try { store.restore(backup.toString()); fail(); }
        catch (IllegalStateException | android.database.sqlite.SQLiteException expected) { }
        finally { store.getWritableDatabase().execSQL("DROP TRIGGER reject_rules"); }
        assertEquals(before, store.backup());
    }

    public void testVersionFiveMigrationKeepsLegacyScopeAndPermissions() throws Exception {
        String id = store.save(null, SOURCE, true);
        store.policy("script:" + id + ":example.com", false);
        store.policy(ScriptStore.cookiePermission(id), true);
        store.getWritableDatabase().execSQL("DROP TABLE script_rules");
        store.getWritableDatabase().setVersion(5); store.close(); store = new ScriptStore(getContext());
        assertEquals(10, store.getReadableDatabase().getVersion());
        assertEquals(SOURCE, store.find(id).script.source);
        assertTrue(store.exclusions(id).rules.isEmpty());
        assertFalse(store.runnable(store.find(id), "https://example.com/a"));
        assertTrue(store.optedIn(ScriptStore.cookiePermission(id)));
        store.addExclusion(id, "*://example.com/news/*");
        assertEquals(1, store.exclusions(id).rules.size());
    }

    public void testBundledPublicSuffixData() {
        assertEquals("example.co.uk", ScriptDomains.registrable("www.example.co.uk"));
        assertEquals("user.github.io", ScriptDomains.registrable("a.user.github.io"));
        assertEquals("", ScriptDomains.registrable("github.io"));
    }
}
