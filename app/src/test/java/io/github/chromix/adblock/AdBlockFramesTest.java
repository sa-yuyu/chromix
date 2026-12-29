// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.chromix.adblock.AdBlockFrames.InitialState.*;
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
    @Test public void olderFailureCannotEndNewerNavigation() throws Exception {
        for (String id : new String[]{"old", "new"}) {
            frames.event("Network.requestWillBeSent", new JSONObject().put("frameId", "top")
                    .put("type", "Document").put("loaderId", id).put("requestId", "r-" + id));
        }
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'r-old'}"));
        assertTrue(frames.awaitingRootCommit("top", "script"));
        assertEquals("", request("top", "Script").getString("originURL"));
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'r-new'}"));
        assertFalse(frames.awaitingRootCommit("top", "script"));
        assertEquals("https://news.example/", frames.topUrl());
    }

    @Test public void fetchBeforeNetworkReplacesOlderDocumentEvenWithoutLoader() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'a',frameId:'top',loaderId:'l2',type:'Document'}"));
        frames.request(new JSONObject("{frameId:'top',networkId:'b',resourceType:'Document',request:{url:'https://new.example/'}}"));
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'a'}"));
        assertTrue(frames.awaitingRootCommit("top", "script"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'b',frameId:'top',type:'Document'}"));
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'b'}"));
        assertEquals("https://news.example/", frames.topUrl());
    }

    @Test public void testNavigationDoesNotReuseOldTopSite() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'r1',frameId:'top',loaderId:'l2',type:'Document'}"));
        assertEquals("", request("top", "Script").getString("originURL"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'old-sub',frameId:'top',loaderId:'l1',type:'Script'}"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'new-sub',frameId:'top',loaderId:'l2',type:'Script'}"));
        assertFalse(frames.staleRootResource("top", "old-sub"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://new.example/',loaderId:'l2'}}"));
        assertEquals("https://new.example/", request("top", "Script").getString("topURL"));
        assertTrue(frames.staleRootResource("top", "old-sub"));
        assertFalse(frames.staleRootResource("top", "new-sub"));
        assertFalse(frames.staleRootResource("top", "unknown"));
    }
    @Test public void outgoingRootResourceMatchesCurrentDocumentDuringSlowNavigation() throws Exception {
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'nav2',frameId:'top',loaderId:'l2',type:'Document'}"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'old-sub',frameId:'top',loaderId:'l1',type:'Script'}"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'new-sub',frameId:'top',loaderId:'l2',type:'Script'}"));
        assertFalse(frames.awaitingRootCommit("top", "old-sub"));
        assertEquals("https://news.example/", frames.committedRootUrl("top", "old-sub"));
        JSONObject outgoing = frames.request(new JSONObject("{frameId:'top',networkId:'old-sub',resourceType:'Script',"
                + "request:{url:'https://ads.example/old.js',method:'GET'}}"));
        assertEquals("https://news.example/", outgoing.getString("originURL"));
        assertEquals("https://news.example/", outgoing.getString("topURL"));
        assertTrue(frames.awaitingRootCommit("top", "new-sub"));
        assertEquals("", frames.committedRootUrl("top", "new-sub"));
        JSONObject incoming = frames.request(new JSONObject("{frameId:'top',networkId:'new-sub',resourceType:'Script',"
                + "request:{url:'https://ads.example/new.js',method:'GET'}}"));
        assertEquals("", incoming.getString("originURL"));
        assertTrue(frames.awaitingRootCommit("top", "unknown"));
        assertEquals("", request("top", "Script").getString("originURL"));
    }
    @Test public void pausedDocumentFailureWithoutNetworkRecordClearsNavigating() throws Exception {
        frames.request(new JSONObject("{frameId:'top',networkId:'doc-no-net',resourceType:'Document',"
                + "request:{url:'https://next.example/',method:'GET'}}"));
        assertTrue(frames.awaitingRootCommit("top", "script"));
        assertEquals("", frames.topUrl());
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'doc-no-net'}"));
        assertFalse(frames.awaitingRootCommit("top", "script"));
        assertEquals("https://news.example/", frames.topUrl());
    }
    @Test public void opaqueRootOrParentImmediatelyMarksInitialChildStale() throws Exception {
        AdBlockFrames opaqueRoot = new AdBlockFrames();
        opaqueRoot.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l1',securityOrigin:'null'}}"));
        AdBlockFrames childOfOpaqueRoot = new AdBlockFrames(opaqueRoot, "child");
        childOfOpaqueRoot.tree(new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',loaderId:'c1'}}"));
        assertEquals(STALE, childOfOpaqueRoot.initialResource("child", "", ""));

        AdBlockFrames opaqueParent = new AdBlockFrames(frames, "mid");
        opaqueParent.tree(new JSONObject("{frame:{id:'mid',parentId:'top',url:'https://mid.example/',loaderId:'m1',securityOrigin:'null'}}"));
        AdBlockFrames nested = new AdBlockFrames(opaqueParent, "leaf");
        nested.tree(new JSONObject("{frame:{id:'leaf',parentId:'mid',url:'https://leaf.example/',loaderId:'n1'}}"));
        assertEquals(STALE, nested.initialResource("leaf", "", ""));
    }
    @Test public void popupWithoutNetworkIdNeedsItsFirstCommittedRootAndExactAddress() throws Exception {
        String url = "https://news.example/";
        assertEquals("", new AdBlockFrames().openingDocument("top", url));
        assertEquals("", frames.openingDocument("child", url));
        assertEquals("", frames.openingDocument("top", url + "redirect"));
        assertEquals("", frames.openingDocument("top", null));
        assertEquals(url, frames.openingDocument("top", url));
        request("top", "Document");
        assertEquals("", frames.openingDocument("top", url));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l2'}}"));
        assertEquals("", frames.openingDocument("top", url));
    }
    @Test public void popupRequiresSameOriginAndCurrentEnabledSite() throws Exception {
        JSONObject config = new JSONObject("{enabled:true}");
        var popup = new AdBlockScriptlets.Popup("https://news.example", "program", null, config);
        String url = "https://news.example:443/article";
        assertEquals("program", popup.forTarget(url, null, config));
        assertNull(popup.forTarget("https://news.example:8443/", null, config));
        assertNull(popup.forTarget("http://news.example/", null, config));
        assertNull(popup.forTarget("https://other.example/", null, config));
        assertNull(popup.forTarget("about:blank", null, config));
        assertNull(popup.forTarget(url, null, new JSONObject(config.toString())));
        assertNull(popup.forTarget(url, null, config.put("enabled", false)));
        config.put("enabled", true).put("disabledSites", new org.json.JSONArray().put("NEWS.EXAMPLE"));
        assertNull(popup.forTarget(url, null, config));
    }
    @Test public void sharedWorkerRequiresItsOwnProfileAndEnabledSite() throws Exception {
        JSONObject info = new JSONObject("{type:'shared_worker',targetId:'worker',browserContextId:'profile',url:'https://worker.example/a.js'}");
        var worker = AdBlockFrameFetch.Worker.read("worker", info);
        assertNotNull(worker);
        assertNull(AdBlockFrameFetch.Worker.read("unrelated", info));
        assertNull(AdBlockFrameFetch.Worker.read("", info));
        assertNull(AdBlockFrameFetch.Worker.read("worker", null));
        assertNull(AdBlockFrameFetch.Worker.read("worker", new JSONObject(info.toString()).put("type", "page")));
        JSONObject config = new JSONObject("{enabled:true,disabledSites:['other.example']}");
        assertTrue(worker.accepts("profile", config));
        assertFalse(worker.accepts("private", config));
        assertFalse(worker.accepts("profile", new JSONObject("{enabled:false}")));
        assertFalse(worker.accepts("profile", new JSONObject("{enabled:true,disabledSites:['WORKER.EXAMPLE']}")));
        assertNull(AdBlockFrameFetch.Worker.read("worker", info.put("browserContextId", "")));
        assertNull(AdBlockFrameFetch.Worker.read("worker", info.put("browserContextId", "profile").put("type", "worker")));
        assertNull(AdBlockFrameFetch.Worker.read("worker", info.put("type", "shared_worker").put("url", "blob:null/a")));
    }
    @Test public void historyRestoreCanPauseBeforeBothNetworkAndCommit() throws Exception {
        // Chrome 159 can report loading stopped before the cached renderer reports its document.
        frames.event("Page.frameStartedNavigating", new JSONObject("{frameId:'top',navigationType:'historyDifferentDocument'}"));
        frames.event("Page.frameStoppedLoading", new JSONObject("{frameId:'top'}"));
        assertTrue(frames.awaitingRootCommit("top", "script"));
        assertFalse(frames.awaitingRootCommit("child", "script"));
        assertFalse(frames.awaitingRootCommit("top", ""));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'script',frameId:'top',loaderId:'cached',type:'Script'}"));
        assertTrue(frames.awaitingRootCommit("top", "script"));
        assertEquals("", frames.committedRootUrl("top", "script"));
        frames.event("Page.frameNavigated", new JSONObject("{type:'BackForwardCacheRestore',frame:{id:'top',url:'https://cached.example/',loaderId:'cached'}}"));
        assertEquals("https://cached.example/", frames.committedRootUrl("top", "script"));
        assertFalse(frames.awaitingRootCommit("top", "next"));
    }
    @Test public void historyHintDoesNotInvalidateTheOutgoingDocument() throws Exception {
        frames.event("Page.frameStartedNavigating", new JSONObject("{frameId:'child',navigationType:'historyDifferentDocument'}"));
        assertFalse(frames.awaitingRootCommit("top", "script"));
        frames.event("Page.frameStartedNavigating", new JSONObject("{frameId:'top',navigationType:'historyDifferentDocument'}"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'old',frameId:'top',loaderId:'l1',type:'Script'}"));
        assertFalse(frames.awaitingRootCommit("top", "old"));
        assertEquals("https://news.example/", frames.committedRootUrl("top", "old"));
        frames.event("Page.frameStartedNavigating", new JSONObject("{frameId:'top',navigationType:'historySameDocument'}"));
        assertFalse(frames.awaitingRootCommit("top", "script"));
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
        String request = frames.requestDocument();
        String initial = frames.documentId(); assertFalse(initial.isEmpty());
        frames.event("Page.frameAttached", new JSONObject("{frameId:'child',parentFrameId:'top'}"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'child',parentId:'top',url:'https://frame.example/',loaderId:'c1'}}"));
        assertEquals(initial, frames.documentId());
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l2'}}"));
        assertFalse(request.equals(frames.requestDocument()));
        request = frames.requestDocument();
        String reloaded = frames.documentId(); assertFalse(initial.equals(reloaded));
        AdBlockFrames reconnect = new AdBlockFrames();
        reconnect.tree(new JSONObject("{frame:{id:'top',url:'https://news.example/',loaderId:'l2'}}"));
        assertEquals(reloaded, reconnect.documentId());
        frames.event("Page.navigatedWithinDocument", new JSONObject("{frameId:'top',url:'https://news.example/?page=2'}"));
        assertFalse(reloaded.equals(frames.documentId()));
        assertEquals(request, frames.requestDocument());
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
    @Test public void firstChildNeedsItsAncestorsAndMatchingNetworkIdentity() throws Exception {
        var cross = new AdBlockFrames(frames, "cross");
        var nested = new AdBlockFrames(cross, "nested");
        nested.event("Network.requestWillBeSent", new JSONObject(
                "{frameId:'nested',loaderId:'N',requestId:'n',type:'Script'}"));
        assertEquals(WAIT, nested.initialResource("nested", "n", ""));
        assertEquals(STALE, nested.initialResource("nested", "n", "wrong"));
        assertEquals(STALE, nested.initialResource("cross", "", ""));
        nested.tree(new JSONObject("{frame:{id:'nested',parentId:'cross',loaderId:'N',url:'https://nested.test/'}}"));
        assertEquals(WAIT, nested.initialResource("nested", "n", ""));
        cross.tree(new JSONObject("{frame:{id:'cross',parentId:'top',loaderId:'C',url:'https://cross.test/'}}"));
        assertEquals(READY, nested.initialResource("nested", "n", ""));
        assertEquals("https://nested.test/", nested.documentUrl("nested"));
        assertEquals("https://news.example/", nested.topUrl());
        nested.event("Network.requestWillBeSent", new JSONObject(
                "{frameId:'other',loaderId:'N',requestId:'other',type:'Script'}"));
        assertEquals(STALE, nested.initialResource("nested", "other", ""));
        nested.event("Network.requestWillBeSent", new JSONObject(
                "{frameId:'nested',loaderId:'previous',requestId:'old',type:'Script'}"));
        assertEquals(STALE, nested.initialResource("nested", "old", ""));
        cross.endAttachment();
        assertEquals(STALE, nested.initialResource("nested", "", ""));
    }

    @Test public void liveNavigationWinsOverOldSnapshotAndEndsFirstDocument() throws Exception {
        var cross = new AdBlockFrames(frames, "cross");
        cross.event("Page.frameNavigated", new JSONObject(
                "{frame:{id:'cross',parentId:'top',loaderId:'new',url:'https://current.test/'}}"));
        assertEquals(READY, cross.initialResource("cross", "", ""));
        cross.tree(new JSONObject("{frame:{id:'cross',parentId:'top',loaderId:'old',url:'https://old.test/'}}"));
        assertEquals("https://current.test/", cross.documentUrl("cross"));
        assertEquals(READY, cross.initialResource("cross", "", "new"));
        cross.event("Page.frameNavigated", new JSONObject(
                "{frame:{id:'cross',parentId:'top',loaderId:'next',url:'https://next.test/'}}"));
        assertEquals(STALE, cross.initialResource("cross", "", ""));
    }

    @Test public void removedAttachmentCannotBeSeededByLateTree() throws Exception {
        var cross = new AdBlockFrames(frames, "cross");
        cross.parentRemoved(frames, "cross");
        cross.tree(new JSONObject("{frame:{id:'cross',parentId:'top',url:'https://old.test/'}}"));
        assertEquals(STALE, cross.initialResource("cross", "", ""));
        assertTrue(cross.topUrl().isEmpty());
    }

    @Test public void settledOpaqueRootMarksUnknownWaitingResourceStale() throws Exception {
        assertFalse(frames.staleRootResource("top", "unknown"));
        frames.event("Network.requestWillBeSent", new JSONObject("{requestId:'nav2',frameId:'top',loaderId:'l2',type:'Document'}"));
        assertFalse(frames.staleRootResource("top", "unknown"));
        frames.event("Network.loadingFailed", new JSONObject("{requestId:'nav2'}"));
        assertFalse(frames.staleRootResource("top", "unknown"));
        frames.event("Page.frameStartedNavigating", new JSONObject("{frameId:'top',navigationType:'historyDifferentDocument'}"));
        assertFalse(frames.staleRootResource("top", "unknown"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'top',url:'about:blank',loaderId:'l3',securityOrigin:'://'}}"));
        assertTrue(frames.staleRootResource("top", "unknown"));
        frames.event("Page.frameStartedNavigating", new JSONObject("{frameId:'top',navigationType:'historyDifferentDocument'}"));
        assertFalse(frames.staleRootResource("top", "unknown"));
    }

    @Test public void swapBackRestoresLocalOwnership() throws Exception {
        child(frames, "cross", "top", "https://cross.example/");
        assertFalse(frames.ids().contains("cross"));
        frames.event("Page.frameNavigated", new JSONObject("{frame:{id:'cross',parentId:'top',url:'https://news.example/child',loaderId:'back'}}"));
        assertTrue(frames.ids().contains("cross"));
        assertEquals("https://news.example/child", request("cross", "XHR").getString("originURL"));
    }
}
