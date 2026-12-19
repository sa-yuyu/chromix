package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import android.test.AndroidTestCase;
import org.json.JSONObject;

public final class ScriptOnlineDeviceTest extends AndroidTestCase {
    private ScriptStore store;
    private static final String URL = "https://example.test/s.user.js";
    private static final String SOURCE = "// ==UserScript==\n// @name online\n// @version 1\n"
            + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase("chrome_userscripts.db"); store = new ScriptStore(getContext());
    }
    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase("chrome_userscripts.db"); super.tearDown();
    }
    public void testFailedAssetCommitRestoresSourceAndCache() throws Exception {
        String first = SOURCE.replace("// @match", "// @require data:text/javascript,old\n// @match");
        String second = first.replace("@version 1", "@version 2").replace(",old", ",next");
        String id = store.installOnline(null, first, URL);
        ScriptStore.Entry expected = store.find(id);
        store.cacheAssets(expected, ScriptDependencies.load(expected.script, new ScriptNetwork.Cancellation()));
        var assets = ScriptDependencies.load(UserScript.parse(second), new ScriptNetwork.Cancellation());
        store.getWritableDatabase().execSQL("CREATE TEMP TRIGGER fail_asset BEFORE INSERT ON script_assets "
                + "BEGIN SELECT RAISE(ABORT, 'asset write failed'); END");
        try { store.installOnline(expected, second, URL, assets.toString()); fail("Partial commit"); }
        catch (android.database.sqlite.SQLiteException expectedFailure) { }
        assertEquals("1", store.find(id).script.version);
        store.close(); store = new ScriptStore(getContext());
        assertEquals("old", store.assets(store.find(id)).getJSONArray("requires").getString(0));
        store.installOnline(store.find(id), second, URL, assets.toString());
        store.close(); store = new ScriptStore(getContext());
        assertEquals("2", store.find(id).script.version);
        assertEquals("next", store.assets(store.find(id)).getJSONArray("requires").getString(0));
    }
    public void testOnlineUpdateKeepsLatestEnableFlagsAndOriginThroughBackup() throws Exception {
        String id = store.installOnline(null, SOURCE, URL);
        ScriptStore.Entry expected = store.find(id);
        store.enable(id, false); store.policy("script:" + id + ":example.test", false);
        store.installOnline(expected, SOURCE.replace("@version 1", "@version 2"), URL);
        assertFalse(store.find(id).enabled); assertFalse(store.allowed("script:" + id + ":example.test"));
        store.save(id, store.find(id).script.source + "\n// edited", false);
        assertEquals(URL, store.find(id).sourceUrl);
        String backup = store.backup(); store.delete(id); store.restore(backup);
        store.close(); store = new ScriptStore(getContext());
        assertEquals(URL, store.find(id).sourceUrl); assertEquals("2", store.find(id).script.version);
    }
    public void testStalePreviewAndDuplicateInstallNeverOverwrite() throws Exception {
        String id = store.installOnline(null, SOURCE, URL); ScriptStore.Entry expected = store.find(id);
        store.save(id, SOURCE + "\n// changed", true); String before = store.backup();
        try { store.installOnline(expected, SOURCE, URL); fail("Stale update accepted"); }
        catch (IllegalStateException correct) { }
        try { store.installOnline(null, SOURCE, URL); fail("Duplicate import accepted"); }
        catch (IllegalArgumentException correct) { }
        assertEquals(before, store.backup());
        store.delete(id);
        try { store.installOnline(expected, SOURCE, URL); fail("Deleted script recreated"); }
        catch (IllegalStateException correct) { }
        assertTrue(store.all().isEmpty());
    }
    public void testSameVersionReinstallKeepsDataSettingsAndScriptIdentity() throws Exception {
        String id = store.installOnline(null, SOURCE, URL);
        ScriptStore.Entry expected = store.find(id);
        store.enable(id, false); store.policy("script:" + id + ":example.test", false);
        store.policy(ScriptStore.cookiePermission(id), true);
        store.addExclusion(id, "https://example.test/private/*");
        store.changeValues(id, new JSONObject().put("saved", "{\"value\":42}"), new org.json.JSONArray());
        String replacement = SOURCE + "\n// replaced without changing version";
        ScriptRemote remote = new ScriptRemote(url -> replacement);
        UserScript downloaded = remote.downloadReplacement(expected.script, ScriptRemote.replacementUrl(expected.script, expected.sourceUrl));
        assertEquals(id, store.installOnline(expected, downloaded.source, URL));
        store.close(); store = new ScriptStore(getContext());
        assertEquals(1, store.all().size()); assertEquals(replacement, store.find(id).script.source);
        assertEquals("1", store.find(id).script.version); assertEquals(URL, store.find(id).sourceUrl);
        assertFalse(store.find(id).enabled); assertFalse(store.allowed("script:" + id + ":example.test"));
        assertTrue(store.allowed(ScriptStore.cookiePermission(id)));
        assertEquals(java.util.List.of("https://example.test/private/*"), store.exclusions(id).rules);
        assertEquals("{\"value\":42}", store.values(id).getString("saved"));
    }
    public void testOlderBackupsDefaultToNoOriginAndBadOriginFailsPreflight() throws Exception {
        String id = store.installOnline(null, SOURCE, URL); String before = store.backup();
        JSONObject backup = new JSONObject(before);
        JSONObject entry = backup.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0);
        entry.put("sourceUrl", "file:///tmp/a");
        try { store.restore(backup.toString()); fail("Bad origin accepted"); }
        catch (IllegalArgumentException correct) { }
        assertEquals(before, store.backup());
        entry.remove("sourceUrl"); store.restore(backup.toString()); assertEquals("", store.find(id).sourceUrl);
    }
    public void testVersionTwoMigrationPreservesEverything() throws Exception {
        store.close();
        SQLiteDatabase db = getContext().openOrCreateDatabase("chrome_userscripts.db", 0, null);
        db.execSQL("CREATE TABLE scripts (id TEXT PRIMARY KEY, source TEXT NOT NULL, enabled INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE policy (key TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE module_settings (section TEXT PRIMARY KEY, payload TEXT NOT NULL)");
        String id = java.util.UUID.randomUUID().toString();
        db.execSQL("INSERT INTO scripts VALUES (?, ?, 0)", new Object[]{id, SOURCE});
        db.execSQL("INSERT INTO policy VALUES ('global', 0)"); db.setVersion(2); db.close();
        store = new ScriptStore(getContext());
        assertEquals(SOURCE, store.find(id).script.source); assertFalse(store.find(id).enabled);
        assertFalse(store.allowed("global")); assertEquals("", store.find(id).sourceUrl);
        assertEquals(10, store.getReadableDatabase().getVersion()); assertEquals(0, store.find(id).updatedAt);
    }
}
