package io.github.chromix.script;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Map;

public final class ScriptCookieCdpDeviceTest extends AndroidTestCase {
    private final UserScript script = UserScript.parse("// ==UserScript==\n// @name Cookie CDP\n"
            + "// @match https://*.example.test/*\n// @exclude-match *://private.example.test/*\n"
            + "// @grant GM.cookie\n// ==/UserScript==");
    private JSONObject cookie(String name, String domain) throws Exception {
        return new JSONObject().put("name", name).put("value", "fixture").put("domain", domain)
                .put("path", "/").put("secure", true).put("httpOnly", false)
                .put("session", true).put("expires", -1).put("sameSite", "Lax");
    }
    public void testIncognitoRejectedBeforeResolvingTab() throws Exception {
        var task = new java.util.concurrent.FutureTask<Void>(() -> {
            var client = new ScriptCookies();
            Object contents = new Object() {
                public boolean isIncognito() { return true; }
            };
            String url = "https://www.example.test/";
            ScriptCookies.Callback unexpected = (rows, error, timedOut) -> fail("unexpected callback");
            try {
                for (String op : new String[]{"list", "set", "delete"}) {
                    try {
                        if ("list".equals(op)) {
                            client.list(contents, new ScriptCookieQuery(script, url, Map.of()), unexpected);
                        } else {
                            var mutation = new ScriptCookieMutation(op, script, url, Map.of("name", "synthetic"),
                                    ignored -> true, false);
                            client.mutate(contents, mutation, () -> fail("unexpected operation"), unexpected);
                        }
                        fail("private tab accepted");
                    } catch (IllegalStateException expected) {
                        assertTrue(expected.getMessage().contains("无痕"));
                    }
                }
            } finally { client.close(); }
            return null;
        });
        new android.os.Handler(android.os.Looper.getMainLooper()).post(task);
        task.get(5, java.util.concurrent.TimeUnit.SECONDS);
    }

    public void testPermissionMatrixForIndependentScripts() throws Exception {
        String database = "matrix-" + java.util.UUID.randomUUID() + ".db";
        String url = "https://www.example.test/";
        var query = new ScriptCookieQuery(script, url, Map.of());
        JSONArray rows = new JSONArray().put(cookie("normal", "www.example.test"))
                .put(cookie("protected", "www.example.test").put("httpOnly", true))
                .put(cookie("partitioned", "www.example.test").put("partitionKeyOpaque", true));
        try (ScriptStore store = new ScriptStore(getContext(), database)) {
            String first = store.save(null, script.source, true);
            String second = store.save(null, script.source.replace("Cookie CDP", "Control"), true);
            for (boolean global : new boolean[]{false, true}) {
                store.policy(ScriptStore.COOKIE_HTTP_ONLY, global);
                for (boolean local : new boolean[]{false, true}) {
                    store.policy(ScriptStore.cookiePermission(first), local);
                    store.policy(ScriptStore.cookiePermission(second), !local);
                    for (String id : new String[]{first, second}) {
                        var visible = ScriptCookies.select(rows, store.find(id).script, query, store.cookieHttpOnly(id));
                        boolean allowed = global && (id.equals(first) ? local : !local);
                        assertEquals(allowed ? 2 : 1, visible.length());
                        assertEquals("normal", visible.getJSONObject(0).getString("name"));
                        if (allowed) assertEquals("protected", visible.getJSONObject(1).getString("name"));
                    }
                }
            }
        } finally { getContext().deleteDatabase(database); }
    }

    public void testPermissionsPartitionAndMetadata() throws Exception {
        JSONArray input = new JSONArray().put(cookie("normal", "www.example.test"))
                .put(cookie("hidden", ".example.test").put("httpOnly", true))
                .put(cookie("partition", ".example.test").put("partitionKey", new JSONObject().put("topLevelSite", "https://example.test")))
                .put(cookie("opaque", ".example.test").put("partitionKeyOpaque", true))
                .put(cookie("expired", ".example.test").put("session", false).put("expires", 100))
                .put(cookie("other", "other.test"));
        ScriptCookieQuery query = new ScriptCookieQuery(script, "https://www.example.test/", Map.of());
        JSONArray denied = ScriptCookies.select(input, script, query, false);
        assertEquals(1, denied.length());
        JSONObject normal = denied.getJSONObject(0);
        assertEquals("normal", normal.getString("name"));
        assertTrue(normal.getBoolean("hostOnly")); assertTrue(normal.getBoolean("session"));
        assertEquals("lax", normal.getString("sameSite")); assertFalse(normal.has("expirationDate"));
        JSONArray allowed = ScriptCookies.select(input, script, query, true);
        assertEquals(2, allowed.length()); assertTrue(allowed.getJSONObject(1).getBoolean("httpOnly"));
        assertFalse(allowed.getJSONObject(1).getBoolean("hostOnly"));
    }
    public void testDomainScopeAndUnixExpiration() throws Exception {
        double expiration = System.currentTimeMillis() / 1000.0 + 3600;
        JSONArray input = new JSONArray().put(cookie("ok", ".example.test").put("session", false)
                .put("expires", expiration).put("sameSite", "None"))
                .put(cookie("excluded", "private.example.test"));
        ScriptCookieQuery query = new ScriptCookieQuery(script, "https://www.example.test/", Map.of("domain", "example.test"));
        JSONArray result = ScriptCookies.select(input, script, query, false);
        assertEquals(1, result.length());
        assertEquals(expiration, result.getJSONObject(0).getDouble("expirationDate"), 0.001);
        assertEquals("no_restriction", result.getJSONObject(0).getString("sameSite"));
    }
    public void testNetworkCookiesUseHttpOnlyWithoutGrantingScriptReadAccess() throws Exception {
        JSONArray input = new JSONArray().put(cookie("normal", "www.example.test"))
                .put(cookie("hidden", "www.example.test").put("httpOnly", true))
                .put(cookie("partition", "www.example.test").put("partitionKeyOpaque", true));
        String url = "https://www.example.test/";
        ScriptCookieQuery query = new ScriptCookieQuery(script, url, Map.of());
        assertEquals(1, ScriptCookies.select(input, script, query, false).length());
        assertEquals("normal=fixture; hidden=fixture", ScriptCookies.networkHeader(input, url, url));
        assertEquals("", ScriptCookies.networkHeader(input, url, "https://other.test/"));
        input.getJSONObject(1).put("sameSite", "None");
        assertEquals("hidden=fixture", ScriptCookies.networkHeader(input, url, "https://other.test/"));
    }
    public void testMalformedResponseAndOutputLimitsFailExplicitly() throws Exception {
        ScriptCookieQuery query = new ScriptCookieQuery(script, "https://www.example.test/", Map.of());
        JSONObject broken = cookie("broken", ".example.test"); broken.remove("httpOnly");
        try { ScriptCookies.select(new JSONArray().put(broken), script, query, false); fail(); }
        catch (org.json.JSONException expected) { }
        JSONArray input = new JSONArray();
        for (int i = 0; i < 513; i++) input.put(cookie("cookie" + i, ".example.test"));
        try { ScriptCookies.select(input, script, query, false); fail(); }
        catch (IllegalArgumentException expected) { }
    }
}
