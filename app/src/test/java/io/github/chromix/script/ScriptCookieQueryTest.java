package io.github.chromix.script;

import org.junit.Test;
import java.util.Map;
import static org.junit.Assert.*;

public class ScriptCookieQueryTest {
    private final UserScript script = UserScript.parse("// ==UserScript==\n// @name cookie\n"
            + "// @match https://*.example.test/*\n// @exclude-match *://private.example.test/*\n"
            + "// @exclude-match *://*/private/*\n// @grant GM_cookie\n// @grant GM.cookie\n// ==/UserScript==\n");
    private ScriptCookieQuery query(Map<String, Object> fields) {
        return new ScriptCookieQuery(script, "https://www.example.test/area/page", fields);
    }
    private boolean includes(ScriptCookieQuery q, String domain, String path, boolean secure, boolean httpOnly, boolean allowed) {
        return q.includes(script, "test", domain, path, secure, httpOnly, -1, true, false, allowed, System.currentTimeMillis());
    }
    @Test public void currentStoreIsAnAliasAndOtherStoresCannotBeSelected() {
        for (String method : java.util.List.of("list", "set", "delete")) {
            java.util.function.Consumer<Object> validate = store -> {
                Map<String, Object> fields = Map.of("storeId", store, "name", "fixture");
                if (method.equals("list")) query(fields);
                else {
                    var mutation = new ScriptCookieMutation(method, script, "https://www.example.test/area/page",
                            fields, ignored -> true, false);
                    assertFalse(mutation.parameters.containsKey("storeId"));
                }
            };
            validate.accept("0");
            for (Object bad : java.util.List.of("1", "", 0, false)) {
                assertThrows(IllegalArgumentException.class, () -> validate.accept(bad));
            }
        }
    }
    @Test public void hostOnlyDomainAndPathBoundaries() {
        ScriptCookieQuery q = query(Map.of());
        assertTrue(includes(q, ".example.test", "/", false, false, false));
        assertTrue(includes(q, "www.example.test", "/area", true, false, false));
        assertFalse(includes(q, "example.test", "/", false, false, false));
        assertFalse(includes(q, ".evil-example.test", "/", false, false, false));
        assertFalse(includes(q, "www.example.test", "/are", false, false, false));
        assertFalse(includes(q, "www.example.test", "/area/page/child", false, false, false));
    }
    @Test public void permissionsPartitionAndExpirationNeverLeak() {
        ScriptCookieQuery q = query(Map.of());
        assertFalse(includes(q, ".example.test", "/", true, true, false));
        assertTrue(includes(q, ".example.test", "/", true, true, true));
        assertFalse(q.includes(script, "test", ".example.test", "/", true, false, -1, true, true, true, 0));
        assertFalse(q.includes(script, "test", ".example.test", "/", true, false, 0, false, false, true, 1000));
        assertTrue(q.includes(script, "test", ".example.test", "/", true, false, 2, false, false, true, 1000));
    }
    @Test public void rejectUnsupportedFiltersAndOutOfScopeUrls() {
        for (Map<String, Object> fields : java.util.List.of(Map.<String, Object>of("partitionKey", Map.of()),
                Map.<String, Object>of("storeId", "1"), Map.<String, Object>of("secure", "true"),
                Map.<String, Object>of("url", "https://private.example.test/"),
                Map.<String, Object>of("url", "https://www.example.test/private/data"),
                Map.<String, Object>of("url", "https://example.test.evil/"),
                Map.<String, Object>of("url", "file:///data/x"), Map.<String, Object>of("domain", "example.test/evil"),
                Map.<String, Object>of("domain", "user@example.test"))) {
            try { query(fields); fail(fields.toString()); } catch (IllegalArgumentException expected) { }
        }
        assertTrue(script.limitations.isEmpty());
    }
    @Test public void domainQueriesRespectExcludedSubdomainsAndPaths() {
        ScriptCookieQuery q = query(Map.of("domain", ".example.test"));
        assertTrue(includes(q, "www.example.test", "/any", false, false, false));
        assertFalse(includes(q, "private.example.test", "/", false, false, false));
        assertFalse(includes(q, "www.example.test", "/private/", false, false, false));
        assertFalse(includes(q, "example.test.evil", "/", false, false, false));
        assertFalse(includes(query(Map.of("name", "other")), "www.example.test", "/", false, false, false));
        assertFalse(includes(query(Map.of("session", false)), "www.example.test", "/", false, false, false));
        assertFalse(includes(query(Map.of("secure", true)), "www.example.test", "/", false, false, false));
    }
    @Test public void httpCannotReadSecureCookies() {
        UserScript http = UserScript.parse(script.source.replace("https://*.example", "*://*.example"));
        ScriptCookieQuery q = new ScriptCookieQuery(http, "http://www.example.test/", Map.of());
        assertFalse(includes(q, ".example.test", "/", true, false, false));
        assertTrue(includes(q, ".example.test", "/", false, false, false));
    }

    @org.junit.Test public void protectedWriteRespectsScopeAndTransport() throws Exception {
        var row = new org.json.JSONObject().put("name", "example").put("domain", "example.org")
                .put("path", "/path").put("secure", true).put("httpOnly", true).put("session", true);
        var rows = new org.json.JSONArray().put(row);
        java.util.Map<String,Object> update = new java.util.HashMap<>();
        update.put("name", "example"); update.put("domain", "example.org"); update.put("path", "/path");
        org.junit.Assert.assertTrue(ScriptCookies.protectedWrite(rows, update, false, true));
        org.junit.Assert.assertFalse(ScriptCookies.protectedWrite(rows, update, false, false));
        update.put("path", "/path/child");
        org.junit.Assert.assertFalse(ScriptCookies.protectedWrite(rows, update, false, true));
        org.junit.Assert.assertTrue(ScriptCookies.protectedWrite(rows, update, true, false));
        row.put("partitionKeyOpaque", true);
        org.junit.Assert.assertFalse(ScriptCookies.protectedWrite(rows, update, true, true));
    }

    @Test public void oversizedCookieReadReturnsErrorReplyInsteadOfThrowing() throws Exception {
        ScriptCookieQuery q = query(Map.of());
        org.json.JSONArray tooMany = new org.json.JSONArray();
        for (int i = 0; i < 513; i++) {
            tooMany.put(new org.json.JSONObject().put("name", "c" + i).put("value", "v")
                    .put("domain", "www.example.test").put("path", "/").put("secure", true)
                    .put("httpOnly", false).put("session", true).put("expires", -1));
        }
        org.json.JSONObject reply = ScriptEngine.selectCookieReply("req-1", tooMany, script, q, false);
        assertEquals("req-1", reply.getString("id"));
        assertFalse(reply.has("result"));
        assertTrue(reply.getString("error").contains("Cookie"));

        org.json.JSONArray oversized = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "big").put("value", "x".repeat(130 * 1024))
                        .put("domain", "www.example.test").put("path", "/").put("secure", true)
                        .put("httpOnly", false).put("session", true).put("expires", -1));
        org.json.JSONObject bigReply = ScriptEngine.selectCookieReply("req-2", oversized, script, q, false);
        assertEquals("req-2", bigReply.getString("id"));
        assertFalse(bigReply.has("result"));
        assertTrue(bigReply.getString("error").contains("Cookie"));

        org.json.JSONArray ok = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "small").put("value", "1")
                        .put("domain", "www.example.test").put("path", "/").put("secure", true)
                        .put("httpOnly", false).put("session", true).put("expires", -1));
        org.json.JSONObject okReply = ScriptEngine.selectCookieReply("req-3", ok, script, q, false);
        assertEquals("req-3", okReply.getString("id"));
        assertFalse(okReply.has("error"));
        assertEquals(1, okReply.getJSONArray("result").length());
    }

    @Test public void incognitoStoreIdMatchesProfileAndSelectEmitsMatchingStore() throws Exception {
        assertEquals("0", ScriptCookieQuery.storeId(false));
        assertEquals("1", ScriptCookieQuery.storeId(true));
        for (String method : java.util.List.of("list", "set", "delete")) {
            for (boolean incognito : new boolean[]{false, true}) {
                String expected = incognito ? "1" : "0";
                String crossProfile = incognito ? "0" : "1";
                Map<String, Object> allowed = Map.of("storeId", expected, "name", "fixture");
                Map<String, Object> omitted = Map.of("name", "fixture");
                Map<String, Object> rejected = Map.of("storeId", crossProfile, "name", "fixture");
                if ("list".equals(method)) {
                    assertEquals(incognito, new ScriptCookieQuery(script, "https://www.example.test/page",
                            allowed, ignored -> true, incognito).incognito);
                    assertEquals(incognito, new ScriptCookieQuery(script, "https://www.example.test/page",
                            omitted, ignored -> true, incognito).incognito);
                    assertThrows(IllegalArgumentException.class, () -> new ScriptCookieQuery(script,
                            "https://www.example.test/page", rejected, ignored -> true, incognito));
                } else {
                    var okMutation = new ScriptCookieMutation(method, script, "https://www.example.test/page",
                            allowed, ignored -> true, false, incognito);
                    assertFalse(okMutation.parameters.containsKey("storeId"));
                    new ScriptCookieMutation(method, script, "https://www.example.test/page",
                            omitted, ignored -> true, false, incognito);
                    assertThrows(IllegalArgumentException.class, () -> new ScriptCookieMutation(method, script,
                            "https://www.example.test/page", rejected, ignored -> true, false, incognito));
                }
            }
        }
        var raw = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "tok").put("value", "v")
                        .put("domain", "www.example.test").put("path", "/").put("secure", true)
                        .put("httpOnly", false).put("session", true).put("expires", -1));
        var regularQuery = new ScriptCookieQuery(script, "https://www.example.test/", Map.of(), ignored -> true, false);
        var incognitoQuery = new ScriptCookieQuery(script, "https://www.example.test/", Map.of(), ignored -> true, true);
        assertEquals("0", ScriptCookies.select(raw, script, regularQuery, false).getJSONObject(0).getString("storeId"));
        assertEquals("0", ScriptCookies.select(raw, script, regularQuery, false, false).getJSONObject(0).getString("storeId"));
        assertEquals("1", ScriptCookies.select(raw, script, incognitoQuery, false, true).getJSONObject(0).getString("storeId"));
        assertEquals("0", ScriptEngine.selectCookieReply("r-0", raw, script, regularQuery, false, false)
                .getJSONArray("result").getJSONObject(0).getString("storeId"));
        assertEquals("1", ScriptEngine.selectCookieReply("r-1", raw, script, incognitoQuery, false, true)
                .getJSONArray("result").getJSONObject(0).getString("storeId"));
    }

    @Test public void httpOnlyRevocationBlocksDeleteBeforeSelectionAndBetweenDeletes() throws Exception {
        var mutation = new ScriptCookieMutation("delete", script, "https://www.example.test/page",
                Map.of("name", "sid"), ignored -> true, true);
        var cookies = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "sid").put("domain", "www.example.test")
                        .put("path", "/").put("secure", true).put("httpOnly", false).put("session", true).put("expires", -1))
                .put(new org.json.JSONObject().put("name", "sid").put("domain", ".example.test")
                        .put("path", "/").put("secure", true).put("httpOnly", true).put("session", true).put("expires", -1));
        var deleted = new java.util.ArrayList<String>();
        var io = new ScriptCookies.MutationIo() {
            @Override public org.json.JSONArray allCookies() { return cookies; }
            @Override public void reconnectPage() { }
            @Override public org.json.JSONArray getCookies(String url) { return cookies; }
            @Override public boolean setCookie(org.json.JSONObject params) { fail("unexpected set"); return false; }
            @Override public void deleteCookie(String name, String domain, String path) { deleted.add(domain); }
        };
        // Revoked before deletionTargets runs.
        ScriptCookies.executeMutation(mutation, script, ignored -> true, () -> false, io);
        assertEquals(java.util.List.of("www.example.test"), deleted);

        // Allowed for the first cookie, revoked before the second (HttpOnly) cookie.
        deleted.clear();
        int[] checks = {0};
        ScriptCookies.executeMutation(mutation, script, ignored -> true, () -> ++checks[0] == 1, io);
        assertEquals(java.util.List.of("www.example.test"), deleted);
    }

    @Test public void httpOnlyRevocationBlocksNonHttpOnlySetOverwritingHttpOnlyCookie() throws Exception {
        var existing = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "sid").put("domain", "www.example.test")
                        .put("path", "/").put("secure", true).put("httpOnly", true).put("session", true).put("expires", -1));
        var httpsMutation = new ScriptCookieMutation("set", script, "https://www.example.test/page",
                Map.of("name", "sid", "value", "new", "path", "/", "httpOnly", false), ignored -> true, true);
        boolean[] wrote = {false};
        var io = new ScriptCookies.MutationIo() {
            @Override public org.json.JSONArray allCookies() { return existing; }
            @Override public void reconnectPage() { }
            @Override public org.json.JSONArray getCookies(String url) { return existing; }
            @Override public boolean setCookie(org.json.JSONObject params) { wrote[0] = true; return true; }
            @Override public void deleteCookie(String name, String domain, String path) { fail("unexpected delete"); }
        };
        assertThrows(java.io.IOException.class, () ->
                ScriptCookies.executeMutation(httpsMutation, script, ignored -> true, () -> false, io));
        assertFalse(wrote[0]);

        // HTTP (insecure) where permission is true on the first check and revoked before the second check.
        UserScript httpScript = UserScript.parse(script.source.replace("https://*.example", "*://*.example"));
        var httpExisting = new org.json.JSONArray()
                .put(new org.json.JSONObject().put("name", "sid").put("domain", "www.example.test")
                        .put("path", "/").put("secure", false).put("httpOnly", true).put("session", true).put("expires", -1));
        var httpMutation = new ScriptCookieMutation("set", httpScript, "http://www.example.test/page",
                Map.of("name", "sid", "value", "new", "path", "/", "httpOnly", false), ignored -> true, true);
        var httpIo = new ScriptCookies.MutationIo() {
            @Override public org.json.JSONArray allCookies() { return httpExisting; }
            @Override public void reconnectPage() { }
            @Override public org.json.JSONArray getCookies(String url) { return httpExisting; }
            @Override public boolean setCookie(org.json.JSONObject params) { wrote[0] = true; return true; }
            @Override public void deleteCookie(String name, String domain, String path) { fail("unexpected delete"); }
        };
        int[] checks = {0};
        assertThrows(java.io.IOException.class, () ->
                ScriptCookies.executeMutation(httpMutation, httpScript, ignored -> true, () -> ++checks[0] == 1, httpIo));
        assertFalse(wrote[0]);
    }
}
