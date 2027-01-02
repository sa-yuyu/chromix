// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class CdpPrerenderTest {
    private static final String MAIN = "11111111111111111111111111111111";
    private static final String FIRST = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
    private static final String NEXT = "BBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB";
    private final List<String> calls = new ArrayList<>();

    private static JSONObject info(String id, String type, String subtype, String profile) {
        return new JSONObject(Map.of("targetId", id, "type", type, "subtype", subtype,
                "browserContextId", profile, "url", "about:blank"));
    }
    private final JSONObject page = info(MAIN, "page", "", "regular");
    private final CdpPrerender observer = new CdpPrerender(page, new CdpPrerender.Listener() {
        public void attached(CdpClient client, String session, String id, Runnable resume) {
            calls.add("attach " + session);
            resume.run();
        }
        public void event(JSONObject message) { calls.add("event " + message.optString("sessionId")); }
        public void detached(String session) { calls.add("detach " + session); }
        public void activated(String id) { calls.add("activate " + id); }
    });

    private void send(String method, String session, JSONObject info) throws Exception {
        observer.receive(new JSONObject().put("method", "Target." + method)
                .put("params", new JSONObject().put("sessionId", session).put("targetInfo", info)));
    }

    @Test public void matchingUrlAndProfileAreInsufficientWithoutPrimaryIdentity() throws Exception {
        JSONArray tabs = new JSONArray().put(info(FIRST, "tab", "", "private"))
                .put(info(NEXT, "tab", "", "regular")).put(info("../page", "tab", "", "regular")).put(page);
        assertEquals(List.of(NEXT), CdpPrerender.candidates(page, tabs));
        assertTrue(CdpPrerender.candidates(info(MAIN, "page", "", ""), tabs).isEmpty());
        send("attachedToTarget", "wrong", info(NEXT, "page", "", "regular"));
        send("attachedToTarget", "preview", info(FIRST, "page", "prerender", "regular"));
        assertFalse(observer.verify());
        observer.close();
        assertTrue(calls.isEmpty());
    }

    @Test public void promoteOnceAfterOldPrimaryDetachesAndDropCancelledSibling() throws Exception {
        send("attachedToTarget", "main", page);
        assertTrue(observer.verify());
        send("attachedToTarget", "a", info(FIRST, "page", "prerender", "regular"));
        send("attachedToTarget", "b", info(NEXT, "page", "prerender", "regular"));
        send("detachedFromTarget", "a", null);
        send("targetInfoChanged", "", info(FIRST, "page", "", "regular"));
        send("targetInfoChanged", "", info(NEXT, "page", "", "private"));
        send("targetInfoChanged", "", info(NEXT, "page", "prerender", "regular"));
        observer.receive(new JSONObject().put("sessionId", "a"));
        observer.receive(new JSONObject().put("sessionId", "b"));
        assertEquals(List.of("attach a", "attach b", "detach a", "event b"), calls);
        send("detachedFromTarget", "main", null);
        send("targetInfoChanged", "", info(NEXT, "page", "", "regular"));
        send("targetInfoChanged", "", info(NEXT, "page", "", "regular"));
        observer.close();
        observer.close();
        observer.receive(new JSONObject().put("sessionId", "b"));
        assertEquals(List.of("attach a", "attach b", "detach a", "event b", "activate " + NEXT, "detach b"), calls);
    }

    @Test public void discoveredPreviewWaitsForOwnerAndClosedObserverIgnoresActivation() throws Exception {
        send("attachedToTarget", "pre", info(FIRST, "page", "prerender", "regular"));
        send("attachedToTarget", "main", page);
        assertTrue(calls.isEmpty());
        assertTrue(observer.verify());
        observer.close();
        send("targetInfoChanged", "", info(FIRST, "page", "", "regular"));
        assertEquals(List.of("attach pre", "detach pre"), calls);
    }
}
