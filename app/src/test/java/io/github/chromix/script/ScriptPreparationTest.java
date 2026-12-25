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

    @Test public void singlePassQuoteMatchesJsonObjectQuoteAndAsciiJson() {
        String[] samples = {
            "", "plain ascii", "中文内容 🚀", "quote \" and backslash \\ and </script>",
            "line1\nline2\r\t\b\f\u0000\u0007\u2028\u2029", "{\"a\":\"b</c>\"}"
        };
        for (String sample : samples) {
            String expected = io.github.chromix.core.ScriptSource.asciiJson(JSONObject.quote(sample));
            String actual = io.github.chromix.core.ScriptSource.quoteAsciiJson(sample);
            assertEquals(sample, expected, actual);
        }
    }

    @Test public void startupCacheSharesEntriesAndBoundsMemory() {
        ScriptStartupCache cache = new ScriptStartupCache();
        String source = "// ==UserScript==\n// @name Shared\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("s1", source, true, "", 1);
        cache.put(entry, "\"prefix1\",");
        assertEquals("\"prefix1\",", cache.get(entry));
        assertEquals("\"prefix1\",", cache.get(entry)); // Non-destructive shared read.
        assertEquals(10, cache.retainedChars());

        var changed = new ScriptStore.Entry("s1", source + "\nvoid 1;", true, "", 2);
        assertNull(cache.get(changed));
        assertEquals(0, cache.retainedChars());

        cache.put(entry, "\"prefix2\",");
        cache.expire(); // Stops background disk prewarm without evicting active shared prefixes.
        assertEquals("\"prefix2\",", cache.get(entry));

        cache.clear();
        assertNull(cache.get(entry));
        assertEquals(0, cache.retainedChars());
    }

    @Test public void preparedReleasePreservesValueSignatureForReuse() {
        String source = "// ==UserScript==\n// @name Values\n// @match https://example.test/*\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("v1", source, true, "", 1);
        var prepared = new ScriptEarlyRuntime.Prepared(entry);
        prepared.policy = "{}";
        prepared.recordValues("{\"count\":1}");
        prepared.baseSource = "let k=()=>{};";
        prepared.source = "k();";
        prepared.hasBase = true;
        prepared.releaseSources();
        assertNull(prepared.source);
        assertNull(prepared.baseSource);
        assertNull(prepared.values);
        assertTrue(prepared.hasBase);
        assertTrue(prepared.hasValues);
        assertTrue(ScriptPreparation.unchanged(prepared, entry, "{}", "{\"count\":1}"));
        assertFalse(ScriptPreparation.unchanged(prepared, entry, "{}", "{\"count\":2}"));
    }

    @Test public void attachPolicyAndRegexExportsJsRegexRulesSeparately() throws Exception {
        String source = "// ==UserScript==\n// @name Shortlinks\n// @match *://*/*\n"
                + "// @exclude /^https?:\\/\\/(?!(docs\\.google\\.com\\/)).*google\\..*/\n"
                + "// @exclude /#blocked$/\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("short", source, true, "", 1);
        var exclusions = new ScriptExclusions(List.of("/(?=secret)/"));
        var config = new JSONObject();
        ScriptPreparation.attachPolicyAndRegex(entry, config, exclusions, new JSONArray());
        assertTrue(config.getJSONObject("regexPrograms").has("/#blocked$/"));
        assertFalse(config.getJSONObject("regexPrograms").has("/(?=secret)/"));
        assertTrue(config.getJSONObject("jsRegexRules").getBoolean("/(?=secret)/"));
        assertTrue(config.getJSONObject("jsRegexRules")
                .getBoolean("/^https?:\\/\\/(?!(docs\\.google\\.com\\/)).*google\\..*/"));
    }

    @Test public void chunkedNativeBuildMatchesFlatBuildAndIsolatesPerTabSecrets() throws Exception {
        ScriptTemplates templates = ScriptTemplates.load();
        String source = "// ==UserScript==\n// @name 中文脚本\n// @match *://*.example.tld/*\n"
                + "// @grant GM_getValue\n// ==/UserScript==\nconsole.log('你好');";
        var entry = new ScriptStore.Entry("s-tld", source, true, "", 7);
        var assets = new JSONObject().put("requires", new JSONArray()).put("resources", new JSONObject());
        JSONObject base = ScriptConfiguration.build(entry, assets);
        String prefixText = ScriptStartupCache.compile(base);
        var compiled = new ScriptStartupCache.CompiledPrefix(prefixText, ScriptStartupCache.blobKey("pfx", prefixText));

        JSONObject dynamic = new JSONObject();
        ScriptPreparation.attachPolicyAndRegex(entry, dynamic, new ScriptExclusions(List.of()), new JSONArray());
        dynamic.put("isIncognito", false);

        String largeValues = "{\"payload\":\"" + "v".repeat(5000) + "\"}";
        JSONObject platform = new JSONObject().put("os", "android").put("browserName", "Chrome");

        for (String realm : new String[]{"page", "content"}) {
            for (boolean staged : new boolean[]{false, true}) {
                var item = new ScriptEarlyRuntime.Prepared(entry, realm);
                String values = staged ? largeValues : null;
                String outerBefore = staged ? "let " + item.key + "=" : "";
                String outerAfter = staged ? ";" : "";
                String flat = outerBefore + ScriptPreparation.buildSource(
                        templates, item, dynamic, prefixText, false, true, staged, values,
                        false, "prim-secret-1", "stage-secret-1", "wake-secret-1", platform) + outerAfter;

                var chunks = ScriptPreparation.buildChunks(
                        templates, item, dynamic, compiled, false, true, staged, values,
                        outerBefore, outerAfter,
                        false, "prim-secret-1", "stage-secret-1", "wake-secret-1", platform);
                var spec = new io.github.chromix.host.NativeDevToolsBridge.ScriptSpec(item.key, chunks, "");
                String materialized = spec.materialize();
                assertEquals("realm=" + realm + " staged=" + staged, flat, materialized);

                boolean hasRuntimeBlob = false, hasPrefixBlob = false, hasDynamicBlob = false, hasValuesBlob = false;
                for (var chunk : chunks) {
                    if (chunk.blobKey == null) continue;
                    if (chunk.blobKey.startsWith("rt:")) hasRuntimeBlob = true;
                    if (chunk.blobKey.startsWith("pfx:")) hasPrefixBlob = true;
                    if (chunk.blobKey.startsWith("dyn:")) hasDynamicBlob = true;
                    if (chunk.blobKey.startsWith("val:")) hasValuesBlob = true;
                    // Shared blobs must never carry per-tab secrets.
                    for (String secret : List.of(item.key, item.token, item.announce,
                            "prim-secret-1", "stage-secret-1", "wake-secret-1")) {
                        assertFalse("shared blob " + chunk.blobKey + " leaked " + secret,
                                chunk.content.contains(secret));
                    }
                }
                if ("page".equals(realm)) {
                    assertFalse("page realm must reuse shared factory", hasRuntimeBlob);
                    assertTrue("page realm must call prim.createRuntime", materialized.contains("prim.createRuntime(stageSecret,"));
                } else {
                    assertTrue("content realm runtime blob", hasRuntimeBlob);
                }
                assertTrue("prefix blob", hasPrefixBlob);
                assertTrue("tld dynamic blob", hasDynamicBlob);
                assertEquals("large values blob", staged, hasValuesBlob);
            }
        }
    }

    @Test public void earlyModeAndCompileSyncFlagsReflectExecutionMode() throws Exception {
        ScriptTemplates templates = ScriptTemplates.load();
        String source = "// ==UserScript==\n// @name ModeCheck\n// @match https://example.test/*\n"
                + "// @run-at document-end\n// ==/UserScript==\nvoid 0;";
        var entry = new ScriptStore.Entry("mode", source, true, "", 1);
        JSONObject config = new JSONObject()
                .put("id", entry.id)
                .put("info", new JSONObject(entry.script.info()))
                .put("excludeMatch", new JSONArray())
                .put("disabledSites", new JSONArray())
                .put("regexPrograms", new JSONObject())
                .put("isIncognito", false);
        JSONObject platform = new JSONObject().put("os", "android").put("browserName", "Chrome");

        for (boolean fallback : new boolean[]{false, true}) {
            for (boolean earlyMode : new boolean[]{false, true}) {
                var item = new ScriptEarlyRuntime.Prepared(entry, "page");
                String code = ScriptPreparation.buildSource(
                        templates, item, config, null, fallback, earlyMode, false, null,
                        false, "prim-k", "stage-s", "wake-b", platform);
                assertFalse("leftover __EARLY_MODE__", code.contains("__EARLY_MODE__"));
                assertTrue("missing compileSync:true", code.contains("compileSync:true"));
                boolean expectedPage = !fallback;
                boolean expectedEarly = !fallback && earlyMode;
                assertTrue("early:" + expectedEarly, code.contains("early:" + expectedEarly));
                assertTrue("bootstrap early check", code.contains("if (" + expectedPage + " && " + expectedEarly + " && prim)"));
            }
        }
    }
}
