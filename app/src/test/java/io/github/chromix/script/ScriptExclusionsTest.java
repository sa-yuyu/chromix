package io.github.chromix.script;

import org.junit.Test;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class ScriptExclusionsTest {
    @Test public void tldExclusionsRetainSubdomainPathAndPortConstraints() {
        var exclusions = new ScriptExclusions(List.of("*://*.sample.tld:444/private*"));
        assertTrue(exclusions.matches("https://sample.co.uk:444/private"));
        assertTrue(exclusions.matches("https://sub.sample.github.io:444/private"));
        assertFalse(exclusions.matches("https://sample.other.com:444/private"));
        assertFalse(exclusions.matches("https://sample.co.uk/private"));
        assertFalse(exclusions.matches("https://sample.co.uk:444/public"));
    }

    @Test public void regexRulesPreserveTextMatchFragmentsAndConstrainCookieQueries() {
        String expression = "/^https?:\\/\\/(?:[^/]+\\.)?example\\.com\\/private(?:[/?#]|$)/";
        ScriptExclusions exclusions = new ScriptExclusions(List.of(" " + expression + " ", expression, "/#blocked$/"));
        assertEquals(List.of(expression, "/#blocked$/"), exclusions.rules);
        assertTrue(exclusions.matches("https://example.com/PRIVATE/data"));
        assertTrue(exclusions.matches("https://other.test/a#BLOCKED"));
        assertFalse(exclusions.matches("https://example.com/public"));
        assertFalse(exclusions.matches("https://example.com.evil/private"));
        assertEquals("/(?=a)/", ScriptExclusions.normalize("/(?=a)/"));
        assertTrue(new ScriptExclusions(List.of("/(?=a)/")).matches("https://example.com/a"));
        assertFalse(new ScriptExclusions(List.of("/(?=a)/")).matches("https://x.test/z"));
        assertThrows(IllegalArgumentException.class, () -> ScriptExclusions.normalize("/(?i)a/"));
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Cookies\n// @include /^https:\\/\\/example\\.com\\//\n// ==/UserScript==");
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieQuery(script, "https://example.com/",
                Map.of("url", "/private/data"), address -> !exclusions.matches(address)));
        ScriptCookieQuery query = new ScriptCookieQuery(script, "https://example.com/", Map.of("domain", "example.com"),
                address -> !exclusions.matches(address));
        assertFalse(query.includes(script, "a", ".example.com", "/private/data", false, false, -1, true, false, false, 0));
        assertTrue(query.includes(script, "a", ".example.com", "/public", false, false, -1, true, false, false, 0));
    }
    @Test public void hostAndSubdomainShortcutsHaveDifferentScopes() {
        ScriptExclusions host = new ScriptExclusions(List.of("*://www.example.com/*"));
        ScriptExclusions group = new ScriptExclusions(List.of("*://*.example.com/*"));
        assertTrue(host.matches("http://www.example.com:8888/path"));
        assertFalse(host.matches("https://example.com/path"));
        for (String site : List.of("example.com", "www.example.com", "deep.sub.example.com")) {
            assertTrue(group.matches("https://" + site + "/"));
        }
        assertFalse(group.matches("https://evil-example.com/"));
        assertFalse(group.matches("https://example.com.evil.test/"));
        assertFalse(group.matches("file:///example.com/a"));
    }

    @Test public void pathsQueriesFragmentsAndLiteralPunctuation() {
        ScriptExclusions rules = new ScriptExclusions(List.of("https://example.com/news/*", "*://example.com/a.b?x=1*"));
        assertTrue(rules.matches("https://example.com/news/article?q=2#part"));
        assertFalse(rules.matches("http://example.com/news/article"));
        assertFalse(rules.matches("https://example.com/newsletter/"));
        assertTrue(rules.matches("http://example.com/a.b?x=12#part"));
        assertFalse(rules.matches("http://example.com/axb?x=1"));
        assertFalse(rules.matches("http://example.com/a.b?y=1"));
        assertEquals("https://example.com/news/123?q=1*", ScriptExclusions.defaultRule("https://example.com/news/123?q=1#part"));
        assertEquals("https://example.com/?q=1*", ScriptExclusions.defaultRule("https://example.com?q=1#part"));
    }

    @Test public void explicitPortsAndIpv6RemainUsableOnLocalPages() {
        ScriptExclusions rules = new ScriptExclusions(List.of(ScriptExclusions.defaultRule("http://127.0.0.1:8767/gm.html#x"),
                "https://example.com:443/*", "*://[::1]:8767/*"));
        assertTrue(rules.matches("http://127.0.0.1:8767/gm.html"));
        assertFalse(rules.matches("http://127.0.0.1:8768/gm.html"));
        assertTrue(rules.matches("https://example.com/"));
        assertFalse(rules.matches("https://example.com:444/"));
        assertTrue(rules.matches("http://[::1]:8767/a"));
        assertFalse(rules.matches("http://[::1]:8768/a"));
        assertTrue(new ScriptExclusions(List.of("*://[::1]/*")).matches("https://[::1]:444/a"));
    }

    @Test public void normalizationDeduplicatesWithoutChangingPathCase() {
        ScriptExclusions rules = new ScriptExclusions(List.of(" HTTPS://EXAMPLE.COM:*/Path* ", "https://example.com/Path*"));
        assertEquals(List.of("https://example.com/Path*"), rules.rules);
        assertTrue(rules.matches("https://example.com/Path"));
        assertFalse(rules.matches("https://example.com/path"));
        String unicode = ScriptExclusions.normalize("*://例子.com/路径/*");
        assertEquals("*://xn--fsqu00a.com/%E8%B7%AF%E5%BE%84/*", unicode);
        assertTrue(new ScriptExclusions(List.of(unicode)).matches("http://xn--fsqu00a.com/%E8%B7%AF%E5%BE%84/a"));
    }

    @Test public void rejectsMalformedRulesAndBoundsStorage() {
        for (String rule : List.of("", "example.com", "https://user@example.com/*", "https://*example.com/*",
                "*://*.127.0.0.1/*", "*://example.com:65536/*", "*://example.com:/a", "*://example.com/a#frag",
                "file:///*", "*://example.com/a b", "*://example.com/%zz", "*://example.com/*\n*://other.test/*")) {
            assertThrows(rule, IllegalArgumentException.class, () -> ScriptExclusions.normalize(rule));
        }
        assertThrows(IllegalArgumentException.class, () -> new ScriptExclusions(java.util.Collections.nCopies(257, "*://*/*")));
        assertThrows(IllegalArgumentException.class, () -> ScriptExclusions.normalize("*://example.com/" + "x".repeat(8192)));
    }

    @Test public void publicSuffixesIncludePrivateDomainsWildcardsAndExceptions() {
        assertEquals("example.co.uk", ScriptDomains.registrable("a.b.example.co.uk"));
        assertEquals("user.github.io", ScriptDomains.registrable("www.user.github.io"));
        assertEquals("example.com", ScriptDomains.registrable("WWW.EXAMPLE.COM."));
        assertEquals("city.kawasaki.jp", ScriptDomains.registrable("www.city.kawasaki.jp"));
        assertEquals("a.b.kawasaki.jp", ScriptDomains.registrable("a.b.kawasaki.jp"));
        assertEquals("www.ck", ScriptDomains.registrable("a.www.ck"));
        for (String host : List.of("co.uk", "github.io", "localhost", "127.0.0.1", "[::1]", "b.kawasaki.jp")) {
            assertEquals(host, "", ScriptDomains.registrable(host));
        }
    }

    @Test public void cookieQueriesCannotBypassCustomExclusions() {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Cookies\n// @match *://*.example.com/*\n// ==/UserScript==");
        ScriptExclusions rules = new ScriptExclusions(List.of("*://example.com/private/*", "*://blocked.example.com/*"));
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieQuery(script, "https://example.com/",
                Map.of("url", "/private/data"), address -> !rules.matches(address)));
        ScriptCookieQuery query = new ScriptCookieQuery(script, "https://example.com/", Map.of("domain", "example.com"),
                address -> !rules.matches(address));
        assertFalse(query.includes(script, "a", ".example.com", "/private/data", false, false, -1, true, false, false, 0));
        assertFalse(query.includes(script, "a", ".blocked.example.com", "/", false, false, -1, true, false, false, 0));
        assertTrue(query.includes(script, "a", ".example.com", "/public", false, false, -1, true, false, false, 0));
    }
}
