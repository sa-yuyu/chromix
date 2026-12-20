// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.ModuleLog;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockFilteringTest {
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
}
