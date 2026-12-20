// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptPreparationTest {
    @Test public void preparedPoliciesOnlyCarrySuffixDataForTldRules() throws Exception {
        var none = new ScriptExclusions(List.of());
        var custom = new ScriptExclusions(List.of("*://custom.tld/*"));
        for (String rules : List.of("// @match *://example.*/*", "// @match *://sample.tld/*",
                "// @match <all_urls>\n// @exclude-match *://sample.tld/*")) {
            var entry = new ScriptStore.Entry("one", "// ==UserScript==\n// @name Test\n" + rules
                    + "\n// ==/UserScript==\nvoid 0;", true, "", 1);
            for (var exclusions : List.of(none, custom)) {
                var config = new JSONObject();
                ScriptPreparation.attachPolicyAndRegex(entry, config, exclusions, new JSONArray());
                if (exclusions == none && !rules.contains(".tld/")) {
                    assertFalse(config.has("publicSuffixes"));
                } else {
                    String data = config.getString("publicSuffixes");
                    for (String rule : List.of("co.uk", "github.io", "*.ck", "!www.ck"))
                        assertTrue(rule, data.contains(" " + rule + " "));
                }
            }
        }
    }

    @Test public void loadsValuesForBothApiSpellingsIncludingWriteOnlyAndListeners() throws Exception {
        for (String api : List.of("getValue", "getValues", "listValues", "deleteValue", "deleteValues",
                "setValue", "setValues", "addValueChangeListener", "removeValueChangeListener",
                "log", "cookie", "getResourceURL", "getValueExtra")) {
            for (String prefix : List.of("GM.", "GM_")) {
                String grant = prefix + api;
                String source = "// ==UserScript==\n// @name Test\n// @match <all_urls>\n// @grant "
                        + grant + "\n// ==/UserScript==\nvoid 0;";
                var entry = new ScriptStore.Entry("one", source, true, "", 1);
                assertEquals(grant, !List.of("log", "cookie", "getResourceURL", "getValueExtra").contains(api),
                        entry.script.usesValues);
            }
        }
    }

    @Test public void reuseRequiresIdenticalCodePolicyAndValues() throws Exception {
        String source = "// ==UserScript==\n// @name Test\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("one", source, true, "", 1);
        var prepared = new ScriptEarlyRuntime.Prepared(entry);
        prepared.policy = "old policy";
        prepared.values = "{}";
        assertTrue(ScriptPreparation.unchanged(prepared, entry, "old policy", "{}"));
        assertFalse(ScriptPreparation.unchanged(prepared, entry, "new policy", "{}"));
        assertFalse(ScriptPreparation.unchanged(prepared, entry, "old policy", "{\"k\":1}"));
        var edited = new ScriptStore.Entry("one", source + "\nvoid 1;", true, "", 1);
        assertFalse(ScriptPreparation.unchanged(prepared, edited, "old policy", "{}"));
        assertFalse(ScriptPreparation.unchanged(null, entry, "old policy", "{}"));
    }

    @Test public void plainPopupAndStartupCacheKeepIsIncognitoDynamic() throws Exception {
        String source = "// ==UserScript==\n// @name Popup\n// @match https://example.test/*\n// @grant none\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("one", source, true, "", 1);
        var assets = new JSONObject().put("requires", new JSONArray()).put("resources", new JSONObject());
        JSONObject base = ScriptConfiguration.build(entry, assets);
        assertFalse(base.has("isIncognito"));
        String prefix = ScriptStartupCache.compile(base);
        assertFalse(prefix.contains("isIncognito"));

        for (boolean incognito : new boolean[]{false, true}) {
            JSONObject dynamic = new JSONObject();
            ScriptPreparation.attachPolicyAndRegex(entry, dynamic, new ScriptExclusions(List.of()), new JSONArray());
            dynamic.put("isIncognito", incognito);
            String cachedArg = ScriptStartupCache.argument(prefix, dynamic, null);
            String cachedJson = new org.json.JSONTokener(cachedArg).nextValue().toString();
            assertEquals(incognito, new JSONObject(cachedJson).getBoolean("isIncognito"));

            JSONObject full = new JSONObject(base.toString()).put("isIncognito", incognito);
            String fullArg = ScriptStartupCache.argument(null, full, null);
            String fullJson = new org.json.JSONTokener(fullArg).nextValue().toString();
            assertEquals(incognito, new JSONObject(fullJson).getBoolean("isIncognito"));

            String expr = PlainPopup.expression(base, 12.5, "https://example.test/", "1.0.0", new JSONObject(), incognito);
            assertTrue(expr.contains("\"isIncognito\":" + incognito));
            assertFalse(expr.contains("\"isIncognito\":" + !incognito));
        }
    }
}
