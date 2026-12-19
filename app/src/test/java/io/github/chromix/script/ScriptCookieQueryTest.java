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
}
