// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.core.BackupArchive.Part;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.EnumSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptBackupTest {
    private static final String ONE = "11111111-1111-4111-8111-111111111111";
    private static final String TWO = "22222222-2222-4222-8222-222222222222";

    private static JSONObject item(String id, String namespace) throws Exception {
        String source = "// ==UserScript==\n// @name sample\n// @namespace " + namespace
                + "\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
        return new JSONObject().put("id", id).put("source", source).put("enabled", true);
    }

    private static JSONObject section(JSONObject... items) throws Exception {
        var scripts = new JSONArray();
        for (var item : items) scripts.put(item);
        return new JSONObject().put("format", "chrome-userscripts").put("version", 1)
                .put("scripts", scripts).put("policies", new JSONObject());
    }

    @Test public void identityUsesBothNameAndNamespaceAndIdsRemainUnique() throws Exception {
        var first = item(ONE, "alpha");
        assertEquals(2, ScriptStore.validateBackup(section(first, item(TWO, "beta")).toString()));
        assertThrows(IllegalArgumentException.class, () ->
                ScriptStore.validateBackup(section(first, item(TWO, "alpha")).toString()));
        assertThrows(IllegalArgumentException.class, () ->
                ScriptStore.validateBackup(section(first, item(ONE, "beta")).toString()));
    }

    @Test public void emptySectionIsPresentButUnselectedScriptsAreMissing() throws Exception {
        String json = section().toString();
        var preview = ScriptStore.previewBackup(json);
        assertEquals(EnumSet.of(Part.USERSCRIPTS), preview.availableParts());
        assertEquals(0, preview.scriptCount);
        assertThrows(IllegalArgumentException.class, () -> ScriptStore.previewBackup(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), EnumSet.of(Part.CHROME)));
    }

    @Test public void scriptSectionCannotWriteChromePoliciesOrCoercePolicyValues() throws Exception {
        var data = section(item(ONE, "alpha"));
        var policies = data.getJSONObject("policies");
        policies.put(ChromeFlag.STARTUP_NEW_TAB.policyKey, true);
        assertThrows(IllegalArgumentException.class, () -> ScriptStore.validateBackup(data.toString()));
        policies.remove(ChromeFlag.STARTUP_NEW_TAB.policyKey);
        policies.put("script:" + ONE + ":example.test", "false");
        assertThrows(IllegalArgumentException.class, () -> ScriptStore.validateBackup(data.toString()));
    }
}
