package io.github.chromix.script;

import org.junit.Test;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class ScriptRequestCookiesTest {
    private static final String PAGE = "https://app.example.com/start";
    private static final String TARGET = "https://api.example.com/private/file";
    private static final long NOW = 1_700_000_000_000L;

    private ScriptRequestCookies.Stored cookie(String name, String domain, String path, String sameSite,
            boolean secure, boolean session, boolean partitioned, double expires) {
        return new ScriptRequestCookies.Stored(name, "value", domain, path, sameSite, secure, session, partitioned, expires);
    }

    @Test public void headersSelectDomainPathSecureExpiryAndPartitionAndKeepPathOrder() {
        List<ScriptRequestCookies.Stored> cookies = List.of(
                cookie("root", ".example.com", "/", "Lax", true, true, false, -1),
                cookie("narrow", "api.example.com", "/private", "Strict", true, true, false, -1),
                cookie("hostOnly", "example.com", "/", "Lax", false, true, false, -1),
                cookie("boundary", ".example.com", "/priv", "Lax", false, true, false, -1),
                cookie("expired", ".example.com", "/", "Lax", false, false, false, NOW / 1000.0 - 1),
                cookie("partitioned", ".example.com", "/", "None", true, true, true, -1),
                cookie("unrelated", ".other.com", "/", "None", true, true, false, -1));
        assertEquals("narrow=value; root=value", ScriptRequestCookies.header(cookies, TARGET, PAGE, NOW));
        assertEquals("", ScriptRequestCookies.header(cookies, TARGET.replace("https:", "http:"), PAGE, NOW));
    }

    @Test public void crossSiteOnlySendsSecureSameSiteNoneAndRejectsHeaderInjection() {
        List<ScriptRequestCookies.Stored> cookies = List.of(
                cookie("strict", ".example.com", "/", "Strict", true, true, false, -1),
                cookie("default", ".example.com", "/", "", true, true, false, -1),
                cookie("lax", ".example.com", "/", "Lax", true, true, false, -1),
                cookie("none", ".example.com", "/", "None", true, true, false, -1),
                cookie("insecure", ".example.com", "/", "None", false, true, false, -1),
                new ScriptRequestCookies.Stored("injected", "x\r\nX-Test: y", ".example.com", "/", "None", true, true, false, -1));
        assertEquals("none=value", ScriptRequestCookies.header(cookies, TARGET, "https://other.com/", NOW));
        assertEquals("none=value", ScriptRequestCookies.header(cookies, TARGET, "", NOW));
        assertThrows(IllegalArgumentException.class, () -> ScriptRequestCookies.header(
                java.util.Collections.nCopies(513, cookies.get(3)), TARGET, PAGE, NOW));
    }

    @Test public void siteComparisonUsesSchemeAndPublicAndPrivateSuffixes() {
        assertTrue(ScriptRequestCookies.sameSite(PAGE, TARGET));
        assertFalse(ScriptRequestCookies.sameSite(PAGE, "http://app.example.com/"));
        assertFalse(ScriptRequestCookies.sameSite("https://a.github.io/", "https://b.github.io/"));
        assertFalse(ScriptRequestCookies.sameSite("https://a.co.uk/", "https://b.co.uk/"));
        assertTrue(ScriptRequestCookies.sameSite("http://127.0.0.1:8000/", "http://127.0.0.1:9000/"));
        assertFalse(ScriptRequestCookies.sameSite("http://127.0.0.1/", "http://127.0.0.2/"));
    }

    @Test public void responsesRetainHostOnlyHttpOnlyAndDeletionSemantics() {
        List<Map<String, Object>> updates = ScriptRequestCookies.response(List.of(
                "session=secret; HttpOnly; Path=/",
                "domain=value; Domain=example.com; Secure; SameSite=None; Path=/private",
                "expired=value; Max-Age=0; Path=/"), TARGET, PAGE);
        assertEquals(3, updates.size());
        assertEquals("api.example.com", updates.get(0).get("domain"));
        assertEquals(true, updates.get(0).get("httpOnly"));
        assertEquals(false, updates.get(0).get("secure"));
        assertFalse(updates.get(0).containsKey("url"));
        assertFalse(updates.get(0).containsKey("expires"));
        assertEquals(".example.com", updates.get(1).get("domain"));
        assertEquals("None", updates.get(1).get("sameSite"));
        assertEquals(0.0, (Double) updates.get(2).get("expires"), 0);
    }

    @Test public void invalidAndPartitionedResponseCookiesAreIgnored() {
        assertTrue(ScriptRequestCookies.response(List.of(
                "a=1; Domain=other.com", "b=1; Domain=com", "c=1; SameSite=None",
                "d=1; Secure; Partitioned", "__Secure-e=1", "__Host-f=1; Secure",
                "__Host-g=1; Secure; Path=/; Domain=api.example.com",
                "__Http-h=1; Secure", "__Host-Http-i=1; Secure; Path=/"), TARGET, PAGE).isEmpty());
        assertEquals(1, ScriptRequestCookies.response(List.of("__Host-ok=1; Secure; Path=/"), TARGET, PAGE).size());
        assertEquals(1, ScriptRequestCookies.response(List.of("__Host-Http-ok=1; Secure; HttpOnly; Path=/"), TARGET, PAGE).size());
        assertTrue(ScriptRequestCookies.response(List.of("a=1; Secure"), "http://api.example.com/", "http://api.example.com/").isEmpty());
    }

    @Test public void crossSiteResponsesRequireNoneAndSecure() {
        List<Map<String, Object>> updates = ScriptRequestCookies.response(List.of(
                "a=1", "b=1; SameSite=Lax", "c=1; SameSite=Strict; Secure",
                "d=1; SameSite=None; Secure"), TARGET, "https://other.com/");
        assertEquals(1, updates.size()); assertEquals("d", updates.get(0).get("name"));
    }

    @Test public void insecureResponsesCannotShadowSecureCookiesAcrossDomainsAndPaths() {
        Map<String, Object> update = Map.of("name", "sid", "domain", ".example.com", "path", "/login/deeper");
        assertTrue(ScriptRequestCookies.shadowsSecure(update, "sid", "accounts.example.com", "/login"));
        assertTrue(ScriptRequestCookies.shadowsSecure(update, "sid", ".example.com", "/"));
        assertFalse(ScriptRequestCookies.shadowsSecure(update, "other", ".example.com", "/"));
        assertFalse(ScriptRequestCookies.shadowsSecure(update, "sid", ".other.com", "/"));
        assertFalse(ScriptRequestCookies.shadowsSecure(update, "sid", ".example.com", "/login/deeper/child"));
    }

    @Test public void cookieTimeoutClassificationUsesStructuredExceptionsInsteadOfChineseText() {
        assertTrue(ScriptCookies.isTimeoutFailure(new java.net.SocketTimeoutException("read timed out")));
        assertTrue(ScriptCookies.isTimeoutFailure(new java.util.concurrent.ExecutionException(
                new java.util.concurrent.TimeoutException("wait timed out"))));
        assertFalse(ScriptCookies.isTimeoutFailure(new java.io.IOException("操作超时（非真实超时异常）")));
        assertFalse(ScriptCookies.isTimeoutFailure(null));

        assertTrue(ScriptNetworkCookies.wrapFailure("request timed out", true) instanceof java.net.SocketTimeoutException);
        java.io.IOException nonTimeout = ScriptNetworkCookies.wrapFailure("操作超时文案但非超时状态", false);
        assertFalse(nonTimeout instanceof java.net.SocketTimeoutException);
    }
}
