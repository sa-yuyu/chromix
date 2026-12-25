// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.RecordingCdp;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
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
            r.pause("early");
            r.pastDeadline();
            assertEquals(1, r.owner.failOpenRequests);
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
                r.filtering.waitingForTree = 1;
                for (int i = 0; i < AdBlockRequests.MATCH_LIMIT - 1; i++) r.pause("id" + i);
                assertTrue(r.filtering.full());
                r.pause("overflow");
                assertEquals(1, r.owner.failOpenRequests);
                r.filtering.forgetRequests("s");
                assertFalse(r.filtering.full());
                r.pause("last");
                r.filtering.close();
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
                r.owner.rootFrames.event("Network.requestWillBeSent", new JSONObject(
                        "{requestId:'old-net',frameId:'top',loaderId:'topL',type:'Script'}"));
                r.filtering.paused("", new JSONObject(
                        "{requestId:'old-req',networkId:'old-net',frameId:'top',resourceType:'Script',"
                                + "request:{url:'https://old.test/beacon.js',method:'GET'}}"), null, null);
                assertEquals(0, r.wire.writes.get());
                r.owner.rootFrames.event("Page.frameNavigated", new JSONObject(
                        "{frame:{id:'top',url:'https://next.test/',loaderId:'topL2'}}"));
                r.filtering.resumeEarlyResources("navigation");
                return null;
            }).get(2, TimeUnit.SECONDS);
            r.pastDeadline();
            assertEquals(1, r.wire.writes.get());
            assertEquals(0, r.owner.failOpenRequests);
            assertTrue(r.log.recent(ModuleLog.Source.ADBLOCK).isEmpty());
        }
    }
}
