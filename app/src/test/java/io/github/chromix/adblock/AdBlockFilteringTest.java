// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.RecordingCdp;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockFilteringTest {
    private static final class Remote implements AutoCloseable {
        final RecordingCdp wire = new RecordingCdp();
        final ModuleLog log = new ModuleLog();
        final AdBlockSession owner = new AdBlockSession(1, () -> null, JSONObject::new, log, null, null, null);
        final AdBlockFiltering filtering = new AdBlockFiltering(owner);
        final AdBlockSession.FrameTarget child;
        Remote() throws Exception {
            log.recording(true);
            owner.cdp = wire.client;
            owner.rootFrames.tree(new JSONObject("{frame:{id:'top',url:'https://top.test/',loaderId:'topL'}}"));
            child = owner.new FrameTarget("s", owner.rootFrames, "remote", null);
            owner.children.put("s", child);
        }
        void pause(String id) throws Exception {
            filtering.paused("s", new JSONObject("{frameId:'remote',resourceType:'Script',"
                    + "request:{url:'https://cdn.test/blocked.js'}}").put("requestId", id), child, null);
        }
        void tree() throws Exception {
            child.frames.tree(new JSONObject("{frame:{id:'remote',parentId:'top',loaderId:'L',url:'https://frame.test/'}}"));
            child.treeReady = true;
            filtering.resumeEarlyResources("tree");
        }
        List<ModuleLog.Entry> entries() {
            return log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 10);
        }
        void assertWrites(int expected) throws Exception {
            // The writer is serial. A final marker ensures every earlier release has flushed.
            var marker = new CountDownLatch(1);
            wire.client.commandAsync("", "Page.getFrameTree", new JSONObject(), 1500, false, marker::countDown);
            assertTrue(marker.await(2, TimeUnit.SECONDS));
            assertEquals(expected + 1, wire.writes.get());
        }
        void pastDeadline() throws Exception {
            owner.loop.schedule(() -> {}, AdBlockFrames.EARLY_RESOURCE_MS + 10, TimeUnit.MILLISECONDS)
                    .get(2, TimeUnit.SECONDS);
            assertNull(owner.failure);
        }
        @Override public void close() {
            filtering.close();
            owner.close();
            owner.awaitClosed();
        }
    }

    @Test public void reusedKeyAndDetailsKeepTheirOwnTimeoutAfterLoaderArrives() throws Exception {
        try (Remote r = new Remote(); var timers = new ManualResourceTimers()) {
            var early = new AdBlockEarlyResources(r.owner, timers);
            var key = new RequestKey("s", "r", null);
            var details = new JSONObject("{url:'https://cdn.test/a.js',type:'script'}");
            assertTrue(early.defer(key, r.child, "remote", "n", "", details, ""));
            assertTrue(early.defer(key, r.child, "remote", "n", "", details, ""));
            assertEquals(1, timers.callbacks.size());
            early.onNetworkEnded("", "n");
            assertEquals(1, early.size());
            early.onNetworkEnded("s", "n");
            assertTrue(timers.timers.get(0).isCancelled());
            assertEquals(0, early.size());

            assertTrue(early.defer(key, r.child, "remote", "n", "", details, ""));
            r.child.frames.event("Network.requestWillBeSent", new JSONObject(
                    "{requestId:'n',frameId:'remote',loaderId:'L',type:'Script'}"));
            early.resume("network", r.filtering);
            timers.callbacks.get(0).run();
            assertEquals(2, timers.callbacks.size());
            assertTrue(early.contains(key));
            assertFalse(timers.timers.get(1).isCancelled());
            assertEquals(0, r.owner.failOpenRequests);
            timers.callbacks.get(1).run();
            timers.callbacks.get(1).run();
            early.onNetworkEnded("s", "n");
            assertEquals(0, early.size());
            assertEquals(1, r.owner.failOpenRequests);
            assertTrue(r.entries().isEmpty());
            r.assertWrites(2);
        }
    }

    @Test public void lateLoaderBindsTheFirstTreeAndRetiresTheOriginalTimer() throws Exception {
        for (String loader : List.of("L", "other")) {
            try (Remote r = new Remote(); var timers = new ManualResourceTimers()) {
                var early = new AdBlockEarlyResources(r.owner, timers);
                var key = new RequestKey("s", "r", null);
                var details = new JSONObject("{url:'https://cdn.test/a.js',type:'script'}");
                assertTrue(early.defer(key, r.child, "remote", "n", "", details, ""));
                r.child.frames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'n',frameId:'remote',type:'Script'}").put("loaderId", loader));
                early.resume("network", r.filtering);
                // A subsequent Network event must not replace the loader captured while waiting.
                r.child.frames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'n',frameId:'remote',type:'Script',loaderId:'L'}"));
                early.resume("network", r.filtering);
                r.tree();
                early.resume("tree", r.filtering);
                assertEquals(0, early.size());
                assertEquals(1, timers.callbacks.size());
                assertTrue(timers.timers.get(0).isCancelled());
                timers.callbacks.get(0).run();
                early.resume("tree", r.filtering);
                assertEquals("L".equals(loader) ? 1 : 0, r.entries().size());
                assertEquals("L".equals(loader) ? 0 : 1, r.owner.failOpenRequests);
                r.assertWrites(1);
            }
        }
    }

    @Test public void rootAndChildWithSameIdsDrainIndependentlyDespiteLateTimers() throws Exception {
        try (Remote r = new Remote(); var timers = new ManualResourceTimers()) {
            var early = new AdBlockEarlyResources(r.owner, timers);
            var child = new RequestKey("s", "r", null);
            var root = new RequestKey("", "r", null);
            var details = new JSONObject("{url:'https://cdn.test/a.js',type:'script'}");
            assertTrue(early.defer(child, r.child, "remote", "n", "", details, ""));
            r.owner.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                    "{requestId:'nav2',frameId:'top',loaderId:'topL2',type:'Document'}"));
            assertTrue(early.defer(root, null, "top", "n", "", details, ""));
            early.forget("s");
            assertTrue(timers.timers.get(0).isCancelled());
            assertFalse(timers.timers.get(1).isCancelled());
            assertEquals(1, early.size());
            early.onNetworkEnded("", "n");
            assertTrue(timers.timers.get(1).isCancelled());
            assertTrue(early.defer(root, null, "top", "n", "", details, ""));
            timers.callbacks.get(1).run();
            assertTrue(early.contains(root));
            early.close();
            early.close();
            assertTrue(timers.timers.get(2).isCancelled());
            timers.callbacks.forEach(Runnable::run);
            assertEquals(0, early.size());
            assertEquals(0, r.owner.failOpenRequests);
            r.assertWrites(1);
        }
    }

    @Test public void rejectedEarlyTimeoutLeavesNoReservation() throws Exception {
        try (Remote r = new Remote(); var timers = new ManualResourceTimers()) {
            var early = new AdBlockEarlyResources(r.owner, timers);
            timers.shutdown();
            assertThrows(RejectedExecutionException.class, () -> early.defer(
                    new RequestKey("s", "r", null), r.child, "remote", "", "",
                    new JSONObject("{url:'https://cdn.test/a.js'}"), ""));
            assertEquals(0, early.size());
            early.close();
            r.assertWrites(0);
        }
    }

    @Test public void firstRemoteScriptWaitsForItsOwnFrameEvenWithoutNetworkId() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.loop.submit(() -> {
                r.pause("r");
                r.pause("r");
                assertTrue(r.entries().isEmpty());
                r.tree();
                r.filtering.resumeEarlyResources("tree");
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertEquals(1, r.entries().size());
            assertTrue(r.entries().get(0).details().contains("frame.test"));
            assertTrue(r.entries().get(0).details().contains("top.test"));
            assertEquals(1, r.wire.writes.get());
        }
    }

    @Test public void remoteTreeFirstMatchesWithoutWaitingAndExpiredPauseIsNotReplayed() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.generation = 1;
            r.pause("early");
            r.pastDeadline();
            assertEquals(1, r.owner.failOpenRequests);
            var warnings = r.log.recent(ModuleLog.Source.ADBLOCK);
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).context().contains("reason=document_timeout"));
            assertTrue(warnings.get(0).context().contains("target=child wait=tree network=false"));
            assertTrue(r.entries().isEmpty());
            r.tree();
            assertTrue(r.entries().isEmpty());
            r.pause("late");
            assertEquals(1, r.entries().size());
            r.pastDeadline();
            assertEquals(2, r.wire.writes.get());
        }
    }

    @Test public void remoteCapacityIsSharedAndDetachOrCloseCancelsTimers() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.generation = 1;
            r.owner.loop.submit(() -> {
                var socket = new RecordingSocket();
                var key = new AdBlockRequests.RequestKey("s", "browser", socket);
                r.filtering.initial.await(key, r.child.frames, () -> fail("closed request resumed"));
                assertTrue(r.filtering.contains(key));
                for (int i = 0; i < AdBlockRequests.MATCH_LIMIT - 1; i++) r.pause("id" + i);
                assertTrue(r.filtering.full());
                r.pause("overflow");
                assertEquals(1, r.owner.failOpenRequests);
                r.filtering.forgetRequests("s");
                assertFalse(r.filtering.full());
                r.pause("last");
                r.filtering.close();
                assertFalse(r.filtering.contains(key));
                assertEquals(List.of("Fetch.continueRequest"), socket.methods);
                r.tree();
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertTrue(r.entries().isEmpty());
            assertEquals(1, r.wire.writes.get());
            var warnings = r.log.recent(ModuleLog.Source.ADBLOCK);
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).context().contains("reason=queue_full"));
            assertTrue(warnings.get(0).context().contains("early=" + (AdBlockRequests.MATCH_LIMIT - 1)));
            assertTrue(warnings.get(0).context().contains("tree=1"));
        }
    }

    @Test public void parentNavigationReleasesAndReplacedTargetDropsOldPause() throws Exception {
        try (Remote r = new Remote()) {
            r.pause("stale");
            r.owner.rootFrames.event("Page.frameNavigated", new JSONObject(
                    "{frame:{id:'top',url:'https://next.test/',loaderId:'L2'}}"));
            r.filtering.resumeEarlyResources("navigation");
            r.tree();
            assertTrue(r.entries().isEmpty());
            r.pastDeadline();
            assertEquals(1, r.wire.writes.get());
        }
        try (Remote r = new Remote()) {
            r.pause("old");
            r.owner.children.put("s", r.owner.new FrameTarget("s", r.owner.rootFrames, "remote", null));
            r.tree();
            r.pastDeadline();
            assertEquals(0, r.wire.writes.get());
            assertTrue(r.entries().isEmpty());
        }
    }

    private static final class RecordingSocket extends AdBlockFrameFetchTest.Socket {
        final List<String> methods = new ArrayList<>();
        final CountDownLatch sent = new CountDownLatch(1);
        @Override public CompletableFuture<JSONObject> send(String method, JSONObject params, int timeout) {
            methods.add(method);
            sent.countDown();
            return CompletableFuture.completedFuture(new JSONObject());
        }
    }

    @Test public void browserPauseResumesOnceWithItsOwnTreeOrReleasesOnDetach() throws Exception {
        for (boolean ready : new boolean[]{true, false}) {
            try (Remote r = new Remote()) {
                var socket = new RecordingSocket();
                r.owner.browser = new AdBlockBrowser(true, ignored -> socket);
                r.owner.browser.owners.put(r.owner, "");
                r.owner.browser.connect(true, 0);
                r.owner.browser.routes.put("remote", r.child.route);
                var pause = new JSONObject("{requestId:'r',frameId:'remote',resourceType:'Script',"
                        + "request:{url:'https://cdn.test/early.js',method:'GET'}}");
                // Enqueue the tree or detach before the page loop can start the timeout.
                r.owner.loop.submit(() -> {
                    r.child.browserRequest(socket, pause);
                    r.child.browserRequest(socket, pause);
                    return r.owner.loop.submit(() -> {
                        assertEquals(1, r.owner.observedRequests);
                        assertTrue(socket.methods.isEmpty());
                        if (ready) r.child.initialTree(new JSONObject(
                                "{frame:{id:'remote',parentId:'top',loaderId:'L',url:'https://frame.test/'}}"));
                        r.child.detached();
                        r.child.closeTarget(null);
                        return null;
                    });
                }).get(2, TimeUnit.SECONDS).get(2, TimeUnit.SECONDS);
                assertEquals(List.of("Fetch.continueRequest"), socket.methods);
                assertEquals(ready ? 1 : 0, r.entries().size());
                if (ready) {
                    assertTrue(r.entries().get(0).details().contains("frame.test"));
                    assertTrue(r.entries().get(0).details().contains("top.test"));
                }
            }
        }
    }

    @Test public void skipMatchAllowsUnsupportedAndEmptyOriginWithoutEngine() throws Exception {
        assertEquals("unsupported", AdBlockFiltering.skipMatch(
                new JSONObject().put("type", "unsupported").put("originURL", "https://a.test/")).reason());
        assertEquals("no-origin", AdBlockFiltering.skipMatch(
                new JSONObject().put("type", "script").put("originURL", "")).reason());
        assertEquals("unsupported", AdBlockFiltering.skipMatch(
                new JSONObject().put("type", AdBlockFrames.subresourceType("Preflight", "unsupported"))
                        .put("originURL", "https://a.test/")).reason());
        assertEquals("unsupported", AdBlockFiltering.skipMatch(
                new JSONObject().put("type", AdBlockFrames.subresourceType("Manifest", "unsupported"))
                        .put("originURL", "https://a.test/")).reason());
        assertNull(AdBlockFiltering.skipMatch(
                new JSONObject().put("type", "script").put("originURL", "https://a.test/")));
    }

    @Test public void matchAllowsUnsupportedAndEmptyOriginRequestsAndLogsReason() throws Exception {
        ModuleLog log = new ModuleLog();
        log.recording(true);
        JSONObject config = new JSONObject().put("enabled", true);
        AdBlockCounts counts = new AdBlockCounts(new AdBlockCounts.Store() {
            @Override public long add(long delta) { return delta; }
            @Override public void close() {}
        }, err -> {});
        AdBlockSession session = new AdBlockSession(1, () -> null, () -> config, log, counts.new Tab(),
                new AdBlockPageLog(), (u, s, a) -> CompletableFuture.completedFuture(new JSONObject()));
        try {
            session.rootFrames.tree(new JSONObject(
                    "{frame:{id:'root',url:'https://a.test/',loaderId:'L1'}}"));
            AdBlockFiltering filtering = new AdBlockFiltering(session);

            // Empty originURL (e.g. navigating/opaque/loader-mismatched child frame)
            RecordingSocket socket1 = new RecordingSocket();
            JSONObject noOrigin = new JSONObject()
                    .put("url", "https://cdn.test/a.js")
                    .put("method", "GET")
                    .put("originURL", "")
                    .put("topURL", "https://a.test/")
                    .put("type", "script");
            session.dispatch(() -> filtering.match(
                    new AdBlockRequests.RequestKey("child", "r1", socket1),
                    session.rootFrames, "n1", "child", false, noOrigin, ""));
            assertTrue(socket1.sent.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("Fetch.continueRequest"), socket1.methods);

            // Unsupported resource type (Preflight / Manifest)
            RecordingSocket socket2 = new RecordingSocket();
            JSONObject unsupported = new JSONObject()
                    .put("url", "https://cdn.test/api")
                    .put("method", "OPTIONS")
                    .put("originURL", "https://a.test/")
                    .put("topURL", "https://a.test/")
                    .put("type", "unsupported");
            session.dispatch(() -> filtering.match(
                    new AdBlockRequests.RequestKey("child", "r2", socket2),
                    session.rootFrames, "n2", "child", false, unsupported, ""));
            assertTrue(socket2.sent.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("Fetch.continueRequest"), socket2.methods);

            // Wait for match() to enqueue send completion callbacks, then drain those callbacks.
            CompletableFuture<Void> flushed = new CompletableFuture<>();
            session.dispatch(() -> session.dispatch(() -> flushed.complete(null)));
            flushed.get(2, TimeUnit.SECONDS);
            assertEquals(2, session.confirmedRequests);
            assertEquals(0, session.failOpenRequests);
            var entries = log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 10);
            StringBuilder allDetails = new StringBuilder();
            for (var entry : entries) allDetails.append(entry.details()).append('\n');
            assertTrue(allDetails.toString().contains("缺少来源文档"));
            assertTrue(allDetails.toString().contains("不支持的请求类型"));
        } finally {
            session.close();
            session.loop.shutdownNow();
            counts.close();
        }
    }

    @Test public void earlyResourcesStillDeferScriptButNotUnsupported() throws Exception {
        ModuleLog log = new ModuleLog();
        log.recording(true);
        JSONObject config = new JSONObject().put("enabled", true);
        AdBlockCounts counts = new AdBlockCounts(new AdBlockCounts.Store() {
            @Override public long add(long delta) { return delta; }
            @Override public void close() {}
        }, err -> {});
        AdBlockSession session = new AdBlockSession(1, () -> null, () -> config, log, counts.new Tab(),
                new AdBlockPageLog(), (u, s, a) -> CompletableFuture.completedFuture(new JSONObject()));
        try {
            session.rootFrames.tree(new JSONObject(
                    "{frame:{id:'root',url:'https://a.test/',loaderId:'L1'}}"));
            session.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                    "{requestId:'doc2',frameId:'root',loaderId:'L2',type:'Document'}"));
            AdBlockFiltering filtering = new AdBlockFiltering(session);

            // Non-unsupported subresource during root navigation should defer into earlyResources.
            JSONObject scriptPause = new JSONObject()
                    .put("requestId", "req-script")
                    .put("networkId", "net-script")
                    .put("frameId", "root")
                    .put("resourceType", "Script")
                    .put("request", new JSONObject().put("url", "https://a.test/app.js").put("method", "GET"));
            filtering.paused("", scriptPause, null, null);
            assertFalse(filtering.contains(new AdBlockRequests.RequestKey("", "req-script", null)));
            assertEquals(1, session.observedRequests);
            assertEquals(0, log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 10).size());

            // Unsupported resource type bypasses early deferral and enters match() immediately.
            JSONObject preflightPause = new JSONObject()
                    .put("requestId", "req-preflight")
                    .put("networkId", "net-preflight")
                    .put("frameId", "root")
                    .put("resourceType", "Preflight")
                    .put("request", new JSONObject().put("url", "https://a.test/api").put("method", "OPTIONS"));
            filtering.paused("", preflightPause, null, null);
            assertEquals(2, session.observedRequests);
            assertEquals(1, log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 10).size());
            filtering.close();
        } finally {
            session.close();
            session.loop.shutdownNow();
            counts.close();
        }
    }

    @Test public void staleRootEarlyResourceReleasesImmediatelyAfterNewCommitWithoutTimeout() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.generation = 1;
            r.owner.loop.submit(() -> {
                r.owner.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'nav2',frameId:'top',loaderId:'topL2',type:'Document'}"));
                // Fetch pauses before Network.requestWillBeSent arrives.
                r.filtering.paused("", new JSONObject(
                        "{requestId:'old-req',networkId:'old-net',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://old.test/beacon.js',method:'GET'}}"), null, null);
                assertEquals(0, r.wire.writes.get());
                r.owner.rootFrames.event("Page.frameNavigated", new JSONObject(
                        "{frame:{id:'top',url:'https://next.test/',loaderId:'topL2'}}"));
                r.filtering.resumeEarlyResources("navigation");
                assertEquals(0, r.wire.writes.get());
                r.owner.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'old-net',frameId:'top',loaderId:'topL',type:'Script'}"));
                r.filtering.resumeEarlyResources("network");
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertEquals(1, r.wire.writes.get());
            assertEquals(0, r.owner.failOpenRequests);
            assertTrue(r.log.recent(ModuleLog.Source.ADBLOCK).isEmpty());
        }
    }

    @Test public void outgoingRootResourceMatchesImmediatelyDuringSlowNavigation() throws Exception {
        RecordingCdp wire = new RecordingCdp();
        ModuleLog log = new ModuleLog();
        log.recording(true);
        JSONObject config = new JSONObject().put("enabled", true)
                .put("disabledSites", new org.json.JSONArray().put("top.test"));
        AdBlockCounts counts = new AdBlockCounts(new AdBlockCounts.Store() {
            @Override public long add(long delta) { return delta; }
            @Override public void close() {}
        }, err -> {});
        AdBlockSession session = new AdBlockSession(1, () -> null, () -> config, log, counts.new Tab(),
                new AdBlockPageLog(), (u, s, a) -> CompletableFuture.completedFuture(new JSONObject()));
        try {
            session.cdp = wire.client;
            session.generation = 1;
            AdBlockFiltering filtering = new AdBlockFiltering(session);
            session.rootFrames.tree(new JSONObject("{frame:{id:'top',url:'https://top.test/',loaderId:'topL'}}"));
            session.loop.submit(() -> {
                session.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'nav2',frameId:'top',loaderId:'topL2',type:'Document'}"));
                // Order A: Network arrives before Fetch.
                session.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'old-net-1',frameId:'top',loaderId:'topL',type:'Script'}"));
                filtering.paused("", new JSONObject(
                        "{requestId:'old-req-1',networkId:'old-net-1',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://old.test/a.js',method:'GET'}}"), null, null);
                // Order B: Fetch arrives before Network.
                filtering.paused("", new JSONObject(
                        "{requestId:'old-req-2',networkId:'old-net-2',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://old.test/b.js',method:'GET'}}"), null, null);
                assertEquals(1, log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 10).size());
                session.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'old-net-2',frameId:'top',loaderId:'topL',type:'Script'}"));
                filtering.resumeEarlyResources("network");
                return null;
            }).get(2, TimeUnit.SECONDS);
            // Verify decide() keeps the site-exception reason (not document-changed) while nav2 is pending.
            RecordingSocket socket = new RecordingSocket();
            session.loop.submit(() -> {
                JSONObject outgoingDetails = session.rootFrames.request(new JSONObject(
                        "{frameId:'top',networkId:'old-net-1',resourceType:'Script',"
                                + "request:{url:'https://old.test/c.js',method:'GET'}}"));
                filtering.match(
                        new AdBlockRequests.RequestKey("", "old-req-3", socket),
                        session.rootFrames, "old-net-1", "top", false, outgoingDetails, "");
                return null;
            }).get(2, TimeUnit.SECONDS);
            assertTrue(socket.sent.await(2, TimeUnit.SECONDS));
            assertEquals(List.of("Fetch.continueRequest"), socket.methods);
            CompletableFuture<Void> flushed = new CompletableFuture<>();
            session.dispatch(() -> session.dispatch(() -> flushed.complete(null)));
            flushed.get(2, TimeUnit.SECONDS);
            session.loop.schedule(() -> {}, AdBlockFrames.EARLY_RESOURCE_MS + 10, TimeUnit.MILLISECONDS)
                    .get(2, TimeUnit.SECONDS);
            var entries = log.query(ModuleLog.Source.ADBLOCK, null, ModuleLog.Kind.REQUEST, "", 0, 10);
            assertEquals(3, entries.size());
            boolean sawSiteException = false;
            for (var entry : entries) {
                assertTrue(entry.details().contains("top.test"));
                assertFalse(entry.details().contains("页面已变化"));
                if (entry.details().contains("本站已设为例外")) sawSiteException = true;
            }
            assertTrue(sawSiteException);
            assertEquals(0, session.failOpenRequests);
            assertEquals(0, log.counts(ModuleLog.Source.ADBLOCK).warnings());
            filtering.close();
        } finally {
            session.close();
            session.awaitClosed();
            counts.close();
        }
    }

    @Test public void rootDocumentTimeoutRecordsDiagnosticFields() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.generation = 1;
            r.owner.loop.submit(() -> {
                r.owner.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'nav2',frameId:'top',loaderId:'topL2',type:'Document'}"));
                r.filtering.paused("", new JSONObject(
                        "{requestId:'unknown-req',networkId:'unknown-net',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://unknown.test/a.js',method:'GET'}}"), null, null);
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertEquals(1, r.owner.failOpenRequests);
            var warnings = r.log.recent(ModuleLog.Source.ADBLOCK);
            assertEquals(1, warnings.size());
            assertTrue(warnings.get(0).context().contains("reason=document_timeout"));
            assertTrue(warnings.get(0).context().contains("target=root wait=navigating network=false"));
        }
    }

    @Test public void settledOpaqueRootReleasesUnknownEarlyResourceWithoutTimeout() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.generation = 1;
            r.owner.loop.submit(() -> {
                r.owner.rootFrames.event("Page.frameStartedNavigating", new JSONObject(
                        "{frameId:'top',navigationType:'historyDifferentDocument'}"));
                r.filtering.paused("", new JSONObject(
                        "{requestId:'opaque-req',networkId:'opaque-net',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://ads.test/a.js',method:'GET'}}"), null, null);
                assertEquals(0, r.wire.writes.get());
                r.owner.rootFrames.event("Page.frameNavigated", new JSONObject(
                        "{frame:{id:'top',url:'about:blank',loaderId:'topL2',securityOrigin:'://'}}"));
                r.filtering.resumeEarlyResources("navigation");
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertEquals(1, r.wire.writes.get());
            assertEquals(0, r.owner.failOpenRequests);
            assertTrue(r.log.recent(ModuleLog.Source.ADBLOCK).isEmpty());
        }
    }

    @Test public void canceledEarlyResourceReleasesWithoutTimeout() throws Exception {
        try (Remote r = new Remote()) {
            r.owner.generation = 1;
            r.owner.loop.submit(() -> {
                r.owner.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'nav2',frameId:'top',loaderId:'topL2',type:'Document'}"));
                r.filtering.paused("", new JSONObject(
                        "{requestId:'old-req',networkId:'old-net',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://old.test/a.js',method:'GET'}}"), null, null);
                assertEquals(0, r.wire.writes.get());
                r.owner.rootFrames.event("Network.loadingFailed", new JSONObject("{requestId:'old-net'}"));
                r.filtering.onNetworkEnded("", "old-net");
                r.filtering.resumeEarlyResources("network");
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertEquals(1, r.wire.writes.get());
            assertEquals(0, r.owner.failOpenRequests);
            assertTrue(r.log.recent(ModuleLog.Source.ADBLOCK).isEmpty());
        }
    }
}
