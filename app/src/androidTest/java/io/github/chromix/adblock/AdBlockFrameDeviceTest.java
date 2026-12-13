// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.test.AndroidTestCase;
import org.json.JSONObject;

/** Protocol context regression; does not enable Chrome Fetch or access the network. */
public final class AdBlockFrameDeviceTest extends AndroidTestCase {
    private AdBlockFrames frames;
    @Override protected void setUp() throws Exception {
        super.setUp(); frames = new AdBlockFrames();
        frames.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l1',securityOrigin:'https://news.example'}}"));
    }
    private JSONObject request(String frame, String type) throws Exception {
        return frames.request(new JSONObject().put("frameId", frame).put("resourceType", type)
                .put("request", new JSONObject().put("url", "https://ads.example/a").put("method", "GET")));
    }
    public void testChildNavigationUsesParentRatherThanResourceHost() throws Exception {
        frames.event("Page.frameAttached", new JSONObject("{frameId:'child',parentFrameId:'top'}"));
        JSONObject navigation = request("child", "Document");
        assertEquals("sub_frame", navigation.getString("type"));
        assertEquals("https://news.example/", navigation.getString("originURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',loaderId:'c1',securityOrigin:'https://frame.example'}}"));
        JSONObject script = request("child", "Script");
        assertEquals("https://frame.example/", script.getString("originURL"));
        assertEquals("https://news.example/", script.getString("topURL"));
    }
    public void testNavigationDoesNotReuseOldTopSite() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'r1',frameId:'top',loaderId:'l2',type:'Document'}"));
        assertEquals("", request("top", "Script").getString("originURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://new.example/',loaderId:'l2'}}"));
        assertEquals("https://new.example/", request("top", "Script").getString("topURL"));
    }
    public void testCancelledNavigationAllowsOriginalDocumentContextAgain() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'r1',frameId:'top',loaderId:'l2',type:'Document'}"));
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'r1'}"));
        assertEquals("https://news.example/", request("top", "Script").getString("originURL"));
    }
    public void testOpaqueUnknownAndUnsupportedRequestsRemainDistinguishable() throws Exception {
        assertEquals("", request("unknown", "Script").getString("originURL"));
        assertEquals("websocket", request("top", "WebSocket").getString("type"));
        assertEquals("unsupported", request("top", "EventSource").getString("type"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',securityOrigin:'null'}}"));
        assertEquals("", request("child", "XHR").getString("originURL"));
        frames.event("Page.frameDetached", new JSONObject("{frameId:'child',reason:'swap'}"));
        assertEquals("", request("child", "Script").getString("originURL"));
    }
    public void testDocumentIdentityDistinguishesReloadAndSameDocumentNavigation() throws Exception {
        String initial = frames.documentId(); assertFalse(initial.isEmpty());
        frames.event("Page.frameAttached", new JSONObject("{frameId:'child',parentFrameId:'top'}"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',loaderId:'c1'}}"));
        assertEquals(initial, frames.documentId());
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l2'}}"));
        String reloaded = frames.documentId(); assertFalse(initial.equals(reloaded));
        AdBlockFrames reconnect = new AdBlockFrames();
        reconnect.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l2'}}"));
        assertEquals(reloaded, reconnect.documentId());
        frames.event("Page.navigatedWithinDocument", new JSONObject("{frameId:'top',url:'https://news.example/?page=2'}"));
        assertFalse(reloaded.equals(frames.documentId()));
        frames.event("Page.frameDetached", new JSONObject("{frameId:'top'}")); assertEquals("", frames.documentId());
    }
    public void testFragmentUrlsMatchPageAndPreserveHistoryOnReconnect() throws Exception {
        frames.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',urlFragment:'#one',loaderId:'l1'}}"));
        assertEquals("https://news.example/#one", frames.topUrl());
        AdBlockPageLog history = new AdBlockPageLog();
        history.navigate(frames.documentId(), frames.topUrl());
        history.blocked(frames.documentId(), "https://ads.example/a", "script", "rule");
        assertEquals(1, history.total("https://news.example/#one"));
        frames.event("Page.navigatedWithinDocument", new JSONObject("{frameId:'top',url:'https://news.example/#two'}"));
        assertEquals("https://news.example/#two", frames.topUrl());
        history.navigate(frames.documentId(), frames.topUrl());
        assertEquals(0, history.total());
        history.blocked(frames.documentId(), "https://ads.example/a", "script", "rule");
        AdBlockFrames reconnect = new AdBlockFrames();
        reconnect.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',urlFragment:'#two',loaderId:'l1'}}"));
        assertEquals(frames.documentId(), reconnect.documentId());
        history.navigate(reconnect.documentId(), reconnect.topUrl());
        assertEquals(1, history.total("https://news.example/#two"));
        frames.event("Page.navigatedWithinDocument", new JSONObject("{frameId:'top',url:'https://news.example/'}"));
        assertEquals("https://news.example/", frames.topUrl());
    }
    public void testPageDetailsShowSubscriptionTitleAndOriginalComplexRule() throws Exception {
        JSONObject decision = new JSONObject("{rule:'||ads.example^$script,3p',origins:["
                + "{source:'https://filters.test/list',title:'EasyList',line:12,raw:'||ads.example^$third-party,script'},"
                + "{source:'user-rules',line:2,raw:'||ads.example^$script,3p'}]}");
        String details = AdBlockLogDetails.blockedDetails(AdBlockDecision.from(decision));
        assertTrue(details.contains("EasyList · 第 12 行"));
        assertTrue(details.contains("||ads.example^$third-party,script"));
        assertTrue(details.contains("自定义规则 · 第 2 行"));
        assertFalse(details.contains("请在规则来源中查看"));
    }

    public void testFullCosmeticContextsMakeRoomForMainFrame() throws Exception {
        var styles = new AdBlockCosmetics(null, frames, () -> null, () -> null, Runnable::run, null, null);
        var world = AdBlockCosmetics.class.getDeclaredField("world");
        world.setAccessible(true);
        var docs = AdBlockCosmetics.class.getDeclaredField("documents");
        docs.setAccessible(true);
        var contexts = (java.util.Map<?, ?>) docs.get(styles);
        for (int i = 1; i <= 129; i++) {
            String frame = i == 129 ? "top" : "orphan" + i;
            JSONObject aux = new JSONObject().put("frameId", frame).put("type", "isolated");
            JSONObject context = new JSONObject().put("id", i).put("name", world.get(styles))
                    .put("uniqueId", "id" + i).put("auxData", aux);
            styles.event("Runtime.executionContextCreated", new JSONObject().put("context", context));
        }
        assertEquals(128, contexts.size());
        assertTrue(contexts.containsKey(129));
        assertFalse(contexts.containsKey(1));
    }
}
