// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.test.AndroidTestCase;
import org.json.JSONArray;
import org.json.JSONObject;

/** Command construction only; no socket, Chrome session or network operation. */
public final class AdBlockRequestActionDeviceTest extends AndroidTestCase {
    private JSONObject request(String url, String type) throws Exception {
        return new JSONObject().put("url", url).put("method", "GET").put("type", type);
    }
    private String header(AdBlockRequestAction action, String name) throws Exception {
        JSONArray headers = action.params.getJSONArray("responseHeaders");
        for (int i = 0; i < headers.length(); i++) {
            JSONObject header = headers.getJSONObject(i);
            if (name.equalsIgnoreCase(header.getString("name"))) return header.getString("value");
        }
        return "";
    }
    public void testQueryCleanupUsesOneContinueWithNoCopiedHeadersOrBody() throws Exception {
        JSONObject decision = new JSONObject().put("action", "rewrite").put("rewriteURL", "https://example.test/a?keep=2");
        AdBlockRequestAction action = AdBlockRequestAction.create("r1", request("https://example.test/a?track=1&keep=2", "script"), AdBlockDecision.from(decision), "");
        assertEquals("Fetch.continueRequest", action.method); assertEquals("rewritten", action.outcome);
        assertEquals("https://example.test/a?keep=2", action.params.getString("url"));
        assertEquals(2, action.params.length());
    }
    public void testRewriteRejectsNewOriginPathValuesOrderAndPost() throws Exception {
        String before = "https://example.test/a?track=1&keep=2&last=3";
        for (String target : new String[]{"https://evil.test/a?keep=2", "https://example.test/b?keep=2", "https://example.test/a?keep=9", "https://example.test/a?last=3&keep=2"}) {
            assertFalse(AdBlockRequestAction.queryRewrite(before, target));
        }
        assertTrue(AdBlockRequestAction.queryRewrite("https://example.test/a?track=1&empty=&q=a%2Bb", "https://example.test/a?empty&q=a%2Bb"));
        JSONObject decision = new JSONObject().put("action", "rewrite").put("rewriteURL", "https://example.test/a");
        AdBlockRequestAction action = AdBlockRequestAction.create("r1", request(before, "xmlhttprequest").put("method", "POST"), AdBlockDecision.from(decision), "");
        assertEquals("allowed", action.outcome); assertFalse(action.params.has("url"));
    }
    public void testOriginComesOnlyFromValidBrowserHeader() throws Exception {
        JSONObject request = new JSONObject().put("headers", new JSONObject().put("oRiGiN", "https://site.test"));
        assertEquals("https://site.test", AdBlockRequestAction.requestOrigin(request));
        request.put("headers", new JSONObject().put("Origin", "null"));
        assertEquals("null", AdBlockRequestAction.requestOrigin(request));
        for (String bad : new String[]{"https://user:pass@site.test", "https://site.test/path", "https://site.test\r\nSet-Cookie: bad", "file:///data/local/tmp"}) {
            request.put("headers", new JSONObject().put("Origin", bad));
            assertEquals("", AdBlockRequestAction.requestOrigin(request));
        }
    }
}
