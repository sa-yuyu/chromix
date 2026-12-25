package io.github.chromix.script;

import org.junit.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public final class ScriptDetailsTest {
    private UserScript script(String extra) {
        return UserScript.parse("// ==UserScript==\n// @name 中文脚本\n// @match https://*.example.test/*\n"
                + extra + "// ==/UserScript==\nvoid 0;");
    }
    @Test public void sizeCountsUtf8AndSitesIncludeExclusions() {
        UserScript script = script("// @include https://other.test/*\n// @exclude-match https://private.example.test/*\n"
                + "// @exclude *logout*\n");
        assertEquals(script.source.getBytes(StandardCharsets.UTF_8).length, ScriptDetails.bytes(script));
        assertTrue(ScriptDetails.bytes(script) > script.source.length());
        assertFalse(ScriptDetails.size(script("// @match https://example.test/*\n" + "// " + "a".repeat(1200) + "\n")).contains("（"));
        String sites = ScriptDetails.sites(script);
        assertTrue(sites.contains("@match  https://*.example.test/*"));
        assertTrue(sites.contains("@include  https://other.test/*"));
        assertTrue(sites.contains("@exclude-match  https://private.example.test/*"));
        assertTrue(sites.contains("@exclude  *logout*"));
    }
    @Test public void homepageUsesDocumentedAliasesAndOnlyWebUrls() {
        assertEquals("https://preferred.test/#about", ScriptDetails.homepage(script("// @homepage https://fallback.test/\n"
                + "// @homepageURL https://preferred.test/#about\n")));
        assertEquals("https://fallback.test/", ScriptDetails.homepage(script("// @homepageURL javascript:alert(1)\n"
                + "// @website https://fallback.test/\n")));
        assertEquals("https://namespace.test/", ScriptDetails.homepage(script("// @homepageURL https://user:pass@example.test/\n"
                + "// @homepage file:///etc/passwd\n// @namespace https://namespace.test/\n")));
    }
    @Test public void installationSourcesAndSupportMatchViolentmonkeyConventions() {
        UserScript pixiv = script("// @namespace https://github.com/Ahaochan/Tampermonkey\n"
                + "// @supportURL https://github.com/Ahaochan/Tampermonkey\n");
        String origin = "https://update.greasyfork.org/scripts/34153/Pixiv%20Plus.user.js";
        assertEquals("https://greasyfork.org/scripts/34153", ScriptDetails.homepage(pixiv, origin));
        assertEquals("https://github.com/Ahaochan/Tampermonkey", ScriptDetails.support(pixiv, origin));
        assertEquals("https://github.com/Ahaochan/Tampermonkey", ScriptDetails.homepage(pixiv, ""));
        UserScript explicit = script("// @homepageURL https://github.com/Ahaochan/Tampermonkey\n");
        assertEquals("https://github.com/Ahaochan/Tampermonkey", ScriptDetails.homepage(explicit, origin));
        assertEquals("https://github.com/Ahaochan/Tampermonkey/issues", ScriptDetails.support(explicit, origin));
        assertEquals("https://greasyfork.org/scripts/34153/feedback", ScriptDetails.support(script(""), origin));
        assertEquals("https://github.com/owner/repo", ScriptDetails.homepage(script(""), "https://raw.githubusercontent.com/owner/repo/main/a.user.js"));
        assertEquals("https://openuserjs.org/scripts/user/script", ScriptDetails.homepage(script(""), "https://openuserjs.org/install/user/script.min.user.js"));
        assertEquals("", ScriptDetails.homepage(script("// @namespace https://tampermonkey.net/\n"), "https://evil.test/a.user.js"));
        assertEquals("", ScriptDetails.homepage(script(""), "https://greasyfork.org.evil/scripts/1/a.user.js"));
        assertEquals("", ScriptDetails.support(script("// @supportURL javascript:alert(1)\n"), ""));
    }
    @Test public void iconSupportsWebRelativeAndEmbeddedRasterAddresses() {
        assertEquals("https://cdn.example.test/logo.png", ScriptDetails.icon(script("// @icon https://cdn.example.test/logo.png\n"), ""));
        assertEquals("https://example.test/icons/a.png", ScriptDetails.icon(script("// @icon ../icons/a.png\n"), "https://example.test/scripts/a.user.js"));
        assertEquals("", ScriptDetails.icon(script("// @icon file:///sdcard/photo.png\n"), ""));
        assertEquals("", ScriptDetails.icon(script("// @icon https://user:pass@example.test/a.png\n"), ""));
        assertEquals("data:image/png;base64,AAAA", ScriptDetails.icon(script("// @icon data:image/png;base64,AAAA\n"), ""));
    }
    @Test public void unsupportedDeclarationsAreExplicitAndNotAdvertisedAsWorking() {
        String features = ScriptDetails.features(script("// @grant GM_webRequest\n// @unwrap\n// @require https://example.test/lib.js\n"));
        assertTrue(features.contains("GM_webRequest")); assertTrue(features.contains("@require"));
        assertTrue(features.contains("脚本不会执行"));
        assertFalse(ScriptDetails.features(script("// @grant none\n")).contains("脚本不会执行"));
        assertFalse(ScriptDetails.features(script("// @grant GM_download\n// @grant GM.notification\n")).contains("脚本不会执行"));
        assertTrue(ScriptDetails.features(script("// @grant GM_cookie\n")).contains("读取、写入和删除"));
    }
    @Test public void executionFeaturesReflectFramesAndAwaitMetadata() {
        assertTrue(ScriptDetails.features(script("// @grant none\n")).contains("匹配的主框架与子框架"));
        String features = ScriptDetails.features(script("// @noframes\n// @top-level-await\n"));
        assertTrue(features.contains("仅主框架")); assertTrue(features.contains("@top-level-await"));
        assertFalse(features.contains("脚本不会执行"));
    }
    @Test public void displayUrlDecodesSafeUtf8WhilePreservingAsciiEscapesAndInvalidSequences() {
        assertEquals("https://update.greasyfork.org/scripts/435208/GitHub 中文化插件.meta.js",
                ScriptDetails.displayUrl("https://update.greasyfork.org/scripts/435208/GitHub%20%E4%B8%AD%E6%96%87%E5%8C%96%E6%8F%92%E4%BB%B6.meta.js"));
        assertEquals("https://greasyfork.org/scripts/435207-github-中文化插件-中文词库规则/code/GitHub 中文化插件 - 中文词库规则.js?v1.9.2.4-2026-11-10",
                ScriptDetails.displayUrl("https://greasyfork.org/scripts/435207-github-%E4%B8%AD%E6%96%87%E5%8C%96%E6%8F%92%E4%BB%B6-%E4%B8%AD%E6%96%87%E8%AF%8D%E5%BA%93%E8%A7%84%E5%88%99/code/GitHub%20%E4%B8%AD%E6%96%87%E5%8C%96%E6%8F%92%E4%BB%B6%20-%20%E4%B8%AD%E6%96%87%E8%AF%8D%E5%BA%93%E8%A7%84%E5%88%99.js?v1.9.2.4-2026-11-10"));
        assertEquals("https://example.test/a+b c%2Fd%3Fe%23f/中文",
                ScriptDetails.displayUrl("https://example.test/a+b%20c%2Fd%3Fe%23f/%E4%B8%AD%E6%96%87"));
        assertEquals("https://example.test/%FF%FE/%ZZ/%E4%B8",
                ScriptDetails.displayUrl("https://example.test/%FF%FE/%ZZ/%E4%B8"));
        // Reject BiDi override control characters (%E2%80%AE = U+202E RLO) to avoid visual spoofing.
        assertEquals("https://example.test/%E2%80%AEabc",
                ScriptDetails.displayUrl("https://example.test/%E2%80%AEabc"));
        assertEquals("data:text/plain,%E4%B8%AD%E6%96%87",
                ScriptDetails.displayUrl("data:text/plain,%E4%B8%AD%E6%96%87"));

        String features = ScriptDetails.features(script(
                "// @require https://cdn.test/%E4%BE%9D%E8%B5%96%20lib.js\n"
                        + "// @resource style https://cdn.test/%E6%A0%B7%E5%BC%8F%20v1.css\n"));
        assertTrue(features.contains("@require  https://cdn.test/依赖 lib.js"));
        assertTrue(features.contains("@resource  style https://cdn.test/样式 v1.css"));
    }
}
