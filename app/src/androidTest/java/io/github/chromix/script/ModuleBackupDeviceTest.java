package io.github.chromix.script;



import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockPresets;
import io.github.chromix.core.BackupArchive;
import android.database.sqlite.SQLiteDatabase;
import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import java.util.Map;
import static io.github.chromix.core.BackupArchive.Part.*;

/** Whole-module restores run against the test application's SQLite database. */
public final class ModuleBackupDeviceTest extends AndroidTestCase {
    private ScriptStore store;
    private static final String SOURCE = "// ==UserScript==\n// @name original\n"
            + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";

    @Override public void setUp() throws Exception {
        super.setUp(); getContext().deleteDatabase("chrome_userscripts.db"); store = new ScriptStore(getContext());
    }

    @Override public void tearDown() throws Exception {
        store.close(); getContext().deleteDatabase("chrome_userscripts.db"); super.tearDown();
    }

    private AdBlockConfig config() throws Exception {
        return AdBlockConfig.parse(new JSONObject().put("version", 2).put("enabled", true)
                .put("subscriptions", new JSONArray().put(new JSONObject().put("title", "Test list")
                        .put("url", "https://filters.example.test/list.txt").put("enabled", false)))
                .put("customRules", "! Custom rules\n||ads.example.test^\nexample.test##.ad")
                .put("disabledSites", new JSONArray().put("allowed.example.test")));
    }

    public void testInvalidCustomRulesRejectedBeforeEditOrRestore() throws Exception {
        store.saveAdBlockConfig(config());
        String before = store.backup();
        long version = store.adBlockRevision();
        for (String broken : new String[]{"!#if env_mobile\n||bad.test^", "!#include child", "!#else"}) {
            var invalid = config().toJson().put("customRules", broken);
            var section = new JSONObject().put("format", "chrome-enhancements-section").put("version", 1)
                    .put("section", ADBLOCK.key).put("data", invalid);
            byte[] zip = BackupArchive.write(Map.of(ADBLOCK, section.toString()));
            try { ScriptStore.inspectBackup(new ByteArrayInputStream(zip)); fail("Invalid ZIP accepted"); }
            catch (IllegalArgumentException expected) { }
            try { store.restore(new JSONObject(before).put("adblock", invalid).toString()); fail("Invalid JSON accepted"); }
            catch (IllegalArgumentException expected) { }
            try { store.updateAdBlockField("customRules", broken, null, () -> true); fail("Invalid edit accepted"); }
            catch (IllegalArgumentException expected) { }
            try { store.saveAdBlockConfig(AdBlockConfig.fromStorage(invalid)); fail("Invalid replacement accepted"); }
            catch (IllegalArgumentException expected) { }
            assertEquals(before, store.backup());
            assertEquals(version, store.adBlockRevision());
        }
        store.close();
        store = new ScriptStore(getContext());
        assertEquals(before, store.backup());
    }

    public void testMergeUsesCurrentDatabaseAndRejectsAllSectionsBeforeReplacement() throws Exception {
        String id = store.save(null, SOURCE, true);
        store.saveAdBlockConfig(config());
        store.setWebRtcBlocked(true);
        var parts = EnumSet.allOf(BackupArchive.Part.class);
        var plan = preview(store.backup(parts), USERSCRIPTS, ADBLOCK, CHROME);
        store.delete(id);
        store.setWebRtcBlocked(false);
        long revision = store.adBlockRevision();
        // Simulate a legacy writer changing the row after preview while this store has a warm cache.
        JSONObject old = config().toJson().put("customRules", "!#endif");
        store.getWritableDatabase().execSQL("UPDATE module_settings SET payload=? WHERE section='adblock'",
                new Object[]{old.toString()});
        try { store.restore(plan, parts, ScriptStore.RestoreMode.MERGE); fail("Invalid merge accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(revision, store.adBlockRevision());
        assertEquals("!#endif", store.adBlockConfig().toJson().getString("customRules"));
        store.close();
        store = new ScriptStore(getContext());
        assertNull(store.find(id));
        assertFalse(store.webRtcBlocked());
        assertEquals("!#endif", store.adBlockConfig().toJson().getString("customRules"));
        assertEquals(1, store.restore(plan, parts, ScriptStore.RestoreMode.REPLACE));
        assertEquals(SOURCE, store.find(id).script.source);
        assertTrue(store.webRtcBlocked());
        assertEquals(config().toJson().getString("customRules"), store.adBlockConfig().toJson().getString("customRules"));
    }

    public void testLegacyInvalidRulesCanBeRepaired() throws Exception {
        var old = config().toJson().put("customRules", "!#endif");
        store.getWritableDatabase().execSQL("INSERT OR REPLACE INTO module_settings(section,payload) VALUES('adblock',?)",
                new Object[]{old.toString()});
        assertEquals("!#endif", store.adBlockConfig().toJson().getString("customRules"));
        store.updateAdBlockField("enabled", false, null, () -> true);
        String corrected = "!#if env_mobile\n||good.test^\n!#endif";
        store.updateAdBlockField("customRules", corrected, null, () -> true);
        store.close();
        store = new ScriptStore(getContext());
        assertEquals(corrected, store.adBlockConfig().toJson().getString("customRules"));
        assertFalse(store.adBlockConfig().toJson().getBoolean("enabled"));
    }

    public void testWholeModuleRoundTripAndPersistence() throws Exception {
        String id = store.save(null, SOURCE, false);
        store.policy("script:" + id + ":example.test", false); store.saveAdBlockConfig(config());
        assertFalse(store.webRtcBlocked());
        store.setWebRtcBlocked(true);
        String backup = store.backup();
        JSONObject root = new JSONObject(backup);
        assertEquals("chrome-enhancements", root.getString("format")); assertEquals(2, root.getInt("version"));
        assertEquals(1, root.getJSONObject("userscripts").getJSONArray("scripts").length());
        assertEquals(config().toJson().toString(), root.getJSONObject("adblock").toString());
        ScriptStore.BackupPreview preview = ScriptStore.previewBackup(backup);
        assertTrue(preview.includesAdBlock); assertEquals(1, preview.subscriptionCount);
        store.delete(id); store.saveAdBlockConfig(AdBlockConfig.defaults());
        store.setWebRtcBlocked(false);
        assertEquals(1, store.restore(backup));
        store.close(); store = new ScriptStore(getContext());
        assertEquals(backup, store.backup()); assertFalse(store.find(id).enabled);
        assertFalse(store.allowed("script:" + id + ":example.test"));
        assertTrue(store.webRtcBlocked());
    }

    public void testLegacyRestorePreservesAdBlockConfiguration() throws Exception {
        String id = store.save(null, SOURCE, true); store.saveAdBlockConfig(config());
        JSONObject legacy = new JSONObject(store.backup()).getJSONObject("userscripts")
                .put("format", "chrome-userscripts").put("version", 1);
        assertFalse(ScriptStore.previewBackup(legacy.toString()).includesAdBlock);
        store.save(id, SOURCE.replace("original", "changed"), false);
        store.setWebRtcBlocked(true);
        store.restore(legacy.toString());
        assertTrue(store.webRtcBlocked());
        assertEquals("original", store.find(id).script.name);
        assertEquals(config().toJson().toString(), store.adBlockConfig().toJson().toString());
    }

    public void testMalformedOrMissingSectionNeverChangesEitherFeature() throws Exception {
        store.save(null, SOURCE, true); store.policy("global", false); store.saveAdBlockConfig(config());
        String before = store.backup();
        for (String fault : new String[]{"missing", "boolean", "duplicate", "version", "unknown-format"}) {
            JSONObject root = new JSONObject(before);
            root.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0)
                    .put("source", SOURCE.replace("original", "changed"));
            switch (fault) {
                case "missing": root.remove("adblock"); break;
                case "boolean": root.getJSONObject("adblock").put("enabled", "true"); break;
                case "duplicate":
                    JSONArray subscriptions = root.getJSONObject("adblock").getJSONArray("subscriptions");
                    subscriptions.put(subscriptions.getJSONObject(0)); break;
                case "version": root.put("version", 3); break;
                default: root.put("format", "other-app");
            }
            try { store.restore(root.toString()); fail("Accepted " + fault); }
            catch (org.json.JSONException | IllegalArgumentException expected) { }
            assertEquals(before, store.backup());
        }
    }

    public void testAdBlockWriteFailureRollsBackScriptsAndPolicies() throws Exception {
        String id = store.save(null, SOURCE, true); store.policy("global", false); store.saveAdBlockConfig(config());
        String before = store.backup();
        JSONObject replacement = new JSONObject(before);
        replacement.getJSONObject("userscripts").getJSONArray("scripts").getJSONObject(0)
                .put("source", SOURCE.replace("original", "changed"));
        replacement.getJSONObject("userscripts").getJSONObject("policies").put("global", true);
        replacement.put("adblock", AdBlockConfig.defaults().toJson());
        store.getWritableDatabase().execSQL("CREATE TRIGGER fail_adblock BEFORE INSERT ON module_settings "
                + "BEGIN SELECT RAISE(ABORT, 'test adblock failure'); END");
        try { store.restore(replacement.toString()); fail("Insert failure ignored"); }
        catch (android.database.sqlite.SQLiteException | IllegalStateException expected) { }
        finally { store.getWritableDatabase().execSQL("DROP TRIGGER fail_adblock"); }
        assertEquals(before, store.backup()); assertEquals("original", store.find(id).script.name);
    }

    public void testMigrationFromVersionOneKeepsScriptsAndPolicies() throws Exception {
        store.close();
        SQLiteDatabase db = getContext().openOrCreateDatabase("chrome_userscripts.db", 0, null);
        db.execSQL("CREATE TABLE scripts (id TEXT PRIMARY KEY, source TEXT NOT NULL, enabled INTEGER NOT NULL)");
        db.execSQL("CREATE TABLE policy (key TEXT PRIMARY KEY, enabled INTEGER NOT NULL)");
        String id = java.util.UUID.randomUUID().toString();
        db.execSQL("INSERT INTO scripts VALUES (?, ?, 0)", new Object[]{id, SOURCE});
        db.execSQL("INSERT INTO policy VALUES ('global', 0)"); db.setVersion(1); db.close();
        store = new ScriptStore(getContext());
        assertEquals(SOURCE, store.find(id).script.source); assertFalse(store.find(id).enabled);
        assertFalse(store.allowed("global")); assertEquals(10, store.getReadableDatabase().getVersion());
        JSONObject regional = AdBlockConfig.defaults().toJson();
        AdBlockPresets.addMissing(regional.getJSONArray("subscriptions"), AdBlockPresets.systemCountry());
        assertEquals(regional.toString(), store.adBlockConfig().toJson().toString());
        store.saveAdBlockConfig(config());
        assertEquals(config().toJson().toString(), new JSONObject(store.backup()).getJSONObject("adblock").toString());
    }

    public void testUpgradeFromEightDeletesOnlyRetiredServiceSettings() throws Exception {
        store.save(null, SOURCE, true);
        store.saveAdBlockConfig(config());
        String before = store.backup();
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("INSERT INTO module_settings VALUES ('mcp', '{}')");
        db.setVersion(8);
        store.close();
        store = new ScriptStore(getContext());
        assertEquals(0L, android.database.DatabaseUtils.longForQuery(store.getReadableDatabase(),
                "SELECT COUNT(*) FROM module_settings WHERE section='mcp'", null));
        assertEquals(before, store.backup());
    }

    public void testExplicitlyEmptySubscriptionsSurviveReopen() throws Exception {
        assertTrue(store.adBlockConfig().subscriptionCount > 0);
        store.saveAdBlockConfig(AdBlockConfig.defaults());
        store.getWritableDatabase().setVersion(7);
        store.close();
        store = new ScriptStore(getContext());
        assertEquals(0, store.adBlockConfig().subscriptionCount);
    }

    public void testBackupImportRejectsScriptAndConfigurationIsImmutable() throws Exception {
        store.save(null, SOURCE, true); String before = store.backup();
        try { ScriptStore.previewBackup(SOURCE); fail("Script accepted as backup"); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("导入脚本")); }
        assertEquals(before, store.backup());
        JSONObject mutable = config().toJson(); AdBlockConfig validated = AdBlockConfig.parse(mutable);
        mutable.put("enabled", "invalid"); validated.toJson().put("enabled", "invalid");
        store.saveAdBlockConfig(validated);
        assertTrue(store.adBlockConfig().toJson().getBoolean("enabled"));
    }

    public void testLegacyUboSubscriptionsResetToRegionalDefaultsOnlyOnce() throws Exception {
        String id = store.save(null, SOURCE, true);
        JSONObject legacy = config().toJson().put("version", 1);
        store.saveAdBlockConfig(config());
        store.getWritableDatabase().execSQL("UPDATE module_settings SET payload=? WHERE section='adblock'",
                new Object[]{legacy.toString()});
        store.getWritableDatabase().setVersion(6);
        store.close();
        store = new ScriptStore(getContext());
        JSONObject migrated = store.adBlockConfig().toJson();
        JSONArray defaults = new JSONArray();
        AdBlockPresets.addMissing(defaults, AdBlockPresets.systemCountry());
        assertEquals(defaults.toString(), migrated.getJSONArray("subscriptions").toString());
        assertEquals(2, migrated.getInt("version"));
        assertTrue(migrated.getBoolean("enabled"));
        assertEquals(legacy.getString("customRules"), migrated.getString("customRules"));
        assertEquals(legacy.getJSONArray("disabledSites").toString(), migrated.getJSONArray("disabledSites").toString());
        assertEquals(SOURCE, store.find(id).script.source);
        store.saveAdBlockConfig(config());
        store.close();
        store = new ScriptStore(getContext());
        assertEquals(config().toJson().toString(), store.adBlockConfig().toJson().toString());
    }
    private ScriptStore.BackupPreview preview(byte[] zip, BackupArchive.Part... parts) throws Exception {
        EnumSet<BackupArchive.Part> selected = EnumSet.noneOf(BackupArchive.Part.class);
        java.util.Collections.addAll(selected, parts);
        return ScriptStore.previewBackup(new ByteArrayInputStream(zip), selected);
    }

    public void testZipSelectionRestoresOnlyRequestedSections() throws Exception {
        String id = store.save(null, SOURCE, false);
        store.policy("global", false);
        store.addExclusion(id, "*://example.test/private/*");
        store.changeValues(id, new JSONObject().put("key", "{\"value\":42}"), new JSONArray());
        store.saveAdBlockConfig(config()); store.setWebRtcBlocked(true);
        byte[] zip = store.backup(EnumSet.allOf(BackupArchive.Part.class));
        store.save(id, SOURCE.replace("original", "changed"), true); store.policy("global", true);
        store.saveAdBlockConfig(AdBlockConfig.defaults()); store.setWebRtcBlocked(false);
        JSONObject scriptsBefore = new JSONObject(store.backup()).getJSONObject("userscripts");
        ScriptStore.BackupPreview adblock = preview(zip, ADBLOCK);
        assertFalse(adblock.includesScripts); assertTrue(adblock.includesAdBlock); assertFalse(adblock.includesChrome);
        store.restore(adblock);
        assertEquals(scriptsBefore.toString(), new JSONObject(store.backup()).getJSONObject("userscripts").toString());
        assertFalse(store.webRtcBlocked());
        assertEquals(AdBlockConfig.replaceUserData(AdBlockConfig.defaults(), config()).toJson().toString(),
                store.adBlockConfig().toJson().toString());
        store.restore(preview(zip, CHROME));
        assertTrue(store.webRtcBlocked());
        assertEquals(scriptsBefore.toString(), new JSONObject(store.backup()).getJSONObject("userscripts").toString());
        store.saveAdBlockConfig(AdBlockConfig.defaults()); store.setWebRtcBlocked(false);
        store.restore(preview(zip, USERSCRIPTS));
        assertEquals("original", store.find(id).script.name); assertFalse(store.find(id).enabled);
        assertFalse(store.allowed("global"));
        assertTrue(store.exclusions(id).rules.contains("*://example.test/private/*"));
        assertEquals("{\"value\":42}", store.values(id).getString("key"));
        assertFalse(store.webRtcBlocked()); assertFalse(store.adBlockConfig().toJson().getBoolean("enabled"));
    }

    public void testNtpGridSurvivesRestartAndRestore() throws Exception {
        assertFalse(store.chrome(ChromeFlag.NTP_GRID));
        byte[] off = store.backup(EnumSet.of(CHROME));
        store.setChrome(ChromeFlag.NTP_GRID, true);
        store.close();
        store = new ScriptStore(getContext());
        assertTrue(store.chrome(ChromeFlag.NTP_GRID));
        byte[] on = store.backup(EnumSet.of(CHROME));
        for (ScriptStore.RestoreMode mode : ScriptStore.RestoreMode.values()) {
            store.restore(preview(off, CHROME), EnumSet.of(CHROME), mode);
            assertFalse(store.chrome(ChromeFlag.NTP_GRID));
            store.restore(preview(on, CHROME), EnumSet.of(CHROME), mode);
            assertTrue(store.chrome(ChromeFlag.NTP_GRID));
        }
    }

    public void testManualNtpShortcutsPersistAndRestoreBothWays() throws Exception {
        String key = ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY.policyKey;
        assertFalse(store.optedIn(key));
        byte[] off = store.backup(EnumSet.of(CHROME));
        store.policy(key, true);
        store.close();
        store = new ScriptStore(getContext());
        assertTrue(store.optedIn(key));
        byte[] on = store.backup(EnumSet.of(CHROME));
        var sections = BackupArchive.read(new ByteArrayInputStream(on)).sections();
        JSONObject section = new JSONObject(sections.get(CHROME));
        JSONObject data = section.getJSONObject("data");
        assertTrue(data.getBoolean("manualNtpShortcutsOnly"));
        data.remove("manualNtpShortcutsOnly");
        sections.put(CHROME, section.toString());
        byte[] legacy = BackupArchive.write(sections);
        for (ScriptStore.RestoreMode mode : ScriptStore.RestoreMode.values()) {
            store.restore(preview(off, CHROME), EnumSet.of(CHROME), mode);
            assertFalse(store.optedIn(key));
            store.restore(preview(on, CHROME), EnumSet.of(CHROME), mode);
            store.restore(preview(legacy, CHROME), EnumSet.of(CHROME), mode);
            assertTrue(store.optedIn(key));
        }
    }

    public void testStartupNewTabBackupAndLegacyRestore() throws Exception {
        String key = ChromeFlag.STARTUP_NEW_TAB.policyKey;
        String keep = ChromeFlag.KEEP_STARTUP_TABS.policyKey;
        String plus = ChromeFlag.PLUS_HOMEPAGE.policyKey;
        assertFalse(store.optedIn(plus));
        store.policy(plus, true);
        assertFalse(store.optedIn(keep));
        assertFalse(store.optedIn(key));
        store.policy(key, true);
        store.policy(keep, true);
        byte[] zip = store.backup(EnumSet.of(CHROME));
        Map<BackupArchive.Part, String> sections = BackupArchive.read(new ByteArrayInputStream(zip)).sections();
        JSONObject section = new JSONObject(sections.get(CHROME));
        JSONObject data = section.getJSONObject("data");
        assertTrue(data.getBoolean("startupNewTab"));
        assertTrue(data.getBoolean("keepStartupTabs"));
        assertTrue(data.getBoolean("plusHomepage"));
        assertFalse(data.has("startupHomepage"));
        data.put("startupHomepage", "https://example.org/old");
        sections.put(CHROME, section.toString());
        byte[] previous = BackupArchive.write(sections);
        data.remove("startupHomepage");
        data.remove("keepStartupTabs");
        data.remove("plusHomepage");
        data.remove("startupNewTab");
        sections.put(CHROME, section.toString());
        byte[] legacy = BackupArchive.write(sections);
        for (ScriptStore.RestoreMode mode : ScriptStore.RestoreMode.values()) {
            store.policy(key, false);
            store.policy(keep, false);
            store.policy(plus, false);
            store.restore(preview(previous, CHROME), EnumSet.of(CHROME), mode);
            assertTrue(store.optedIn(plus));
            byte[] restored = store.backup(EnumSet.of(CHROME));
            assertFalse(new JSONObject(BackupArchive.read(new ByteArrayInputStream(restored)).sections().get(CHROME))
                    .getJSONObject("data").has("startupHomepage"));
            assertTrue(store.optedIn(key));
            assertTrue(store.optedIn(keep));
            store.restore(preview(legacy, CHROME), EnumSet.of(CHROME), mode);
            assertTrue(store.optedIn(plus));
            assertTrue(store.optedIn(key));
            assertTrue(store.optedIn(keep));
        }
        data.put("plusHomepage", "false");
        sections.put(CHROME, section.toString());
        try { preview(BackupArchive.write(sections), CHROME); fail("Invalid plus switch accepted"); }
        catch (IllegalArgumentException expected) { }
        data.remove("plusHomepage");
        data.put("keepStartupTabs", "false");
        sections.put(CHROME, section.toString());
        try { preview(BackupArchive.write(sections), CHROME); fail("Invalid retention switch accepted"); }
        catch (IllegalArgumentException expected) { }
        data.remove("keepStartupTabs");
        data.put("startupNewTab", "false");
        sections.put(CHROME, section.toString());
        try { preview(BackupArchive.write(sections), CHROME); fail("Invalid switch accepted"); }
        catch (IllegalArgumentException expected) { }
        assertTrue(store.optedIn(key));
    }

    public void testDownloaderSelectionPersistsAndOnlyChromeBackupSelectionRestoresIt() throws Exception {
        assertFalse(store.optedIn(ChromeFlag.CONFIRM_DOWNLOAD.policyKey));
        store.policy(ChromeFlag.CONFIRM_DOWNLOAD.policyKey, true);
        assertEquals("", store.externalDownloader());
        assertFalse(store.externalDownloaderEnabled());
        store.setExternalDownloaderEnabled(true);
        store.setExternalDownloader("com.example.downloader");
        store.setExternalDownloaderEnabled(false);
        store.close(); store = new ScriptStore(getContext());
        assertEquals("com.example.downloader", store.externalDownloader());
        assertFalse(store.externalDownloaderEnabled());
        byte[] zip = store.backup(EnumSet.allOf(BackupArchive.Part.class));
        store.setExternalDownloader("com.example.other");
        store.policy(ChromeFlag.CONFIRM_DOWNLOAD.policyKey, false);
        store.setExternalDownloaderEnabled(true);
        store.restore(preview(zip, ADBLOCK, USERSCRIPTS));
        assertEquals("com.example.other", store.externalDownloader());
        assertFalse(store.optedIn(ChromeFlag.CONFIRM_DOWNLOAD.policyKey));
        assertTrue(store.externalDownloaderEnabled());
        store.restore(preview(zip, CHROME));
        assertEquals("com.example.downloader", store.externalDownloader());
        assertTrue(store.optedIn(ChromeFlag.CONFIRM_DOWNLOAD.policyKey));
        assertFalse(store.externalDownloaderEnabled());
        store.setExternalDownloaderEnabled(true);
        assertEquals("com.example.downloader", store.externalDownloader());
        store.setExternalDownloaderEnabled(false);
        JSONObject legacy = new JSONObject(store.backup());
        legacy.getJSONObject("chrome").remove("externalDownloader");
        legacy.getJSONObject("chrome").remove("externalDownloaderEnabled");
        store.setExternalDownloader("com.example.other");
        store.setExternalDownloaderEnabled(true);
        store.restore(legacy.toString());
        assertEquals("com.example.other", store.externalDownloader());
        assertTrue(store.externalDownloaderEnabled());
        store.setExternalDownloader(""); store.setExternalDownloaderEnabled(false);
        String defaultBackup = store.backup();
        store.setExternalDownloader("com.example.other"); store.setExternalDownloaderEnabled(true);
        store.restore(defaultBackup);
        assertEquals("", store.externalDownloader());
        assertFalse(store.externalDownloaderEnabled());
    }

    public void testLegacyDownloaderSelectionKeepsWorkingAfterUpgradeAndRestore() throws Exception {
        // Simulate the old database, which had only the selected package and no switch.
        store.setExternalDownloader("com.example.downloader");
        store.close(); store = new ScriptStore(getContext());
        assertTrue(store.externalDownloaderEnabled());
        JSONObject legacy = new JSONObject(store.backup());
        legacy.getJSONObject("chrome").remove("externalDownloaderEnabled");
        store.setExternalDownloaderEnabled(false);
        store.setExternalDownloader("com.example.other");
        store.restore(legacy.toString());
        assertTrue(store.externalDownloaderEnabled());
        assertEquals("com.example.downloader", store.externalDownloader());
        legacy.getJSONObject("chrome").put("externalDownloader", "");
        store.restore(legacy.toString());
        assertFalse(store.externalDownloaderEnabled());
        assertEquals("", store.externalDownloader());
    }

    public void testSystemDownloaderChoiceRemainsDistinctFromChromeInBackup() throws Exception {
        store.setExternalDownloaderEnabled(true);
        String backup = store.backup();
        store.setExternalDownloaderEnabled(false);
        store.restore(backup);
        store.close(); store = new ScriptStore(getContext());
        assertTrue(store.externalDownloaderEnabled());
        assertEquals("", store.externalDownloader());
    }

    public void testDropdownSelectionAndLegacyDisabledChoice() throws Exception {
        store.setExternalDownloader("com.example.old");
        store.setExternalDownloaderEnabled(false);
        store.selectDownloader("com.example.new", true);
        store.close(); store = new ScriptStore(getContext());
        assertTrue(store.externalDownloaderEnabled());
        assertEquals("com.example.new", store.externalDownloader());
        String external = store.backup();
        store.selectDownloader("", false);
        assertFalse(store.externalDownloaderEnabled());
        assertEquals("", store.externalDownloader());
        store.restore(external);
        assertTrue(store.externalDownloaderEnabled());
        assertEquals("com.example.new", store.externalDownloader());
        store.selectDownloader("", true);
        assertTrue(store.externalDownloaderEnabled());
        assertEquals("", store.externalDownloader());
        try { store.selectDownloader("bad/.Component", false); fail("Invalid selection accepted"); }
        catch (IllegalArgumentException expected) { }
        assertTrue(store.externalDownloaderEnabled());
        assertEquals("", store.externalDownloader());
    }

    public void testInvalidDownloaderBackupDoesNotChangeSettings() throws Exception {
        store.setExternalDownloader("com.example.downloader"); String before = store.backup();
        for (Object invalid : new Object[]{true, 7, "com.example/.Activity", "intent:#Intent;end"}) {
            JSONObject broken = new JSONObject(before); broken.getJSONObject("chrome").put("externalDownloader", invalid);
            try { store.restore(broken.toString()); fail("Invalid downloader accepted"); }
            catch (IllegalArgumentException expected) { }
            assertEquals(before, store.backup());
        }
        for (Object invalid : new Object[]{"true", 1, JSONObject.NULL}) {
            JSONObject broken = new JSONObject(before);
            broken.getJSONObject("chrome").put("externalDownloader", "com.example.other")
                    .put("externalDownloaderEnabled", invalid);
            try { store.restore(broken.toString()); fail("Invalid downloader switch accepted"); }
            catch (IllegalArgumentException expected) { }
            assertEquals(before, store.backup());
        }
    }

    public void testPartialZipSkipsMissingSectionsAndEmptyScriptSectionClearsScripts() throws Exception {
        byte[] scriptsOnly = store.backup(EnumSet.of(USERSCRIPTS));
        assertEquals(java.util.Set.of(USERSCRIPTS), BackupArchive.read(new ByteArrayInputStream(scriptsOnly)).sections().keySet());
        store.save(null, SOURCE, true); store.saveAdBlockConfig(config()); store.setWebRtcBlocked(true);
        ScriptStore.BackupPreview partial = preview(scriptsOnly, USERSCRIPTS, ADBLOCK, CHROME);
        assertTrue(partial.includesScripts); assertEquals(0, partial.scriptCount);
        assertEquals("广告拦截配置、Chrome 设置", partial.missingContents());
        store.restore(partial);
        assertTrue(store.all().isEmpty()); assertTrue(store.webRtcBlocked());
        assertTrue(store.adBlockConfig().toJson().getBoolean("enabled"));
        String before = store.backup();
        try { preview(scriptsOnly, ADBLOCK); fail("Missing selection accepted"); }
        catch (IllegalArgumentException expected) { }
        try { preview(scriptsOnly); fail("Empty selection accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(before, store.backup());
    }

    public void testLegacyJsonAlsoUsesSelection() throws Exception {
        String id = store.save(null, SOURCE, true); store.setWebRtcBlocked(true);
        String json = store.backup();
        store.save(id, SOURCE.replace("original", "changed"), true); store.setWebRtcBlocked(false);
        store.restore(preview(json.getBytes(StandardCharsets.UTF_8), CHROME));
        assertEquals("changed", store.find(id).script.name); assertTrue(store.webRtcBlocked());
        String v1 = new JSONObject(json).getJSONObject("userscripts")
                .put("format", "chrome-userscripts").put("version", 1).toString();
        ScriptStore.BackupPreview old = preview(v1.getBytes(StandardCharsets.UTF_8), USERSCRIPTS, ADBLOCK, CHROME);
        assertFalse(old.includesAdBlock); assertFalse(old.includesChrome);
        store.restore(old);
        assertEquals("original", store.find(id).script.name); assertTrue(store.webRtcBlocked());
    }

    public void testZipValidationAndWriteFailureAreAtomic() throws Exception {
        String id = store.save(null, SOURCE, true); store.saveAdBlockConfig(config()); store.setWebRtcBlocked(true);
        byte[] replacement = store.backup(EnumSet.allOf(BackupArchive.Part.class));
        store.save(id, SOURCE.replace("original", "changed"), false);
        store.saveAdBlockConfig(AdBlockConfig.defaults()); store.setWebRtcBlocked(false);
        String before = store.backup();
        Map<BackupArchive.Part, String> sections = BackupArchive.read(new ByteArrayInputStream(replacement)).sections();
        JSONObject invalid = new JSONObject(sections.get(CHROME));
        invalid.getJSONObject("data").put("disableWebRtc", "true");
        sections.put(CHROME, invalid.toString());
        try { preview(BackupArchive.write(sections), USERSCRIPTS, CHROME); fail("Invalid setting accepted"); }
        catch (IllegalArgumentException expected) { }
        assertEquals(before, store.backup());
        // An unselected JSON section cannot prevent restoring another valid section.
        assertTrue(preview(BackupArchive.write(sections), ADBLOCK).includesAdBlock);
        ScriptStore.BackupPreview plan = preview(replacement, USERSCRIPTS, ADBLOCK, CHROME);
        store.getWritableDatabase().execSQL("CREATE TRIGGER fail_selected BEFORE INSERT ON module_settings "
                + "BEGIN SELECT RAISE(ABORT, 'test backup failure'); END");
        try { store.restore(plan); fail("Insert failure ignored"); }
        catch (android.database.sqlite.SQLiteException | IllegalStateException expected) { }
        finally { store.getWritableDatabase().execSQL("DROP TRIGGER fail_selected"); }
        assertEquals(before, store.backup());
    }

    public void testAdBlockBackupExcludesPresetsAndReplacePreservesLocalPresetState() throws Exception {
        JSONObject localJson = AdBlockConfig.defaults().toJson();
        localJson.getJSONArray("subscriptions").put(new JSONObject()
                .put("url", "https://filters.example.test/local-a.txt").put("title", "Local A").put("enabled", true));
        store.saveAdBlockConfig(AdBlockConfig.parse(localJson));
        assertEquals(1, store.dataOverview().subscriptionCount());

        String exportedJson = store.backup();
        JSONArray exportedSubs = new JSONObject(exportedJson).getJSONObject("adblock").getJSONArray("subscriptions");
        assertEquals(1, exportedSubs.length());
        assertEquals("https://filters.example.test/local-a.txt", exportedSubs.getJSONObject(0).getString("url"));

        byte[] incomingZip = BackupArchive.write(java.util.Map.of(ADBLOCK, new JSONObject()
                .put("format", "chrome-enhancements-section")
                .put("version", 1)
                .put("section", ADBLOCK.key)
                .put("data", new JSONObject()
                        .put("version", 2)
                        .put("enabled", true)
                        .put("subscriptions", new JSONArray().put(new JSONObject()
                                .put("url", "https://filters.example.test/backup-b.txt")
                                .put("title", "Backup B")
                                .put("enabled", false)))
                        .put("customRules", "||ads.backup^")
                        .put("disabledSites", new JSONArray().put("restored.example.test")))
                .toString()));
        ScriptStore.BackupPreview preview = preview(incomingZip, ADBLOCK);
        assertEquals(1, preview.subscriptionCount);
        assertTrue(preview.partDetail(ADBLOCK).contains("1 个自定义订阅"));
        store.restore(preview, EnumSet.of(ADBLOCK), ScriptStore.RestoreMode.REPLACE);

        AdBlockConfig after = store.adBlockConfig();
        assertEquals(1, after.subscriptionCount);
        assertEquals(1, after.customSubscriptionCount);
        JSONObject out = after.toJson();
        assertTrue(out.getBoolean("enabled"));
        assertEquals("||ads.backup^", out.getString("customRules"));
        assertEquals("restored.example.test", out.getJSONArray("disabledSites").getString(0));
        JSONArray outSubs = out.getJSONArray("subscriptions");
        assertEquals(1, outSubs.length());
        assertEquals("https://filters.example.test/backup-b.txt",
                outSubs.getJSONObject(0).getString("url"));
    }


    public void testAllChromeSwitchesRoundTripAcrossRestart() throws Exception {
        for (ChromeFlag flag : ChromeFlag.values()) {
            boolean expected = flag == ChromeFlag.PAGE_INFO_ENTRY || flag == ChromeFlag.APP_MENU_ENTRY;
            assertEquals(expected, store.chrome(flag));
            store.setChrome(flag, !expected);
        }
        String json = store.backup();
        for (ChromeFlag flag : ChromeFlag.values()) store.setChrome(flag, flag.defaultValue);
        store.restore(json);
        store.close();
        store = new ScriptStore(getContext());
        for (ChromeFlag flag : ChromeFlag.values()) assertEquals(!flag.defaultValue, store.chrome(flag));
    }

    public void testLargeArchiveReadsAllSections() throws Exception {
        var part = io.github.chromix.core.BackupArchive.Part.values()[0];
        int length = 8 * 1024 * 1024;
        byte[] archive = io.github.chromix.core.BackupArchive.write(java.util.Map.of(part, "a".repeat(length)));
        var contents = io.github.chromix.core.BackupArchive.read(new java.io.ByteArrayInputStream(archive));
        assertEquals(length, contents.sections().get(part).length());
    }
}
