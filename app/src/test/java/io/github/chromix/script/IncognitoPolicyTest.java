// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockConfigStore;
import io.github.chromix.core.BackupArchive.Part;
import java.util.EnumSet;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class IncognitoPolicyTest {
    private static final String SCRIPT_ID = "11111111-1111-4111-8111-111111111111";

    private static JSONObject sampleScript(String id) throws Exception {
        String source = "// ==UserScript==\n// @name sample\n// @namespace test\n"
                + "// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
        return new JSONObject().put("id", id).put("source", source).put("enabled", true);
    }

    private static JSONObject userscriptsSection(JSONObject policies) throws Exception {
        return new JSONObject()
                .put("format", "chrome-userscripts")
                .put("version", 1)
                .put("scripts", new JSONArray().put(sampleScript(SCRIPT_ID)))
                .put("policies", policies);
    }

    @Test public void policyKeysMatchExpectedValuesAndPredicates() {
        assertEquals("permission:incognito", ScriptStore.INCOGNITO_ENABLED);
        assertEquals("permission:incognito:adblock", ScriptStore.INCOGNITO_ADBLOCK);
        assertEquals("permission:incognito:scripts", ScriptStore.INCOGNITO_SCRIPTS);
        assertEquals("permission:incognito:downloader", ScriptStore.INCOGNITO_DOWNLOADER);

        assertTrue(ScriptStore.isIncognitoPolicyKey(ScriptStore.INCOGNITO_ENABLED));
        assertTrue(ScriptStore.isIncognitoPolicyKey(ScriptStore.INCOGNITO_ADBLOCK));
        assertTrue(ScriptStore.isIncognitoPolicyKey(ScriptStore.INCOGNITO_SCRIPTS));
        assertTrue(ScriptStore.isIncognitoPolicyKey(ScriptStore.INCOGNITO_DOWNLOADER));

        assertFalse(ScriptStore.isIncognitoPolicyKey(null));
        assertFalse(ScriptStore.isIncognitoPolicyKey(""));
        assertFalse(ScriptStore.isIncognitoPolicyKey(ScriptStore.COOKIE_HTTP_ONLY));
        assertFalse(ScriptStore.isIncognitoPolicyKey("permission:incognito:unknown"));
        assertFalse(ScriptStore.isIncognitoPolicyKey("script:" + SCRIPT_ID + ":permission:incognito"));

        assertTrue(ScriptPolicies.isScriptPolicyKey(ScriptStore.INCOGNITO_ENABLED));
        assertTrue(ScriptPolicies.isScriptPolicyKey(ScriptStore.INCOGNITO_ADBLOCK));
        assertTrue(ScriptPolicies.isScriptPolicyKey(ScriptStore.INCOGNITO_SCRIPTS));
        assertTrue(ScriptPolicies.isScriptPolicyKey(ScriptStore.INCOGNITO_DOWNLOADER));
        assertFalse(ScriptPolicies.isScriptPolicyKey("permission:incognito:unknown"));
        assertFalse(ScriptPolicies.isScriptPolicyKey("ui:something"));
    }

    @Test public void adBlockConfigStoreDefaultIncognitoIsFalse() {
        AdBlockConfigStore stub = new AdBlockConfigStore() {
            @Override public AdBlockConfig adBlockConfig() throws org.json.JSONException { return AdBlockConfig.defaults(); }
            @Override public long adBlockRevision() { return 0; }
            @Override public void setAdBlockSiteEnabled(String site, boolean enabled) {}
            @Override public void updateAdBlockField(String field, Object value, String expected, BooleanSupplier active) {}
        };
        assertFalse(stub.incognitoAdBlock());
    }

    @Test public void backupParseStripsCraftedIncognitoPoliciesAndPreservesValidPolicies() throws Exception {
        JSONObject policies = new JSONObject()
                .put("global", true)
                .put("site:example.test", false)
                .put("script:" + SCRIPT_ID + ":example.test", false)
                .put(ScriptStore.INCOGNITO_ENABLED, true)
                .put(ScriptStore.INCOGNITO_SCRIPTS, true)
                .put(ScriptStore.INCOGNITO_DOWNLOADER, true)
                .put(ScriptStore.INCOGNITO_ADBLOCK, false);

        ScriptBackup parsed = ScriptBackup.parse(userscriptsSection(policies));

        assertEquals(1, parsed.size());
        assertEquals(4, parsed.strippedIncognitoPermissions);
        assertFalse(parsed.policies.containsKey(ScriptStore.INCOGNITO_ENABLED));
        assertFalse(parsed.policies.containsKey(ScriptStore.INCOGNITO_ADBLOCK));
        assertFalse(parsed.policies.containsKey(ScriptStore.INCOGNITO_SCRIPTS));
        assertFalse(parsed.policies.containsKey(ScriptStore.INCOGNITO_DOWNLOADER));

        assertEquals(Boolean.TRUE, parsed.policies.get("global"));
        assertEquals(Boolean.FALSE, parsed.policies.get("site:example.test"));
        assertEquals(Boolean.FALSE, parsed.policies.get("script:" + SCRIPT_ID + ":example.test"));
    }

    @Test public void backupParseStripsDefaultIncognitoValuesWithoutFalsePositiveCount() throws Exception {
        JSONObject policies = new JSONObject()
                .put(ScriptStore.INCOGNITO_ENABLED, false)
                .put(ScriptStore.INCOGNITO_ADBLOCK, true)
                .put(ScriptStore.INCOGNITO_SCRIPTS, false)
                .put(ScriptStore.INCOGNITO_DOWNLOADER, false);

        ScriptBackup parsed = ScriptBackup.parse(userscriptsSection(policies));

        assertEquals(0, parsed.strippedIncognitoPermissions);
        assertTrue(parsed.policies.isEmpty());
    }

    @Test public void backupParseRejectsNonBooleanIncognitoPolicyValues() throws Exception {
        String[] keys = {
                ScriptStore.INCOGNITO_ENABLED,
                ScriptStore.INCOGNITO_ADBLOCK,
                ScriptStore.INCOGNITO_SCRIPTS,
                ScriptStore.INCOGNITO_DOWNLOADER
        };
        for (String key : keys) {
            JSONObject badString = new JSONObject().put(key, "true");
            assertThrows(IllegalArgumentException.class,
                    () -> ScriptBackup.parse(userscriptsSection(badString)));
            JSONObject badInt = new JSONObject().put(key, 1);
            assertThrows(IllegalArgumentException.class,
                    () -> ScriptBackup.parse(userscriptsSection(badInt)));
            JSONObject badNull = new JSONObject().put(key, JSONObject.NULL);
            assertThrows(IllegalArgumentException.class,
                    () -> ScriptBackup.parse(userscriptsSection(badNull)));
        }
    }

    @Test public void legacyBackupWithoutIncognitoKeysImportsCleanly() throws Exception {
        JSONObject legacy = userscriptsSection(new JSONObject().put("global", true));
        ScriptStore.BackupPreview preview = ScriptStore.previewBackup(legacy.toString());
        assertEquals(1, preview.scriptCount);
        assertEquals(0, preview.strippedIncognitoPermissions);
        assertEquals(0, preview.strippedHttpOnlyPermissions);
        assertEquals("", preview.strippedSecurityNote());
    }

    @Test public void previewBackupReportsStrippedIncognitoAndRespectsSelectedParts() throws Exception {
        JSONObject userscripts = userscriptsSection(new JSONObject()
                .put(ScriptStore.COOKIE_HTTP_ONLY, true)
                .put(ScriptStore.INCOGNITO_ENABLED, true)
                .put(ScriptStore.INCOGNITO_SCRIPTS, true)
                .put(ScriptStore.INCOGNITO_DOWNLOADER, true)
                .put(ScriptStore.INCOGNITO_ADBLOCK, false));
        JSONObject adblock = AdBlockConfig.defaults().toJson()
                .put("subscriptions", new JSONArray().put(new JSONObject()
                        .put("url", "https://filters.example/list.txt")
                        .put("title", "Trusted")
                        .put("enabled", true)
                        .put("trusted", true)));
        String fullBackup = new JSONObject()
                .put("format", "chrome-enhancements")
                .put("version", 2)
                .put("userscripts", userscripts)
                .put("adblock", adblock)
                .toString();

        ScriptStore.BackupPreview preview = ScriptStore.previewBackup(fullBackup);
        assertEquals(1, preview.strippedHttpOnlyPermissions);
        assertEquals(4, preview.strippedIncognitoPermissions);
        assertEquals(1, preview.strippedTrustedSubscriptions);

        String fullNote = preview.strippedSecurityNote();
        assertTrue(fullNote.contains("HttpOnly"));
        assertTrue(fullNote.contains("无痕模式"));
        assertTrue(fullNote.contains("受信任"));
        assertTrue(fullNote.contains("4 项无痕模式授权"));
        assertTrue(fullNote.contains("、"));

        String adblockOnlyNote = preview.strippedSecurityNote(EnumSet.of(Part.ADBLOCK));
        assertFalse(adblockOnlyNote.contains("无痕模式"));
        assertFalse(adblockOnlyNote.contains("HttpOnly"));
        assertTrue(adblockOnlyNote.contains("受信任"));
    }

    @Test public void incognitoNotificationsNeverPersistAsZombieNotifications() {
        assertFalse(ScriptNotifications.allowsZombie(true, 60_000L, true));
        assertFalse(ScriptNotifications.allowsZombie(false, 0L, true));
        assertFalse(ScriptNotifications.allowsZombie(false, 60_000L, false));
        assertTrue(ScriptNotifications.allowsZombie(false, 60_000L, true));
    }
}
