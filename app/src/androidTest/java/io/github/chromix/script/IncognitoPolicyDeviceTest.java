package io.github.chromix.script;

import android.os.Handler;
import android.os.Looper;
import android.test.AndroidTestCase;
import io.github.chromix.core.BackupArchive;
import java.io.ByteArrayInputStream;
import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Real Android SQLite and policy checks for incognito mode. */
public final class IncognitoPolicyDeviceTest extends AndroidTestCase {
    private String database;
    private ScriptStore store;

    private static final String SOURCE = "// ==UserScript==\n// @name Incognito fixture\n"
            + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";

    @Override public void setUp() throws Exception {
        super.setUp();
        database = "incognito-" + UUID.randomUUID() + ".db";
        store = new ScriptStore(getContext(), database);
    }

    @Override public void tearDown() throws Exception {
        if (store != null) store.close();
        getContext().deleteDatabase(database);
        super.tearDown();
    }

    public void testDefaultsAndMasterSwitchPreserveSubTogglesAndBumpRevision() throws Exception {
        assertFalse(store.incognitoEnabled());
        assertTrue(store.incognitoAdBlockSelected());
        assertFalse(store.incognitoScriptsSelected());
        assertFalse(store.incognitoDownloaderSelected());
        assertFalse(store.incognitoAdBlock());
        assertFalse(store.incognitoScripts());
        assertFalse(store.incognitoDownloader());

        long rev0 = store.scriptConfigurationRevision();
        store.policy(ScriptStore.INCOGNITO_ENABLED, true);
        long rev1 = store.scriptConfigurationRevision();
        assertTrue(rev1 > rev0);
        assertTrue(store.incognitoEnabled());
        assertTrue(store.incognitoAdBlock());
        assertFalse(store.incognitoScripts());
        assertFalse(store.incognitoDownloader());

        store.policy(ScriptStore.INCOGNITO_SCRIPTS, true);
        long rev2 = store.scriptConfigurationRevision();
        assertTrue(rev2 > rev1);
        store.policy(ScriptStore.INCOGNITO_DOWNLOADER, true);
        long rev3 = store.scriptConfigurationRevision();
        assertTrue(rev3 > rev2);
        store.policy(ScriptStore.INCOGNITO_ADBLOCK, false);
        long rev4 = store.scriptConfigurationRevision();
        assertTrue(rev4 > rev3);

        assertFalse(store.incognitoAdBlock());
        assertTrue(store.incognitoScripts());
        assertTrue(store.incognitoDownloader());

        // Turn master OFF: selections stay intact, effective getters all become false.
        store.policy(ScriptStore.INCOGNITO_ENABLED, false);
        long rev5 = store.scriptConfigurationRevision();
        assertTrue(rev5 > rev4);
        assertFalse(store.incognitoEnabled());
        assertFalse(store.incognitoAdBlockSelected());
        assertTrue(store.incognitoScriptsSelected());
        assertTrue(store.incognitoDownloaderSelected());
        assertFalse(store.incognitoAdBlock());
        assertFalse(store.incognitoScripts());
        assertFalse(store.incognitoDownloader());

        // Reopen database and confirm persistence.
        store.close();
        store = new ScriptStore(getContext(), database);
        assertFalse(store.incognitoEnabled());
        assertFalse(store.incognitoAdBlockSelected());
        assertTrue(store.incognitoScriptsSelected());
        assertTrue(store.incognitoDownloaderSelected());
        assertFalse(store.incognitoAdBlock());
        assertFalse(store.incognitoScripts());
        assertFalse(store.incognitoDownloader());

        // Turn master back ON: saved selections take effect again.
        store.policy(ScriptStore.INCOGNITO_ENABLED, true);
        assertFalse(store.incognitoAdBlock());
        assertTrue(store.incognitoScripts());
        assertTrue(store.incognitoDownloader());
    }

    public void testBackupExportAndMergeReplaceStripIncognitoKeys() throws Exception {
        store.save(null, SOURCE, true);
        store.policy(ScriptStore.INCOGNITO_ENABLED, true);
        store.policy(ScriptStore.INCOGNITO_ADBLOCK, false);
        store.policy(ScriptStore.INCOGNITO_SCRIPTS, true);
        store.policy(ScriptStore.INCOGNITO_DOWNLOADER, true);

        String backupJson = store.backup();
        ScriptStore.BackupPreview jsonPreview = ScriptStore.previewBackup(backupJson);
        assertEquals(4, jsonPreview.strippedIncognitoPermissions);
        assertTrue(jsonPreview.strippedSecurityNote().contains("4 项无痕模式授权"));

        byte[] zip = store.backup(EnumSet.of(BackupArchive.Part.USERSCRIPTS));
        ScriptStore.BackupPreview zipPreview = ScriptStore.previewBackup(
                new ByteArrayInputStream(zip), EnumSet.of(BackupArchive.Part.USERSCRIPTS));
        assertEquals(4, zipPreview.strippedIncognitoPermissions);

        // Local state differs from backup: master ON, adblock ON (default), scripts ON, downloader OFF.
        store.policy(ScriptStore.INCOGNITO_ENABLED, true);
        store.policy(ScriptStore.INCOGNITO_ADBLOCK, true);
        store.policy(ScriptStore.INCOGNITO_SCRIPTS, true);
        store.policy(ScriptStore.INCOGNITO_DOWNLOADER, false);

        // MERGE preserves local incognito policy rows.
        store.restore(zipPreview, EnumSet.of(BackupArchive.Part.USERSCRIPTS), ScriptStore.RestoreMode.MERGE);
        assertTrue(store.incognitoEnabled());
        assertTrue(store.incognitoAdBlockSelected());
        assertTrue(store.incognitoScriptsSelected());
        assertFalse(store.incognitoDownloaderSelected());
        assertTrue(store.incognitoAdBlock());
        assertTrue(store.incognitoScripts());
        assertFalse(store.incognitoDownloader());

        // REPLACE strips incoming incognito keys and resets local state to defaults (all effective false).
        store.restore(zipPreview, EnumSet.of(BackupArchive.Part.USERSCRIPTS), ScriptStore.RestoreMode.REPLACE);
        assertFalse(store.incognitoEnabled());
        assertTrue(store.incognitoAdBlockSelected());
        assertFalse(store.incognitoScriptsSelected());
        assertFalse(store.incognitoDownloaderSelected());
        assertFalse(store.incognitoAdBlock());
        assertFalse(store.incognitoScripts());
        assertFalse(store.incognitoDownloader());

        // Verify persisted defaults after reopen.
        store.close();
        store = new ScriptStore(getContext(), database);
        assertFalse(store.incognitoEnabled());
        assertTrue(store.incognitoAdBlockSelected());
        assertFalse(store.incognitoScriptsSelected());
        assertFalse(store.incognitoDownloaderSelected());

        // Also confirm backup containing non-default incognito keys still strips on JSON restore.
        JSONObject raw = new JSONObject(backupJson);
        JSONObject policies = raw.getJSONObject("userscripts").getJSONObject("policies");
        assertTrue(policies.getBoolean(ScriptStore.INCOGNITO_ENABLED));
        store.restore(raw.toString());
        assertFalse(store.incognitoEnabled());
        assertTrue(store.incognitoAdBlockSelected());
        assertFalse(store.incognitoScriptsSelected());
        assertFalse(store.incognitoDownloaderSelected());
    }

    public void testScriptCookiesRespectsAllowIncognitoSupplier() throws Exception {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Cookie Incognito\n"
                + "// @match https://www.example.test/*\n// @grant GM.cookie\n// ==/UserScript==");
        String url = "https://www.example.test/";
        var query = new ScriptCookieQuery(script, url, Map.of());
        var task = new FutureTask<Void>(() -> {
            Object incognitoContents = new Object() {
                public boolean isIncognito() { return true; }
            };
            ScriptCookies.Callback unexpected = (rows, error, timedOut) -> fail("unexpected callback");

            // Default constructor denies incognito.
            ScriptCookies denied = new ScriptCookies();
            try {
                denied.list(incognitoContents, query, unexpected);
                fail("incognito should be rejected when allowIncognito is false");
            } catch (IllegalStateException expected) {
                assertTrue(expected.getMessage().contains("无痕"));
            } finally {
                denied.close();
            }

            // Explicit allowIncognito=true passes the incognito guard (fails later resolving a real tab).
            ScriptCookies allowed = new ScriptCookies(() -> true);
            try {
                allowed.list(incognitoContents, query, unexpected);
                fail("synthetic WebContents should fail tab resolution, not succeed");
            } catch (Exception expected) {
                String msg = expected.getMessage() == null ? "" : expected.getMessage();
                assertFalse("Should pass incognito guard when allowIncognito=true: " + msg,
                        msg.contains("无痕"));
            } finally {
                allowed.close();
            }
            return null;
        });
        new Handler(Looper.getMainLooper()).post(task);
        task.get(5, TimeUnit.SECONDS);
    }
}
