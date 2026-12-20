// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;


import io.github.chromix.ui.AdBlockPageLogPage;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockCapabilitiesTest {

    @Test public void mainFrameRemoveparamUses307RedirectAndStrictBlockEmitsSafeInterstitial() throws Exception {
        JSONObject req = new JSONObject()
                .put("url", "https://news.example/article?utm_source=ad&id=42")
                .put("method", "GET")
                .put("type", "main_frame");
        JSONObject rewriteDecision = new JSONObject()
                .put("action", "rewrite")
                .put("reason", "removeparam")
                .put("rewriteURL", "https://news.example/article?id=42");
        AdBlockRequestAction rewrite = AdBlockRequestAction.create("req-1", req, AdBlockDecision.from(rewriteDecision), "");
        assertEquals("Fetch.fulfillRequest", rewrite.method);
        assertEquals("rewritten", rewrite.outcome);
        assertEquals(307, rewrite.params.getInt("responseCode"));
        assertTrue(rewrite.params.getJSONArray("responseHeaders").toString().contains("https://news.example/article?id=42"));

        JSONObject blockDecision = new JSONObject()
                .put("action", "block")
                .put("rule", "||malware.example^$document");
        AdBlockRequestAction blocked = AdBlockRequestAction.strictBlock(
                "req-2", "https://malware.example/p?x=<script>",
                "https://malware.example/p?x=%3Cscript%3E&__cpab=tok", AdBlockDecision.from(blockDecision));
        assertEquals("Fetch.fulfillRequest", blocked.method);
        assertEquals("blocked", blocked.outcome);
        assertEquals(200, blocked.params.getInt("responseCode"));
        String headers = blocked.params.getJSONArray("responseHeaders").toString();
        assertTrue(headers.contains("script-src 'none'"));
        String html = new String(java.util.Base64.getDecoder().decode(blocked.params.getString("body")),
                java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("malware.example"));
        assertTrue(html.contains("__cpab=tok"));
    }

    @Test public void delayedResponseAndLogKeepOriginalDecision() throws Exception {
        JSONObject origin = new JSONObject().put("title", "Original").put("raw", "||ads.test^");
        JSONArray csp = new JSONArray().put("script-src 'none'");
        JSONObject reply = new JSONObject().put("action", "allow").put("origins", new JSONArray().put(origin))
                .put("responseModifiers", new JSONObject().put("csp", csp));
        AdBlockDecision decision = AdBlockDecision.from(reply);
        origin.put("title", "Another list").put("raw", "||changed.test^");
        csp.put(0, "default-src *");
        assertEquals("Original", AdBlockLogDetails.primarySource(decision));
        assertEquals("||ads.test^", AdBlockLogDetails.primaryRule(decision));
        AdBlockRequestAction result = AdBlockRequestAction.responseModify("req", new JSONArray(), decision);
        assertEquals("script-src 'none'", result.params.getJSONArray("responseHeaders").getJSONObject(0).getString("value"));
    }

    @Test public void responseModifyAddsCspPermissionsAndStripsTargetHeaders() throws Exception {
        JSONArray orig = new JSONArray()
                .put(new JSONObject().put("name", "Content-Type").put("value", "text/html"))
                .put(new JSONObject().put("name", "X-Pingback").put("value", "https://example.invalid/ping"))
                .put(new JSONObject().put("name", "X-Frame-Options").put("value", "DENY"))
                .put(new JSONObject().put("name", "Server").put("value", "nginx"));
        JSONObject mods = new JSONObject()
                .put("csp", new JSONArray().put("script-src 'self'"))
                .put("permissions", new JSONArray().put("geolocation=()"))
                .put("removeHeaders", new JSONArray().put("x-pingback").put("x-frame-options"));
        AdBlockDecision decision = AdBlockDecision.from(new JSONObject().put("action", "allow").put("responseModifiers", mods));
        AdBlockRequestAction action = AdBlockRequestAction.responseModify("req-3", orig, decision);
        assertEquals("Fetch.continueResponse", action.method);
        assertEquals("modified", action.outcome);
        assertEquals(200, action.params.getInt("responseCode"));
        String out = action.params.getJSONArray("responseHeaders").toString();
        assertTrue(out.contains("Content-Type"));
        assertTrue(out.contains("Server"));
        assertTrue(out.contains("X-Frame-Options"));
        assertFalse(out.contains("X-Pingback"));
        assertTrue(out.contains("Content-Security-Policy"));
        assertTrue(out.contains("script-src 'self'"));
        assertTrue(out.contains("Permissions-Policy"));
        assertTrue(out.contains("geolocation=()"));

        JSONArray h2 = new JSONArray().put(new JSONObject().put("name", ":status").put("value", "302"))
                .put(new JSONObject().put("name", "Location").put("value", "https://example.org/"));
        AdBlockRequestAction redir = AdBlockRequestAction.responseModify("req-4", 302, "Found", h2, decision);
        assertEquals(302, redir.params.getInt("responseCode"));
        assertEquals("Found", redir.params.getString("responsePhrase"));
        assertFalse(redir.params.getJSONArray("responseHeaders").toString().contains(":status"));
    }

    @Test
    public void pageLogMapsAllNewResourceTypes() {
        assertEquals(io.github.chromix.R.string.resource_main_document, AdBlockPageLogPage.typeLabel("main_frame"));
        assertEquals(io.github.chromix.R.string.resource_popup, AdBlockPageLogPage.typeLabel("popup"));
        assertEquals(io.github.chromix.R.string.resource_pop_under, AdBlockPageLogPage.typeLabel("popunder"));
        assertEquals(io.github.chromix.R.string.websocket, AdBlockPageLogPage.typeLabel("websocket"));
        assertEquals(io.github.chromix.R.string.resource_plugin_object, AdBlockPageLogPage.typeLabel("object"));
        assertEquals(io.github.chromix.R.string.resource_script, AdBlockPageLogPage.typeLabel("script"));
        assertEquals(io.github.chromix.R.string.network_request, AdBlockPageLogPage.typeLabel("unknown"));
    }

    @Test public void absentHeaderDoesNotRewriteResponse() throws Exception {
        JSONObject mods = new JSONObject().put("removeHeaders", new JSONArray().put("x-pingback"));
        var decision = AdBlockDecision.from(new JSONObject().put("action", "allow").put("responseModifiers", mods));
        assertNull(AdBlockRequestAction.responseModify("req", new JSONArray(), decision));
        assertTrue(AdBlockLists.enabledSources(new JSONObject()).isEmpty());
    }

    @Test public void configurationWaitsForAckAndBacksOffAfterFailure() {
        ResponseFetch state = new ResponseFetch();
        assertFalse(state.start(true, 0));
        state.initialized(false);
        assertTrue(state.start(true, 0));
        assertFalse(state.start(false, 1));
        assertFalse(state.finish(false, 2));
        assertTrue(state.start(false, 3));
        state.finish(true, 4);
        assertFalse(state.start(false, 5));
        for (int n = 0; n < 4; n++) {
            long now = 3_000_000_000L * n;
            assertTrue(state.start(true, now));
            assertEquals(n == 3, state.finish(false, now));
            assertFalse(state.start(true, now + 1));
        }
        assertFalse(state.start(true, 90_000_000_000L));
        assertTrue(state.start(false, 90_000_000_000L));
    }

    @Test public void concurrentDownloadsCannotOverbookTheBatch() throws Exception {
        var budget = new SubscriptionBudget(32);
        var first = budget.new Reservation();
        var second = budget.new Reservation();
        first.resize(16); first.resize(20);
        second.resize(12);
        org.junit.Assert.assertThrows(java.io.IOException.class, () -> second.resize(13));
        first.release();
        first.release();
        org.junit.Assert.assertThrows(java.io.IOException.class, () -> first.resize(1));
        second.resize(32);
        org.junit.Assert.assertThrows(java.io.IOException.class, () -> second.resize(33));
    }
}
