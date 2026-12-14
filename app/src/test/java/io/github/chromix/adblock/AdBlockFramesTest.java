// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import org.json.JSONObject;

/** Protocol context regression; does not enable Chrome Fetch or access the network. */
public final class AdBlockFramesTest {
    private AdBlockFrames frames;
    @Before public void setUp() throws Exception {
        frames = new AdBlockFrames();
        frames.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l1',securityOrigin:'https://news.example'}}"));
    }
    private JSONObject request(String frame, String type) throws Exception {
        return frames.request(new JSONObject().put("frameId", frame).put("resourceType", type)
                .put("request", new JSONObject().put("url", "https://ads.example/a").put("method", "GET")));
    }
    @Test public void testChildNavigationUsesParentRatherThanResourceHost() throws Exception {
        frames.event("Page.frameAttached", new JSONObject("{frameId:'child',parentFrameId:'top'}"));
        JSONObject navigation = request("child", "Document");
        assertEquals("sub_frame", navigation.getString("type"));
        assertEquals("https://news.example/", navigation.getString("originURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',loaderId:'c1',securityOrigin:'https://frame.example'}}"));
        JSONObject script = request("child", "Script");
        assertEquals("https://frame.example/", script.getString("originURL"));
        assertEquals("https://news.example/", script.getString("topURL"));
    }
    @Test public void testNavigationDoesNotReuseOldTopSite() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'r1',frameId:'top',loaderId:'l2',type:'Document'}"));
        assertEquals("", request("top", "Script").getString("originURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://new.example/',loaderId:'l2'}}"));
        assertEquals("https://new.example/", request("top", "Script").getString("topURL"));
    }
    @Test public void earlyScriptNeedsBothCommitAndMatchingNetworkLoader() throws Exception {
        request("top", "Document");
        assertTrue(frames.awaitingRootCommit("top", "script"));
        assertFalse(frames.awaitingRootCommit("top", ""));
        assertFalse(frames.awaitingRootCommit("child", "script"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'script',frameId:'top',loaderId:'l2',type:'Script'}"));
        assertEquals("", frames.committedRootUrl("top", "script"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://new.example/',loaderId:'l2'}}"));
        assertFalse(frames.awaitingRootCommit("top", "script"));
        assertEquals("https://new.example/", frames.committedRootUrl("top", "script"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://later.example/',loaderId:'l3'}}"));
        assertEquals("", frames.committedRootUrl("top", "script"));
    }
    @Test public void lateNetworkEventCannotBorrowAnUnrelatedDocument() throws Exception {
        request("top", "Document");
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://new.example/',loaderId:'l2'}}"));
        assertEquals("", frames.committedRootUrl("top", "script"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'old',frameId:'top',loaderId:'l1',type:'Script'}"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'child',frameId:'child',loaderId:'l2',type:'Script'}"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'script',frameId:'top',loaderId:'l2',type:'Script'}"));
        assertEquals("", frames.committedRootUrl("top", "old"));
        assertEquals("", frames.committedRootUrl("top", "child"));
        assertEquals("https://new.example/", frames.committedRootUrl("top", "script"));
    }
    @Test public void testCancelledNavigationAllowsOriginalDocumentContextAgain() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'r1',frameId:'top',loaderId:'l2',type:'Document'}"));
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'r1'}"));
        assertEquals("https://news.example/", request("top", "Script").getString("originURL"));
    }
    @Test public void testOpaqueUnknownAndUnsupportedRequestsRemainDistinguishable() throws Exception {
        assertEquals("", request("unknown", "Script").getString("originURL"));
        assertEquals("websocket", request("top", "WebSocket").getString("type"));
        assertEquals("object", request("top", "Object").getString("type"));
        assertEquals("unsupported", request("top", "Manifest").getString("type"));
        JSONObject nav = frames.request(new JSONObject("{frameId:'top',resourceType:'Document',request:{url:'https://dest.example/?utm_source=1',method:'GET'}}"));
        assertEquals("main_frame", nav.getString("type"));
        assertEquals("https://dest.example/?utm_source=1", nav.getString("originURL"));
        assertEquals("https://dest.example/?utm_source=1", nav.getString("topURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',securityOrigin:'null'}}"));
        assertEquals("", request("child", "XHR").getString("originURL"));
        frames.event("Page.frameDetached", new JSONObject("{frameId:'child',reason:'swap'}"));
        assertEquals("", request("child", "Script").getString("originURL"));
    }
    @Test public void testDocumentIdentityDistinguishesReloadAndSameDocumentNavigation() throws Exception {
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
    @Test public void testFragmentUrlsMatchPageAndPreserveHistoryOnReconnect() throws Exception {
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


    private AdBlockFrames child(AdBlockFrames parent, String id, String parentId, String url) throws Exception {
        parent.event("Page.frameAttached", new JSONObject().put("frameId", id).put("parentFrameId", parentId));
        parent.event("Page.frameDetached", new JSONObject().put("frameId", id).put("reason", "swap"));
        AdBlockFrames child = new AdBlockFrames(parent, id);
        child.tree(new JSONObject().put("frame", new JSONObject().put("id", id).put("parentId", parentId)
                .put("url", url).put("securityOrigin", url).put("loaderId", id + "-loader")));
        return child;
    }
    private JSONObject request(AdBlockFrames context, String id, String type) throws Exception {
        return context.request(new JSONObject().put("frameId", id).put("resourceType", type)
                .put("request", new JSONObject().put("url", "https://ads.example/a")));
    }
    @Test public void remoteRootUsesItsOwnOriginAndVerifiedTopSite() throws Exception {
        AdBlockFrames cross = child(frames, "cross", "top", "https://cross.example/");
        assertFalse(frames.ids().contains("cross"));
        assertEquals("cross", cross.root());
        JSONObject sub = request(cross, "cross", "XHR");
        assertEquals("https://cross.example/", sub.getString("originURL"));
        assertEquals("https://news.example/", sub.getString("topURL"));
        JSONObject navigation = request(cross, "cross", "Document");
        assertEquals("sub_frame", navigation.getString("type"));
        assertEquals("https://news.example/", navigation.getString("originURL"));
    }
    @Test public void nestedRemoteNavigationUsesImmediateParent() throws Exception {
        AdBlockFrames cross = child(frames, "cross", "top", "https://cross.example/");
        AdBlockFrames nested = child(cross, "nested", "cross", "https://nested.example/");
        assertEquals("https://news.example/", nested.topUrl());
        assertEquals("https://nested.example/", request(nested, "nested", "Script").getString("originURL"));
        assertEquals("https://cross.example/", request(nested, "nested", "Document").getString("originURL"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'nav',frameId:'top',loaderId:'new',type:'Document'}"));
        assertEquals("", nested.topUrl());
        assertEquals("", request(cross, "cross", "XHR").getString("originURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://new.example/',loaderId:'new'}}"));
        assertEquals("", cross.topUrl());
        assertEquals("", nested.topUrl());
    }
    @Test public void detachedOrOpaqueParentNeverGrantsAChildTopContext() throws Exception {
        AdBlockFrames cross = child(frames, "cross", "top", "https://cross.example/");
        frames.event("Page.frameDetached", new JSONObject("{frameId:'cross',reason:'remove'}"));
        assertEquals("", cross.topUrl());
        assertEquals("", request(cross, "cross", "XHR").getString("originURL"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://news.example/',securityOrigin:'null',loaderId:'opaque'}}"));
        cross = child(frames, "cross", "top", "https://cross.example/");
        assertEquals("", cross.topUrl());
    }
    @Test public void lateAttachmentUsesVerifiedChildTreeWhenParentSnapshotOmittedRemoteFrame() throws Exception {
        AdBlockFrames cross = new AdBlockFrames(frames, "cross");
        cross.tree(new JSONObject("{frame:{id:'cross',parentId:'top',url:'https://cross.example/',loaderId:'c1'}}"));
        AdBlockFrames nested = new AdBlockFrames(cross, "nested");
        JSONObject tree = new JSONObject("{frame:{id:'nested',parentId:'cross',url:'https://nested.example/',loaderId:'n1'}}");
        nested.tree(tree);
        assertEquals("https://news.example/", nested.topUrl());
        assertEquals("https://nested.example/", request(nested, "nested", "XHR").getString("originURL"));
        assertFalse(cross.ids().contains("nested"));
        cross.event("Page.frameDetached", new JSONObject("{frameId:'nested',reason:'remove'}"));
        nested.tree(tree); // A stale tree cannot recreate a removed edge.
        assertEquals("", nested.topUrl());
    }
    @Test public void missingOrConflictingParentDoesNotGainAnAncestryLink() throws Exception {
        AdBlockFrames orphan = new AdBlockFrames(frames, "orphan");
        orphan.tree(new JSONObject("{frame:{id:'orphan',parentId:'unknown',url:'https://orphan.example/'}}"));
        assertEquals("", orphan.topUrl());
        frames.event("Page.frameAttached", new JSONObject("{frameId:'cross',parentFrameId:'other'}"));
        AdBlockFrames conflict = new AdBlockFrames(frames, "cross");
        conflict.tree(new JSONObject("{frame:{id:'cross',parentId:'top',url:'https://cross.example/'}}"));
        assertEquals("", conflict.topUrl());
    }
    @Test public void swapBackRestoresLocalOwnership() throws Exception {
        child(frames, "cross", "top", "https://cross.example/");
        assertFalse(frames.ids().contains("cross"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'cross',parentId:'top',url:'https://news.example/child',loaderId:'back'}}"));
        assertTrue(frames.ids().contains("cross"));
        assertEquals("https://news.example/child", request("cross", "XHR").getString("originURL"));
    }
}
