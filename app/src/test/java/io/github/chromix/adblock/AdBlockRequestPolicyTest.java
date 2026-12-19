// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.junit.Test;
import static org.junit.Assert.*;
import org.json.JSONObject;
import org.json.JSONArray;

public final class AdBlockRequestPolicyTest {
    private static JSONObject document(String url) throws Exception {
        return new JSONObject().put("type", "main_frame").put("url", url).put("topURL", url);
    }

    @Test public void confirmationIsBoundToHostMethodAndSession() throws Exception {
        var policy = new AdBlockRequestPolicy();
        var enabled = new JSONObject().put("enabled", true);
        String url = "https://example.test/path?a=1#section";
        String confirmed = policy.appendBypassParam(url, "example.test");
        assertNull(new AdBlockRequestPolicy().exception(enabled, document(confirmed)));
        assertNull(policy.exception(enabled, document(confirmed.replace("example.test", "other.test"))));
        assertNull(policy.exception(enabled, document(confirmed).put("method", "POST")));
        assertEquals(AdBlockDecision.Action.REWRITE, policy.exception(enabled, document(confirmed)).action());
        assertEquals(AdBlockDecision.Action.ALLOW, policy.exception(enabled, document(confirmed)).action());
        assertNull(policy.exception(enabled, document(url).put("type", "image")));
    }

    @Test public void replacingConfigurationInvalidatesSiteExceptions() throws Exception {
        var policy = new AdBlockRequestPolicy();
        var request = document("https://example.test/");
        var settings = new JSONObject().put("enabled", true).put("disabledSites", new JSONArray().put("EXAMPLE.TEST"));
        assertEquals("site-exception", policy.exception(settings, request).reason());
        assertNull(policy.exception(new JSONObject().put("enabled", true), request));
        assertEquals("disabled", policy.exception(null, request).reason());
    }

    @Test public void temporaryExceptionExpiresOnMonotonicDeadline() throws Exception {
        var now = new java.util.concurrent.atomic.AtomicLong(100);
        var policy = new AdBlockRequestPolicy(now::get);
        var settings = new JSONObject().put("enabled", true);
        String url = "https://example.test/";
        assertEquals(AdBlockDecision.Action.REWRITE, policy.exception(settings,
                document(policy.appendBypassParam(url, "example.test"))).action());
        now.addAndGet(599999);
        assertEquals(AdBlockDecision.Action.ALLOW, policy.exception(settings, document(url)).action());
        now.incrementAndGet();
        assertNull(policy.exception(settings, document(url)));
    }
}
