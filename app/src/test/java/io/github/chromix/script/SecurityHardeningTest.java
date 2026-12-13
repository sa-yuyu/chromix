package io.github.chromix.script;



import io.github.chromix.adblock.AdBlockConfig;
import io.github.chromix.adblock.AdBlockRequestAction;
import io.github.chromix.adblock.AdBlockDecision;
import io.github.chromix.core.SafeNetworkDns;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public final class SecurityHardeningTest {
    @Test public void safeDnsAcceptsIpv4FakeIpPool() throws Exception {
        List<InetAddress> pool = List.of(InetAddress.getByName("198.18.0.1"), InetAddress.getByName("198.19.255.254"));
        for (boolean allowDirect : List.of(false, true)) {
            assertEquals(pool, SafeNetworkDns.filterAddresses("filters.example", pool, allowDirect));
            assertThrows(UnknownHostException.class, () -> SafeNetworkDns.filterAddresses(
                    "filters.example", List.of(pool.get(0), InetAddress.getByName("127.0.0.1")), allowDirect));
        }
    }

    @Test public void safeDnsBlocksPrivateLoopbackMetadataAndRebinding() throws Exception {
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        InetAddress rfc1918 = InetAddress.getByName("192.168.1.1");
        InetAddress tenNet = InetAddress.getByName("10.0.0.1");
        InetAddress metadata = InetAddress.getByName("169.254.169.254");
        InetAddress cgnat = InetAddress.getByName("100.64.0.1");
        InetAddress ula = InetAddress.getByName("fd00::1");
        InetAddress mappedV4 = InetAddress.getByAddress("mapped", new byte[]{
                0, 0, 0, 0, 0, 0, 0, 0, 0, 0, (byte) 0xff, (byte) 0xff, 127, 0, 0, 1});
        InetAddress pub = InetAddress.getByName("93.184.216.34");

        for (InetAddress bad : List.of(loopback, rfc1918, tenNet, metadata, cgnat, ula, mappedV4)) {
            assertTrue(bad.toString(), SafeNetworkDns.isBlockedAddress(bad));
            assertThrows(UnknownHostException.class,
                    () -> SafeNetworkDns.filterAddresses("evil.example", List.of(bad), false));
            assertThrows(UnknownHostException.class,
                    () -> SafeNetworkDns.filterAddresses("evil.example", List.of(bad), true));
        }

        // Direct loopback/IP literal allowed ONLY under NO_DNS_REBINDING
        assertThrows(UnknownHostException.class,
                () -> SafeNetworkDns.filterAddresses("127.0.0.1", List.of(loopback), false));
        assertEquals(List.of(loopback),
                SafeNetworkDns.filterAddresses("127.0.0.1", List.of(loopback), true));
        assertEquals(List.of(pub),
                SafeNetworkDns.filterAddresses("example.com", List.of(pub), false));
    }

    @Test public void scriptNetworkBlocksConnectStarToLoopbackLanAndCrossPortSameHost() {
        UserScript wild = UserScript.parse("// ==UserScript==\n// @name x\n// @match https://site.test/*\n// @connect *\n// ==/UserScript==\nvoid 0;");
        assertTrue(ScriptNetwork.allowed(wild, "https://site.test/", "https://api.example.com/v1"));
        assertFalse(ScriptNetwork.allowed(wild, "https://site.test/", "http://127.0.0.1:8081/api"));
        assertFalse(ScriptNetwork.allowed(wild, "https://site.test/", "http://localhost:8081/health"));
        assertFalse(ScriptNetwork.allowed(wild, "https://site.test/", "http://192.168.1.1/"));
        assertFalse(ScriptNetwork.allowed(wild, "https://site.test/", "http://169.254.169.254/latest/meta-data/"));

        // Explicit literal host allowed
        UserScript local = UserScript.parse("// ==UserScript==\n// @name x\n// @match http://127.0.0.1/*\n// @connect 192.168.1.1\n// ==/UserScript==\nvoid 0;");
        assertTrue(ScriptNetwork.allowed(local, "http://127.0.0.1:8080/a", "http://127.0.0.1:8080/b"));
        assertFalse(ScriptNetwork.allowed(local, "http://127.0.0.1:8080/a", "http://127.0.0.1:8081/api"));
        assertTrue(ScriptNetwork.allowed(local, "http://127.0.0.1:8080/a", "http://192.168.1.1/"));
    }

    @Test public void cookieMutationEnforcesScopePrefixesAndHttpOnlyProtections() throws Exception {
        UserScript scoped = UserScript.parse("// ==UserScript==\n// @name ck\n// @match https://sub.example.com/public/*\n// ==/UserScript==\nvoid 0;");
        // Parent domain escape blocked
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(
                "set", scoped, "https://sub.example.com/public/a",
                Map.of("name", "a", "value", "1", "domain", "example.com", "path", "/public/"),
                url -> true, false));
        // Broader path escape blocked
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(
                "set", scoped, "https://sub.example.com/public/a",
                Map.of("name", "a", "value", "1", "path", "/"),
                url -> true, false));
        // Valid scoped cookie succeeds
        ScriptCookieMutation ok = new ScriptCookieMutation(
                "set", scoped, "https://sub.example.com/public/a",
                Map.of("name", "a", "value", "1", "path", "/public/x"),
                url -> true, false);
        assertEquals("sub.example.com", ok.parameters.get("domain"));

        // Http scheme cannot set Secure, and SameSite=None requires Secure, and __Host- requires no domain + path=/
        UserScript httpScript = UserScript.parse("// ==UserScript==\n// @name ck\n// @match *://example.com/*\n// ==/UserScript==\nvoid 0;");
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(
                "set", httpScript, "http://example.com/",
                Map.of("name", "a", "value", "1", "secure", true),
                url -> true, false));
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(
                "set", httpScript, "https://example.com/",
                Map.of("name", "a", "value", "1", "secure", false, "sameSite", "no_restriction"),
                url -> true, false));
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(
                "set", httpScript, "https://example.com/",
                Map.of("name", "__Host-sid", "value", "1", "domain", "example.com", "path", "/"),
                url -> true, false));
        assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(
                "set", httpScript, "https://example.com/",
                Map.of("name", "__Http-sid", "value", "1", "httpOnly", false),
                url -> true, true));

        // deletionTargets skips httpOnly when allowHttpOnly=false and skips parent-domain/out-of-scope cookies
        ScriptCookieMutation del = new ScriptCookieMutation("delete", scoped, "https://sub.example.com/public/a",
                Map.of("name", "sid"), url -> true, false);
        JSONArray cookies = new JSONArray()
                .put(new JSONObject().put("name", "sid").put("domain", "sub.example.com").put("path", "/public/").put("secure", true).put("httpOnly", true).put("session", true).put("expires", 0))
                .put(new JSONObject().put("name", "sid").put("domain", ".example.com").put("path", "/public/").put("secure", true).put("httpOnly", false).put("session", true).put("expires", 0))
                .put(new JSONObject().put("name", "sid").put("domain", "sub.example.com").put("path", "/public").put("secure", true).put("httpOnly", false).put("session", true).put("expires", 0))
                .put(new JSONObject().put("name", "sid").put("domain", "sub.example.com").put("path", "/public/").put("secure", true).put("httpOnly", false).put("session", true).put("expires", 0));
        JSONArray targets = ScriptCookies.deletionTargets(cookies, del, scoped, url -> true, false);
        assertEquals(1, targets.length());
        assertEquals("sub.example.com", targets.getJSONObject(0).getString("domain"));
        assertEquals("/public/", targets.getJSONObject(0).getString("path"));
        assertFalse(targets.getJSONObject(0).getBoolean("httpOnly"));
    }

    @Test(timeout = 2000) public void userScriptMatchGlobsAvoidBacktrackingReDoS() {
        String evil = "https://example.test/" + "a*".repeat(30) + "z";
        UserScript script = UserScript.parse("// ==UserScript==\n// @name fast\n// @match " + evil + "\n// ==/UserScript==\nvoid 0;");
        assertFalse(script.matches("https://example.test/" + "a".repeat(200) + "!"));
        ScriptExclusions excl = new ScriptExclusions(List.of(evil));
        assertFalse(excl.matches("https://example.test/" + "a".repeat(200) + "!"));
    }

    @Test public void scriptValuesEnforcesQuotasAndAdBlockRequestActionHardensResponseHeaders() throws Exception {
        JSONObject tooManyKeys = new JSONObject();
        for (int i = 0; i <= ScriptValues.MAX_KEYS; i++) tooManyKeys.put("k" + i, "{\"value\":1}");
        assertThrows(IllegalArgumentException.class, () -> ScriptValues.validate(tooManyKeys));

        // AdBlockConfig retains http:// support while dropping unknown extra keys and enforcing uBO HTTPS-only trust
        JSONObject cfg = AdBlockConfig.defaults().toJson()
                .put("extraKey", "ignored")
                .put("subscriptions", new JSONArray()
                        .put(new JSONObject().put("url", "http://filters.example/list.txt").put("title", "HTTP").put("enabled", true).put("evil", 1))
                        .put(new JSONObject().put("url", "https://filters.example/trusted.txt").put("title", "HTTPS").put("enabled", true).put("trusted", true)));
        AdBlockConfig parsed = AdBlockConfig.parse(cfg);
        JSONObject out = parsed.toJson();
        assertFalse(out.has("extraKey"));
        assertFalse(out.getJSONArray("subscriptions").getJSONObject(0).has("evil"));
        assertFalse(out.getJSONArray("subscriptions").getJSONObject(0).has("trusted"));
        assertTrue(out.getJSONArray("subscriptions").getJSONObject(1).getBoolean("trusted"));
        assertThrows(IllegalArgumentException.class, () -> AdBlockConfig.parse(AdBlockConfig.defaults().toJson()
                .put("subscriptions", new JSONArray().put(new JSONObject()
                        .put("url", "http://filters.example/list.txt").put("title", "BadTrust").put("enabled", true).put("trusted", true)))));

        // AdBlockRequestAction strips control chars and refuses removal of CSP
        JSONArray orig = new JSONArray()
                .put(new JSONObject().put("name", "Content-Security-Policy").put("value", "default-src 'self'"))
                .put(new JSONObject().put("name", "Location").put("value", "https://ad.test/"));
        JSONObject mods = new JSONObject()
                .put("removeHeaders", new JSONArray().put("content-security-policy").put("location"))
                .put("csp", new JSONArray().put("default-src 'none'\r\nX-Injected: 1"));
        AdBlockRequestAction action = AdBlockRequestAction.responseModify("req-1", orig,
                AdBlockDecision.from(new JSONObject().put("action", "allow").put("responseModifiers", mods)));
        String headersStr = action.params.getJSONArray("responseHeaders").toString();
        assertTrue(headersStr.contains("default-src 'self'"));
        assertFalse(headersStr.contains("https://ad.test/"));
        assertFalse(headersStr.contains("X-Injected"));

        AdBlockRequestAction blocked = AdBlockRequestAction.strictBlock("req-2", "https://ads.test/", "https://ads.test/?bypass=1",
                AdBlockDecision.from(new JSONObject().put("action", "block")));
        String blockHeaders = blocked.params.getJSONArray("responseHeaders").toString();
        assertTrue(blockHeaders.contains("Referrer-Policy"));
        assertTrue(blockHeaders.contains("Cross-Origin-Opener-Policy"));
    }

    @Test public void backupRestoreStripsHttpOnlyCookiePermissions() throws Exception {
        String source = "// ==UserScript==\n// @name demo\n// @match https://example.com/*\n// @grant GM_cookie\n// ==/UserScript==\nvoid 0;";
        String sid = java.util.UUID.randomUUID().toString();
        JSONObject userscripts = new JSONObject()
                .put("format", "chrome-userscripts")
                .put("version", 1)
                .put("scripts", new JSONArray().put(new JSONObject()
                        .put("id", sid)
                        .put("source", source)
                        .put("enabled", true)))
                .put("policies", new JSONObject()
                        .put("global", true)
                        .put(ScriptStore.COOKIE_HTTP_ONLY, true)
                        .put(ScriptStore.cookiePermission(sid), true));
        JSONObject adblockCfg = AdBlockConfig.defaults().toJson()
                .put("subscriptions", new JSONArray().put(new JSONObject()
                        .put("url", "https://filters.example/list.txt").put("title", "Trusted").put("enabled", true).put("trusted", true)));
        String backupJson = new JSONObject()
                .put("format", "chrome-enhancements")
                .put("version", 2)
                .put("userscripts", userscripts)
                .put("adblock", adblockCfg)
                .toString();
        ScriptStore.BackupPreview preview = ScriptStore.previewBackup(backupJson);
        assertEquals(1, preview.scriptCount);
        assertEquals(2, preview.strippedHttpOnlyPermissions);
        assertEquals(1, preview.strippedTrustedSubscriptions);
        assertTrue(preview.strippedSecurityNote().contains("HttpOnly"));
        assertTrue(preview.strippedSecurityNote().contains("受信任"));
    }

    @Test public void legacyAdBlockBackupIgnoresBuiltinTrustedPresetsWithoutFalsePositive() throws Exception {
        JSONObject userscripts = new JSONObject()
                .put("format", "chrome-userscripts")
                .put("version", 1)
                .put("scripts", new JSONArray())
                .put("policies", new JSONObject());
        JSONObject legacyOnlyPresets = AdBlockConfig.defaults().toJson();
        String onlyPresetsBackup = new JSONObject()
                .put("format", "chrome-enhancements")
                .put("version", 2)
                .put("userscripts", userscripts)
                .put("adblock", legacyOnlyPresets)
                .toString();
        ScriptStore.BackupPreview cleanPreview = ScriptStore.previewBackup(onlyPresetsBackup);
        assertEquals(0, cleanPreview.subscriptionCount);
        assertEquals(0, cleanPreview.strippedTrustedSubscriptions);
        assertEquals("", cleanPreview.strippedSecurityNote());

        JSONObject legacyWithCustomTrusted = new JSONObject(legacyOnlyPresets.toString());
        legacyWithCustomTrusted.getJSONArray("subscriptions").put(new JSONObject()
                .put("url", "https://filters.example/custom.txt")
                .put("title", "Custom")
                .put("enabled", true)
                .put("trusted", true));
        String customTrustedBackup = new JSONObject()
                .put("format", "chrome-enhancements")
                .put("version", 2)
                .put("userscripts", userscripts)
                .put("adblock", legacyWithCustomTrusted)
                .toString();
        ScriptStore.BackupPreview flaggedPreview = ScriptStore.previewBackup(customTrustedBackup);
        assertEquals(1, flaggedPreview.subscriptionCount);
        assertEquals(1, flaggedPreview.strippedTrustedSubscriptions);
        assertTrue(flaggedPreview.strippedSecurityNote().contains("受信任"));
    }
}
