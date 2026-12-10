package io.github.chromix.script;

import android.database.sqlite.SQLiteDatabase;
import android.test.AndroidTestCase;
import org.json.JSONObject;

public final class ScriptTimestampDeviceTest extends AndroidTestCase {
    private ScriptStore store;
    private static final String SOURCE = "// ==UserScript==\n// @name dated\n// @version 1\n"
            + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase("chrome_userscripts.db"); store = new ScriptStore(getContext());
    }
    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase("chrome_userscripts.db"); super.tearDown();
    }
    public void testContentTimestampSurvivesTogglesNoOpSaveBackupAndRestart() throws Exception {
        long before = System.currentTimeMillis();
        String id = store.save(null, SOURCE, true);
        long date = store.find(id).updatedAt;
        assertTrue(date >= before && date <= System.currentTimeMillis());
        store.enable(id, false); store.policy("global", false); store.save(id, SOURCE, false);
        assertEquals(date, store.find(id).updatedAt);
        String backup = store.backup(); store.delete(id); store.restore(backup);
        store.close(); store = new ScriptStore(getContext());
        assertEquals(date, store.find(id).updatedAt);
        assertEquals(new JSONObject(backup).getJSONObject("userscripts").toString(),
                new JSONObject(store.backup()).getJSONObject("userscripts").toString());
    }
    public void testOnlineAndEditorChangesSetDateButStaleUpdateCannotChangeIt() throws Exception {
        String id = store.save(null, SOURCE, false);
        store.getWritableDatabase().execSQL("UPDATE scripts SET updated_at = 123 WHERE id = ?", new Object[]{id});
        ScriptStore.Entry old = store.find(id);
        store.installOnline(old, SOURCE.replace("@version 1", "@version 2"), "https://example.test/s.user.js");
        assertTrue(store.find(id).updatedAt > 123); assertFalse(store.find(id).enabled);
        String before = store.backup();
        try { store.installOnline(old, SOURCE, "https://example.test/s.user.js"); fail("Stale update accepted"); }
        catch (IllegalStateException expected) { }
        assertEquals(before, store.backup());
        store.getWritableDatabase().execSQL("UPDATE scripts SET updated_at = 123 WHERE id = ?", new Object[]{id});
        store.save(id, SOURCE + "\n// edited", false); assertTrue(store.find(id).updatedAt > 123);
    }
    public void testMissingTimestampIsUnknownAndInvalidBackupDoesNotReplaceData() throws Exception {
        String id = store.save(null, SOURCE, true); String before = store.backup();
        for (Object value : new Object[]{-1, 1.5, "123", JSONObject.NULL, 253402300800000L}) {
            JSONObject root = new JSONObject(before);
            root.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).put("updatedAt", value);
            try { store.restore(root.toString()); fail("Invalid date accepted: " + value); }
            catch (IllegalArgumentException expected) { }
            assertEquals(before, store.backup());
        }
        JSONObject legacy = new JSONObject(before);
        legacy.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0).remove("updatedAt");
        store.restore(legacy.toString()); assertEquals(0, store.find(id).updatedAt);
    }
    public void testVersionThreeMigrationDoesNotInventDatesOrLoseOrigin() throws Exception {
        store.close();
        SQLiteDatabase db = getContext().openOrCreateDatabase("chrome_userscripts.db", 0, null);
        db.execSQL("CREATE TABLE scripts (id TEXT PRIMARY KEY, source TEXT NOT NULL, enabled INTEGER NOT NULL, source_url TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE TABLE policy (key TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE module_settings (section TEXT PRIMARY KEY, payload TEXT NOT NULL)");
        String id = java.util.UUID.randomUUID().toString();
        db.execSQL("INSERT INTO scripts VALUES (?, ?, 0, 'https://example.test/s.user.js')", new Object[]{id, SOURCE});
        db.execSQL("INSERT INTO policy VALUES ('global', 0)"); db.setVersion(3); db.close();
        store = new ScriptStore(getContext());
        assertEquals(9, store.getReadableDatabase().getVersion()); assertEquals(0, store.find(id).updatedAt);
        assertEquals(SOURCE, store.find(id).script.source); assertFalse(store.find(id).enabled);
        assertFalse(store.allowed("global")); assertEquals("https://example.test/s.user.js", store.find(id).sourceUrl);
    }
}
