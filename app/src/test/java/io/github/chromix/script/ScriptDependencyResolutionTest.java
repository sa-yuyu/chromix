package io.github.chromix.script;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScriptDependencyResolutionTest {
    @Test public void missingDependencyPathCannotResolveToScriptOrDirectory() {
        for (String address : List.of("", "  ", "#", "#sha256=abc")) {
            assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.resolve(SOURCE, address));
        }
    }
    private static final String SOURCE = "https://example.test/scripts/a.user.js?rev=1";

    @Test public void relativeAddressesUseInstallationNotPageAndKeepIntegrity() {
        assertEquals("https://example.test/lib.js#sha256=abc", ScriptDependencies.resolve(SOURCE, "../lib.js#sha256=abc"));
        assertEquals("https://example.test/scripts/x.css", ScriptDependencies.resolve(SOURCE, "./x.css"));
        assertEquals("https://example.test/scripts/a.user.js?rev=2", ScriptDependencies.resolve(SOURCE, "?rev=2"));
        assertEquals("https://example.test/root.txt", ScriptDependencies.resolve(SOURCE, "/root.txt"));
        assertEquals("https://cdn.test/a.js", ScriptDependencies.resolve(SOURCE, "//cdn.test/a.js"));
        assertEquals("data:text/plain,a#b", ScriptDependencies.resolve("", "data:text/plain,a#b"));
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.resolve("", "./local.js"));
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.resolve(SOURCE, "file:///local.js"));
    }

    @Test public void malformedResourceIsReportedWithoutBreakingMetadata() {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name bad\n// @match https://example.test/*\n"
                + "// @resource incomplete\n// ==/UserScript==\n");
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.load(script, new ScriptNetwork.Cancellation()));
        assertEquals(List.of(), script.info().get("resources"));
    }

    @Test public void failedRelativeResourceDoesNotPublishEarlierData() throws Exception {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Partial\n// @match https://example.test/*\n"
                + "// @resource first data:text/plain,ready\n// @resource second ./missing.txt\n// ==/UserScript==\n");
        assertThrows(IllegalArgumentException.class,
                () -> ScriptDependencies.load(script, "", new ScriptNetwork.Cancellation()));
        assertEquals("https://example.test/scripts/missing.txt", ScriptDependencies.resolve(SOURCE, "./missing.txt"));
    }

    @Test public void onlyWinningResourceIsLoadedAndRequiresStayOrdered() throws Exception {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Dependencies\n// @match https://example.test/*\n"
                + "// @resource icon ./shadowed.txt\n// @require data:text/javascript,first\n"
                + "// @require data:text/javascript,second\n// @resource icon data:text/plain,winner\n// ==/UserScript==\n");
        assertEquals(List.of(Map.of("name", "icon", "url", "data:text/plain,winner")), script.info().get("resources"));
        var assets = ScriptDependencies.load(script, new ScriptNetwork.Cancellation());
        assertEquals("first", assets.getJSONArray("requires").getString(0));
        assertEquals("second", assets.getJSONArray("requires").getString(1));
        assertEquals("winner", assets.getJSONObject("resources").getJSONObject("icon").getString("text"));
        assertNull(ScriptAssetCache.decodeAssets("{\"format\":2}"));
        assertNotNull(ScriptAssetCache.decodeAssets(assets.toString()));
    }
}
