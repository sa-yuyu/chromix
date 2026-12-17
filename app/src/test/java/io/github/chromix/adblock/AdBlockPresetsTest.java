package io.github.chromix.adblock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockPresetsTest {
    @Test public void sizeLimitAppliesAfterFillingSubscriptionDefaults() throws Exception {
        JSONObject config = AdBlockConfig.defaults().toJson();
        config.getJSONArray("subscriptions").put(new JSONObject().put("url", "https://example.test/list.txt")
                .put("title", "").put("enabled", true));
        int remaining = AdBlockConfig.MAX_BYTES - config.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        config.put("customRules", "\\".repeat(remaining / 2));
        assertThrows(IllegalArgumentException.class, () -> AdBlockConfig.parse(config));
        assertThrows(IllegalArgumentException.class, () -> AdBlockConfig.parseForBackup(config));

        int overhead = AdBlockConfig.parse(config.put("customRules", "")).toJson().toString()
                .getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
        int available = AdBlockConfig.MAX_BYTES - overhead;
        config.put("customRules", "\\".repeat(available / 2) + "x".repeat(available % 2));
        JSONObject saved = AdBlockConfig.parse(config).toJson();
        assertEquals(AdBlockConfig.MAX_BYTES, saved.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        assertEquals(saved.toString(), AdBlockConfig.parse(saved).toJson().toString());
    }

    @Test public void emptySubscriptionTitlesUseTheDecodedFilenameOrHost() throws Exception {
        JSONObject config = AdBlockConfig.defaults().toJson();
        JSONArray rows = config.getJSONArray("subscriptions");
        rows.put(new JSONObject().put("url", "https://example.org/lists/%E4%B8%AD+ads.txt?v=2#latest")
                .put("title", " ").put("enabled", true));
        rows.put(new JSONObject().put("url", "https://example.org/lists/?v=2")
                .put("title", "").put("enabled", true));
        rows.put(new JSONObject().put("url", "https://example.org/list.txt")
                .put("title", "我的规则").put("enabled", true));

        JSONArray saved = AdBlockConfig.parse(config).toJson().getJSONArray("subscriptions");
        assertEquals("中+ads", saved.getJSONObject(0).getString("title"));
        assertEquals("example.org", saved.getJSONObject(1).getString("title"));
        assertEquals("我的规则", saved.getJSONObject(2).getString("title"));
    }

    @Test public void chinaAndGlobalDefaults() throws Exception {
        for (String country : new String[]{"CN", "US", ""}) {
            boolean china = country.equals("CN");
            JSONArray rows = new JSONArray();
            assertEquals(china ? 6 : 5, AdBlockPresets.addMissing(rows, country));
            int enabled = 0;
            boolean hasChinese = false;
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                String title = row.getString("title");
                hasChinese |= title.equals("AdGuard Chinese");
                assertEquals(title.equals("uBlock filters"), row.optBoolean("trusted"));
                assertEquals(!title.equals("EasyPrivacy") && !title.equals("AdGuard Cookie Notices"),
                        row.getBoolean("enabled"));
                if (row.getBoolean("enabled")) enabled++;
            }
            assertEquals(china, hasChinese);
            assertEquals(china ? 4 : 3, enabled);
        }
    }

    @Test public void addingMissingPresetsPreservesEditsAndTrust() throws Exception {
        JSONObject edited = new JSONObject().put("url", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt")
                .put("title", "My filters").put("enabled", false);
        JSONArray rows = new JSONArray().put(edited);
        assertEquals(5, AdBlockPresets.addMissing(rows, "CN"));
        assertEquals(0, AdBlockPresets.addMissing(rows, "CN"));
        assertSame(edited, rows.getJSONObject(0));
        assertFalse(edited.optBoolean("trusted"));
        assertFalse(edited.getBoolean("enabled"));
    }

    @Test public void resetKeepsCustomRowsIncludingExplicitCustomAtPresetUrl() throws Exception {
        JSONArray original = new JSONArray();
        AdBlockPresets.addMissing(original, "CN");
        JSONObject custom = original.getJSONObject(0).put("builtIn", false)
                .put("title", "Custom EasyList").put("enabled", false).put("trusted", true);
        JSONObject mobile = original.getJSONObject(2);
        mobile.remove("builtIn");
        mobile.put("url", "https://filters.adtidy.org/extension/ublock/filters/11.txt").put("enabled", false);
        JSONArray reset = AdBlockPresets.resetBuiltIns(original, "US");
        assertEquals(5, reset.length());
        assertEquals(custom.toString(), AdBlockPresets.select(reset, false).getJSONObject(0).toString());
        JSONArray presets = AdBlockPresets.select(reset, true);
        assertEquals(4, presets.length());
        assertEquals("AdGuard Mobile Ads", presets.getJSONObject(0).getString("title"));
        assertTrue(presets.getJSONObject(0).getBoolean("enabled"));
        assertFalse(presets.toString().contains("AdGuard Chinese"));
        assertFalse(presets.toString().contains("filters.adtidy.org"));
    }

    @Test public void backupAndBothRestoreModesPreserveLocalPresetState() throws Exception {
        JSONObject local = AdBlockConfig.defaults().toJson();
        JSONArray rows = local.getJSONArray("subscriptions");
        AdBlockPresets.addMissing(rows, "US");
        JSONObject preset = rows.getJSONObject(0).put("enabled", false).put("trusted", true);
        rows.put(new JSONObject().put("url", "https://example.org/local").put("title", "Local").put("enabled", true));
        AdBlockConfig base = AdBlockConfig.parse(local);
        JSONArray exported = base.toBackupJson().getJSONArray("subscriptions");
        assertEquals(1, exported.length());
        assertEquals("Local", exported.getJSONObject(0).getString("title"));

        JSONObject archive = AdBlockConfig.defaults().toJson();
        JSONArray incoming = archive.getJSONArray("subscriptions");
        // Old archives contain unmarked built-ins, including regional ones absent locally.
        incoming.put(new JSONObject().put("url", "https://filters.adtidy.org/extension/ublock/filters/224.txt")
                .put("title", "Chinese").put("enabled", true));
        incoming.put(new JSONObject(preset.toString()).put("builtIn", false).put("enabled", true));
        incoming.put(new JSONObject().put("url", "https://example.org/imported")
                .put("title", "Imported").put("enabled", false).put("trusted", true));
        AdBlockConfig backup = AdBlockConfig.parseForBackup(archive);
        AdBlockConfig merged = AdBlockConfig.merge(base, backup);
        AdBlockConfig replaced = AdBlockConfig.replaceUserData(base, backup);
        assertEquals(2, merged.customSubscriptionCount);
        assertEquals(1, replaced.customSubscriptionCount);
        for (AdBlockConfig result : new AdBlockConfig[]{merged, replaced}) {
            JSONArray restored = result.toJson().getJSONArray("subscriptions");
            assertEquals(AdBlockPresets.select(base.toJson().getJSONArray("subscriptions"), true).toString(),
                    AdBlockPresets.select(restored, true).toString());
            JSONObject imported = restored.getJSONObject(restored.length() - 1);
            assertEquals("Imported", imported.getString("title"));
            assertFalse(imported.optBoolean("trusted"));
        }
    }
}
