package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import org.junit.Test;
import static org.junit.Assert.*;

public class UserScriptTest {
    private UserScript parse(String rules) {
        return UserScript.parse("// ==UserScript==\n// @name Test\n" + rules + "\n// ==/UserScript==\nvoid 0;");
    }
    private UserScript parseApi(String rules) {
        return parse("// @match https://example.test/*\n" + rules);
    }

    @Test public void grantsPreserveExactNamesAndRejectMixedNone() {
        assertEquals(java.util.List.of(), parseApi("").info().get("grant"));
        assertEquals(java.util.List.of("none"), parseApi("// @grant none").info().get("grant"));
        for (String order : new String[]{"none\n// @grant GM_setValue", "GM.setValue\n// @grant none"}) {
            UserScript mixed = parseApi("// @grant " + order);
            assertTrue(mixed.limitations.stream().anyMatch(message -> message.contains("@grant none")));
            assertFalse(mixed.plainPopup());
        }
        UserScript unknown = parseApi("// @grant GM.getValue\n// @grant GM.futureMethod");
        assertTrue(unknown.limitations.isEmpty());
        assertEquals(java.util.List.of("GM.getValue", "GM.futureMethod"), unknown.info().get("grant"));
        assertFalse(UserScript.GRANTS.contains("GM.futureMethod"));
        for (String name : new String[]{"GM_xmlhttpRequest", "GM.xmlHttpRequest", "GM.xmlhttpRequest",
                "GM_getResourceText", "GM.getResourceText", "GM_getResourceURL", "GM.getResourceURL",
                "GM.getResourceUrl"}) {
            assertTrue(name, UserScript.GRANTS.contains(name));
            assertEquals(name, java.util.List.of(name), parseApi("// @grant " + name).info().get("grant"));
        }
        assertFalse(UserScript.GRANTS.contains("GM_xmlHttpRequest"));
    }

    @Test public void scriptInfoKeepsDeclaredRealmAndMetadataDefaults() {
        var defaults = parseApi("").info();
        assertFalse(defaults.containsKey("injectInto"));
        assertEquals("", defaults.get("runAt"));
        assertEquals("", defaults.get("version"));
        assertEquals(java.util.List.of(), defaults.get("resources"));
        for (String mode : new String[]{"auto", "page", "content"}) {
            UserScript script = parseApi("// @inject-into " + mode + "\n// @grant GM.info");
            assertEquals(mode, script.info().get("injectInto"));
            assertEquals(java.util.List.of("GM.info"), script.info().get("grant"));
            assertFalse(script.info().containsKey("grants"));
        }
    }

    @Test public void tldUsesPublicSuffixesWhileStarRemainsAGlob() {
        UserScript exact = parse("// @match *://sample.tld/*");
        for (String suffix : java.util.List.of("com", "co.uk", "github.io", "b.ck", "x.kawasaki.jp", "xyz123"))
            assertTrue(suffix, exact.matches("https://sample." + suffix + "/"));
        for (String suffix : java.util.List.of("other.com", "user.github.io", "www.ck", "city.kawasaki.jp", "unknown.test"))
            assertFalse(suffix, exact.matches("https://sample." + suffix + "/"));
        assertFalse(exact.matches("https://sub.sample.com/"));
        UserScript group = parse("// @match *://*.sample.tld/*\n// @exclude-match *://private.sample.tld/*");
        assertTrue(group.matches("https://a.sample.co.uk/"));
        assertFalse(group.matches("https://private.sample.co.uk/"));
        assertFalse(group.matches("https://a.sample.other.com/"));
        assertTrue(parse("// @match *://sample.*/*").matches("https://sample.other.com/"));
        assertTrue(parse("// @match *://sample*/*").matches("https://sample.other.com/"));
    }

    @Test public void matchesOnlyHostBoundariesAndWebSchemes() {
        UserScript script = parse("// @match *://*.example.com/*");
        for (String url : new String[]{"https://example.com/", "http://a.example.com/path?q=1#part", "https://example.com:8443/"}) assertTrue(url, script.matches(url));
        for (String url : new String[]{"https://evilexample.com/", "https://example.com.evil/", "https://user@example.com/", "file://example.com/a", "chrome://settings", "about:blank", "not a url", null}) assertFalse(url, script.matches(url));
    }
    @Test public void exclusionsOverrideBothKindsOfInclusion() {
        UserScript s = parse("// @match https://example.com/*\n// @include https://other.test/*\n// @exclude *private*\n// @exclude-match *://example.com/admin/*");
        assertTrue(s.matches("https://other.test/page"));
        assertFalse(s.matches("https://other.test/private"));
        assertFalse(s.matches("https://example.com/admin/users"));
        assertFalse(s.matches("https://example.com/home#private"));
    }
    @Test public void pathsTreatRegexCharactersLiterallyAndIncludeQueries() {
        UserScript s = parse("// @match https://example.com/a.b?x=*");
        assertTrue(s.matches("https://example.com/a.b?x=3#here"));
        assertFalse(s.matches("https://example.com/axb?x=3"));
        assertFalse(s.matches("https://example.com/a.b"));
    }
    @Test public void regexIncludesSearchWholeUrlAndExclusionsTakePriority() {
        UserScript script = parse("// @match https://other.test/*\n// @include /^https?:\\/\\/(?:www\\.)?example\\.com\\/items\\/\\d+(?:[?#].*)?$/\n"
                + "// @exclude /[?&]private=1(?:&|#|$)/\n// @exclude /#blocked$/");
        assertTrue(script.limitations.isEmpty());
        assertTrue(script.matches("https://EXAMPLE.com/ITEMS/42?q=1#ok"));
        assertTrue(script.matches("http://www.example.com/items/7"));
        assertTrue(script.matches("https://other.test/page"));
        assertFalse(script.matches("https://example.com/items/42?private=1"));
        assertFalse(script.matches("https://other.test/page#BLOCKED"));
        assertFalse(script.matches("https://example.com.evil/items/42"));
        assertTrue(parse("// @include /example/").matches("https://other.test/example"));
    }
    @Test public void includeGlobsIgnoreAsciiCaseAndRetainFragmentWhileMatchPathsDoNot() {
        assertTrue(parse("// @include https://example.com/PATH#TAB").matches("https://example.com/path#tab"));
        assertFalse(parse("// @match https://example.com/PATH*").matches("https://example.com/path"));
        assertTrue(parse("// @match https://example.com/path").matches("https://example.com/path#anything"));
    }
    @Test public void invalidOrUnsupportedRegexNeverDropsAnExclusionAndDeduplicatesLimitations() {
        for (String expression : new String[]{"/[/", "/(/", "/(?i)a/", "/a++/", "/a{1001}/"}) {
            UserScript script = parse("// @match *://*/*\n// @exclude " + expression);
            assertFalse(expression, script.limitations.isEmpty());
            assertFalse(expression, script.matches("https://example.com/public"));
        }
        UserScript dup = parse("// @match *://*/*\n// @exclude /[/\n// @exclude /(/");
        assertEquals(1, dup.limitations.size());
        for (String expression : new String[]{"/(?=secret)/", "/(?<=a)b/", "/(a)\\1/", "/中文/"}) {
            UserScript script = parse("// @match *://*/*\n// @exclude " + expression);
            assertTrue(expression, script.limitations.isEmpty());
        }
        UserScript shortlinks = parse("// @match *://*/*\n"
                + "// @exclude /^https?:\\/\\/(?!(www\\.google\\.com\\/(recaptcha\\/|url)|docs\\.google\\.com\\/|drive\\.google\\.com\\/)).*google\\..*/\n"
                + "// @exclude /^https?:\\/\\/([a-z0-9]+\\.)*(facebook|instagram|tiktok)\\.com\\/(?!(flx\\/warn\\/|linkshim\\/|link\\/v2)).*/");
        assertTrue(shortlinks.limitations.isEmpty());
        assertFalse(shortlinks.matches("https://www.google.com/search?q=1"));
        assertTrue(shortlinks.matches("https://www.google.com/recaptcha/api2"));
        assertFalse(shortlinks.matches("https://www.facebook.com/home"));
        assertTrue(shortlinks.matches("https://www.facebook.com/flx/warn/?u=1"));
    }
    @Test public void allUrlsStillExcludesInternalAndFilePages() {
        UserScript s = parse("// @match <all_urls>");
        assertTrue(s.matches("http://127.0.0.1:8765/probe.html"));
        assertFalse(s.matches("file:///sdcard/private.html"));
        assertFalse(s.matches("javascript:alert(1)"));
    }
    @Test public void unsupportedRunAtIsVisible() {
        UserScript s = parse("// @match *://*/*\n// @run-at invalid-phase\n// @grant GM_xmlhttpRequest\n// @require https://example.com/a.js");
        assertEquals(1, s.limitations.size());
        assertTrue(parse("// @match *://*/*\n// @grant GM_registerMenuCommand").limitations.isEmpty());
    }
    @Test public void noframesDoesNotChangeEarlyRuntimeEligibility() {
        String match = "// @match *://*/*\n";
        for (String phase : new String[]{"document-start", "document-body", "document-end", "document-idle"}) {
            String rules = match + "// @run-at " + phase;
            UserScript allFrames = parse(rules);
            assertTrue(phase, allFrames.runsInSubframes());

            UserScript topOnly = parse(rules + "\n// @noframes");
            assertFalse(phase, topOnly.runsInSubframes());
            assertEquals(phase, allFrames.earlyRuntime(), topOnly.earlyRuntime());
        }
        UserScript topOnly = parse(match + "// @noframes\n// @inject-into page");
        assertTrue(topOnly.earlyRuntime());
        assertFalse(topOnly.preRegisterBody());
        assertFalse(topOnly.runsInSubframes());
    }

    @Test public void preRegisterBodyOnlyIncludesStartAndBodyAcrossRealms() {
        String match = "// @match https://example.test/*\n";
        for (String realm : new String[]{"page", "auto", "content"}) {
            assertTrue(realm + " start", parse(match + "// @inject-into " + realm + "\n// @run-at document-start").preRegisterBody());
            assertTrue(realm + " body", parse(match + "// @inject-into " + realm + "\n// @run-at document-body").preRegisterBody());
            assertFalse(realm + " end", parse(match + "// @inject-into " + realm + "\n// @run-at document-end").preRegisterBody());
            assertFalse(realm + " idle", parse(match + "// @inject-into " + realm + "\n// @run-at document-idle").preRegisterBody());
        }
    }
    @Test public void selectsEarlyRegistrationAndRealPageWorldExplicitly() {
        UserScript early = parse("// @match *://*/*\n// @run-at document-start");
        assertTrue(early.limitations.isEmpty());
        assertTrue(early.earlyRuntime()); assertFalse(early.pageWorld());
        UserScript page = parse("// @match *://*/*\n// @grant unsafeWindow\n// @grant GM_getValue");
        assertTrue(page.limitations.isEmpty());
        assertTrue(page.earlyRuntime()); assertTrue(page.autoWorld());
        assertTrue(parse("// @match *://*/*\n// @inject-into page").pageWorld());
        assertTrue(parse("// @match *://*/*\n// @grant none").autoWorld());
        assertFalse(parse("// @match *://*/*\n// @inject-into content").pageWorld());
        UserScript contentUnsafe = parse("// @match *://*/*\n// @inject-into content\n// @grant unsafeWindow");
        assertTrue(contentUnsafe.limitations.isEmpty());
        assertFalse(contentUnsafe.pageWorld());
        assertTrue(parse("// @match *://*/*\n// @inject-into auto").limitations.isEmpty());
        assertTrue(parse("// @match *://*/*\n// @inject-into auto").autoWorld());
        assertTrue(parse("// @match *://*/*\n// @inject-into auto").earlyRuntime());
    }
    @Test public void onlyExplicitUnprivilegedLateAutoScriptsUsePlainPopup() {
        String rules = "// @match https://example.test/*\n";
        assertTrue(parse(rules + "// @grant none").plainPopup());
        assertTrue(parse(rules + "// @grant none\n// @run-at document-end").plainPopup());
        assertFalse(parse(rules).plainPopup());
        assertFalse(parse(rules + "// @grant GM.getValue").plainPopup());
        for (String option : new String[]{"@run-at document-start", "@run-at document-body",
                "@inject-into content", "@inject-into page", "@grant unsafeWindow"}) {
            assertFalse(option, parse(rules + "// @grant none\n// " + option).plainPopup());
        }
    }

    @Test public void popupRecoveryRequiresLateTimingAndAnIsolatedFallback() {
        String match = "// @match https://example.test/*\n";
        assertTrue(parse(match).canRecoverPopup());
        for (String phase : new String[]{"document-end", "document-idle"}) {
            String rules = match + "// @run-at " + phase + "\n";
            assertTrue(parse(rules + "// @grant none").canRecoverPopup());
            assertTrue(parse(rules + "// @inject-into auto\n// @grant GM_getValue").canRecoverPopup());
            for (String excluded : new String[]{"@grant unsafeWindow", "@inject-into page",
                    "@inject-into content", "@sandbox DOM"}) {
                assertFalse(excluded, parse(rules + "// " + excluded).canRecoverPopup());
            }
        }
        for (String phase : new String[]{"document-start", "document-body"}) {
            assertFalse(parse(match + "// @run-at " + phase).canRecoverPopup());
        }
    }

    @Test public void resolvesImplicitWorldWithoutChangingMetadataOrTiming() {
        String match = "// @match https://example.test/*\n";
        for (String grant : new String[]{"", "// @grant none", "// @grant GM_getValue", "// @grant unsafeWindow"}) {
            UserScript script = parse(match + grant);
            assertTrue(script.autoWorld());
            assertTrue(script.earlyRuntime());
            assertEquals("document-end", script.runAt);
            assertFalse(script.info().containsKey("injectInto"));
        }
        UserScript dom = parse(match + "// @sandbox DOM\n// @grant none");
        assertFalse(dom.earlyRuntime());
        assertFalse(dom.autoWorld());
        assertFalse(dom.pageWorld());
        assertTrue(parse(match + "// @sandbox DOM\n// @inject-into page").pageWorld());
        assertTrue(parse(match + "// @sandbox DOM\n// @inject-into auto").autoWorld());
        assertFalse(parse(match + "// @inject-into content\n// @grant unsafeWindow").earlyRuntime());
    }

    @Test public void acceptsBodyPhaseAndPresenceBasedTopLevelAwait() {
        UserScript body = parse("// @match *://*/*\n// @run-at document-body");
        assertTrue(body.limitations.isEmpty()); assertTrue(body.earlyRuntime());
        assertFalse(body.pageWorld()); assertEquals("document-body", body.info().get("runAt"));
        assertFalse(body.topLevelAwait()); assertFalse(body.info().containsKey("topLevelAwait"));
        for (String declaration : new String[]{"// @top-level-await", "// @top-level-await true", "// @top-level-await false"}) {
            // VM boolean metadata is enabled by presence, regardless of a trailing value.
            UserScript script = parse("// @match *://*/*\n" + declaration);
            assertTrue(script.limitations.isEmpty()); assertTrue(script.topLevelAwait());
            assertEquals(true, script.info().get("topLevelAwait"));
            assertTrue(script.earlyRuntime());
        }
        assertFalse(parse("// @match *://*/*\n// @unwrap\n// @top-level-await").limitations.isEmpty());
    }
    @Test public void acceptsExplicitWindowActionsAndKeepsGrantNoneExclusive() {
        for (String name : new String[]{"window.close", "window.focus"}) {
            UserScript script = parse("// @match https://example.test/*\n// @grant " + name);
            assertTrue(script.limitations.isEmpty());
            assertTrue(script.matches("https://example.test/"));
            assertFalse(parse("// @match *://*/*\n// @grant none\n// @grant " + name).limitations.isEmpty());
        }
        assertTrue(parse("// @match *://*/*\n// @grant GM.close").limitations.isEmpty());
        assertTrue(parse("// @match *://*/*\n// @grant GM.focus").limitations.isEmpty());
    }
    @Test public void unknownGrantsRemainMetadataWithoutBlockingSupportedScriptFeatures() {
        UserScript script = parse("// @match https://example.test/*\n// @grant GM_setValue\n// @grant GM_futureApi\n// @grant GM.futureApi");
        assertTrue(script.limitations.isEmpty());
        assertTrue(script.matches("https://example.test/page"));
        assertTrue(script.values("grant").contains("GM_futureApi"));
        assertFalse(UserScript.GRANTS.contains("GM_futureApi"));
        assertTrue(UserScript.GRANTS.contains("GM.xmlhttpRequest"));
    }
    @Test public void translationsAreDisplayOnlyAndUseLanguageFallback() {
        UserScript s = parse("// @match https://example.test/*\n// @name:zh-CN 简体\n// @name:ZH 中文\n"
                + "// @description Original\n// @description:zh-cn 本地说明\n// @name:en   \n"
                + "// @name:en English\n// @grant:en GM_getValue\n// @antifeature ads\n// @compatible chrome");
        assertEquals("简体", s.displayName(java.util.Locale.CHINA));
        assertEquals("简体", s.displayName(java.util.Locale.forLanguageTag("zh-Hans-CN")));
        assertEquals("中文", s.displayName(java.util.Locale.TAIWAN));
        assertEquals("English", s.displayName(java.util.Locale.US));
        assertEquals("Test", s.displayName(java.util.Locale.FRANCE));
        assertEquals("本地说明", s.displayDescription(java.util.Locale.CHINA));
        assertEquals("Original", s.displayDescription(java.util.Locale.TAIWAN));
        assertEquals("Test", s.info().get("name"));
        assertEquals("简体", s.info().get("name:zh-cn"));
        assertEquals(java.util.List.of("ads"), s.info().get("antifeature"));
        assertEquals(java.util.List.of("chrome"), s.info().get("compatible"));
        assertTrue(s.values("grant").isEmpty());
    }
    @Test public void parsesBomCrLfAndRepeatedRules() {
        UserScript s = UserScript.parse("\ufeff// ==UserScript==\r\n// @name 示例\r\n// @match https://a.test/*\r\n// @match https://b.test/*\r\n// ==/UserScript==");
        assertEquals("示例", s.name); assertEquals(2, s.values("match").size());
        assertEquals("document-end", s.runAt);
    }
    @Test public void defaultAutoRegistersEarlyButRunsAtDocumentEnd() {
        UserScript script = parse("// @match https://example.test/*");
        assertEquals("document-end", script.runAt);
        assertEquals("", script.info().get("runAt"));
        assertFalse(script.info().containsKey("run-at"));
        assertTrue(script.values("grant").isEmpty());
        assertTrue(script.earlyRuntime());
        assertFalse(script.pageWorld());
        assertTrue(script.autoWorld());
        UserScript idle = parse("// @match https://example.test/*\n// @run-at document-idle");
        assertEquals("document-idle", idle.runAt);
        assertEquals("document-idle", idle.info().get("runAt"));
    }
    @Test public void acceptsLeadingCommentsAndMatchHostWildcards() {
        UserScript s = UserScript.parse("/* globals jQuery, $, Vue */\n// eslint-disable\n// ==UserScript==\n"
                + "// @name HTML5视频播放工具\n// @match https://video.sina.*/*\n// @match https://lemonlive*/*\n"
                + "// @match https://*.google.*/*\n// @inject-into content\n// @grant unsafeWindow\n// ==/UserScript==\nvoid 0;");
        assertEquals("HTML5视频播放工具", s.name);
        assertTrue(s.limitations.isEmpty());
        assertFalse(s.pageWorld());
        assertTrue(s.matches("https://video.sina.com.cn/v/1"));
        assertFalse(s.matches("https://video.sinaevil.com/v/1"));
        assertTrue(s.matches("https://lemonlive.tv/room/1"));
        assertFalse(s.matches("https://evillemonlive.tv/room/1"));
        assertTrue(s.matches("https://www.google.co.jp/search"));
        assertFalse(s.matches("https://evilgoogle.com/search"));
    }
    @Test public void acceptsPortsAndIpv6InMatchRules() {
        UserScript lark = parse("// @match http://0.0.0.0:3000/*");
        assertTrue(lark.matches("http://0.0.0.0:3000/app"));
        assertFalse(lark.matches("http://0.0.0.0:3001/app"));
        assertFalse(lark.matches("https://0.0.0.0:3000/app"));

        UserScript local = parse("// @match *://localhost:8080/*");
        assertTrue(local.matches("http://localhost:8080/"));
        assertTrue(local.matches("https://localhost:8080/path"));
        assertFalse(local.matches("http://localhost:9090/"));

        UserScript ipv6 = parse("// @match http://[::1]:3000/*");
        assertTrue(ipv6.matches("http://[::1]:3000/test"));
        assertFalse(ipv6.matches("http://[::1]:3001/test"));

        UserScript wildPort = parse("// @match http://example.com:*/*");
        assertTrue(wildPort.matches("http://example.com/"));
        assertTrue(wildPort.matches("http://example.com:8080/"));

        UserScript defaultPort = parse("// @match https://example.com:443/*\n// @match http://example.com:80/*");
        assertTrue(defaultPort.matches("https://example.com/"));
        assertTrue(defaultPort.matches("http://example.com/"));
        assertFalse(defaultPort.matches("https://example.com:8443/"));
    }
    @Test public void rejectsMissingMetadataUnboundedScopeAndInvalidHosts() {
        for (String rules : new String[]{"", "// @match *://*example.com/*", "// @match https://example.com:99999/*",
                "// @match https://example.com:abc/*", "// @match https://example.com:/*",
                "// @match *://*.[::1]/*", "// @match invalid", "// @match https://user@example.com/*"}) {
            assertThrows(rules, IllegalArgumentException.class, () -> parse(rules));
        }
        assertThrows(IllegalArgumentException.class, () -> UserScript.parse("alert(1)"));
        assertThrows(IllegalArgumentException.class, () -> UserScript.parse("// ==UserScript==\n// @name X"));
    }
    @Test public void enforcesUtf8SizeLimit() {
        assertThrows(IllegalArgumentException.class, () -> parse("// @match *://*/*\n// " + "中".repeat(UserScript.MAX_BYTES / 3)));
    }
    @Test public void sameDocumentRequiresExactOrigin() {
        assertTrue(RemoteUrls.sameOrigin("https://EXAMPLE.com/a", "https://example.com:443/b?q=1#x"));
        assertTrue(RemoteUrls.sameOrigin("http://localhost:8767/a", "http://localhost:8767/b"));
        for (String url : new String[]{"http://example.com/a", "https://example.com:444/a", "https://evil.example.com/", "https://user@example.com/", "about:blank"}) {
            assertFalse(url, RemoteUrls.sameOrigin("https://example.com/a", url));
        }
    }
    @Test public void exposesDeclaredMetadataAndResources() {
        UserScript script = parse("// @match *://*/*\n// @grant window.onurlchange\n// @author Author\n// @resource css https://example.com/a.css\n// @exclude-match https://example.com/private*\n// @noframes\n// @inject-into content\n// @require data:,void%200;\n// @connect api.test\n// @tag example\n// @tag tools\n// @homepageURL https://example.com/home\n// @supportURL https://example.com/support");
        assertTrue(script.limitations.isEmpty());
        java.util.Map<String, Object> info = script.info();
        assertEquals(java.util.List.of("window.onurlchange"), info.get("grant"));
        assertFalse(info.containsKey("grants"));
        assertEquals("Author", info.get("author"));
        assertEquals(true, info.get("noframes"));
        assertEquals(java.util.List.of("https://example.com/private*"), info.get("excludeMatches"));
        for (String alias : java.util.List.of("match", "include", "exclude", "excludeMatch", "exclude-match", "tag")) {
            assertFalse(info.containsKey(alias));
        }
        assertEquals("content", info.get("injectInto"));
        assertEquals(java.util.List.of("data:,void%200;"), info.get("require"));
        assertEquals(java.util.List.of("api.test"), info.get("connect"));
        assertEquals(java.util.List.of("example", "tools"), info.get("tags"));
        assertEquals("https://example.com/home", info.get("homepageURL"));
        assertEquals("https://example.com/support", info.get("supportURL"));
        assertEquals(java.util.List.of(java.util.Map.of("name", "css", "url", "https://example.com/a.css")), info.get("resources"));
    }
    @Test(timeout = 1000) public void parsesMetadataLinesWithoutBacktrackingOnRepeatedWhitespace() {
        String spaces = "  ".repeat(25_000);
        UserScript script = parse("// @match https://example.test/*\n"
                + "//@- " + spaces + "x\ry\n"
                + "//@- " + spaces + "\u2028\n"
                + "// @author Safe");
        assertEquals("Safe", script.info().get("author"));
        assertTrue(script.values("-").isEmpty());
    }
    @Test public void parsesMetadataKeysLocalesAndWhitespaceEdges() {
        UserScript script = parse("\t //\t @match \t https://example.test/* \t\n"
                + "  //  @noframes   \t \n"
                + "// @name:zh-Hans-CN   中文名  \n"
                + "// @\n"
                + "// @name: ignored\n"
                + "// @name:zh- ignored\n"
                + "// @name:zh--CN ignored\n"
                + "// @name:zh_CN ignored\n"
                + "// @bad!key ignored\n"
                + "// @author first\rsecond\n"
                + "// @author line\u2028sep\n"
                + "// @author ok");
        assertTrue(script.metadata.containsKey("noframes"));
        assertEquals(java.util.List.of(""), script.values("noframes"));
        assertEquals("中文名", script.displayName(java.util.Locale.forLanguageTag("zh-Hans-CN")));
        assertEquals(java.util.List.of("ok"), script.values("author"));
        assertFalse(script.metadata.containsKey("name:"));
        assertFalse(script.metadata.containsKey("name:zh-"));
        assertFalse(script.metadata.containsKey("name:zh--cn"));
        assertFalse(script.metadata.containsKey("name:zh_cn"));
        assertFalse(script.metadata.containsKey("bad!key"));
    }
}
