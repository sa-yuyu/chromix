// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.host.NativeDevToolsBridge.DegradeReason;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockFrameFetchTest {
    static class Socket implements AdBlockBrowser.Connection {
        boolean closed;
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; }
        @Override public void upgrade() { }
        @Override public CompletableFuture<JSONObject> send(String method, JSONObject params, int timeout) {
            throw new AssertionError("Unexpected send");
        }
    }

    @Test public void reconnectKeepsLiveRoutesAndCoalescesAttempts() {
        var sockets = new ArrayList<Socket>();
        var browser = new AdBlockBrowser(true, ignored -> {
            Socket socket = new Socket();
            sockets.add(socket);
            return socket;
        });
        var first = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        var other = new AdBlockSession(2, () -> null, () -> null, null, null, null, null);
        var jobs = new ArrayList<Runnable>();
        try {
            browser.owners.put(first, "profile");
            browser.owners.put(other, "profile");
            browser.routes.put("child", (socket, message) -> {});
            var route = browser.routes.get("child");
            browser.connect(true, 0);
            browser.reconnect(jobs::add, 0);
            assertTrue(jobs.isEmpty());
            sockets.get(0).close();
            assertFalse(browser.owns("child", route));
            browser.reconnect(jobs::add, 1);
            browser.reconnect(jobs::add, 2);
            assertEquals(1, jobs.size());
            browser.release(first);
            jobs.remove(0).run();
            assertEquals(2, sockets.size());
            assertTrue(browser.owns("child", route));
            assertEquals(Set.of(other), browser.owners.keySet());
            assertNotEquals(new AdBlockRequests.RequestKey("child", "1", sockets.get(0)),
                    new AdBlockRequests.RequestKey("child", "1", sockets.get(1)));
            sockets.get(1).close();
            browser.reconnect(jobs::add, 3);
            browser.release(other);
            jobs.remove(0).run();
            assertEquals(2, sockets.size());
            assertTrue(browser.routes.isEmpty());
        } finally {
            first.loop.shutdownNow();
            other.loop.shutdownNow();
        }
    }

    @Test public void failedBrowserReconnectBacksOffThenRecovers() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var socket = new Socket();
        var browser = new AdBlockBrowser(false, ignored -> switch (attempts.incrementAndGet()) {
            case 1 -> socket;
            case 2 -> throw new java.io.IOException("offline");
            default -> new Socket();
        });
        var owner = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        try {
            browser.owners.put(owner, "profile");
            browser.connect(false, 0);
            socket.close();
            long now = System.nanoTime();
            browser.reconnect(Runnable::run, now);
            browser.reconnect(Runnable::run, now);
            assertEquals(2, attempts.get());
            browser.reconnect(Runnable::run, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
            assertEquals(3, attempts.get());
        } finally {
            browser.release(owner);
            owner.loop.shutdownNow();
        }
    }

    @Test public void firstOpenAndFallbackUpgradeFailuresKeepTheOwnerForRetry() {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var broken = new Socket() {
            @Override public void upgrade() { throw new IllegalStateException("no fallback"); }
        };
        var good = new Socket();
        var browser = new AdBlockBrowser(false, ignored -> switch (attempts.incrementAndGet()) {
            case 1 -> throw new java.io.IOException("offline");
            case 2 -> broken;
            default -> good;
        });
        var owner = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        try {
            browser.owners.put(owner, "profile");
            browser.connect(false, System.nanoTime());
            assertFalse(browser.connected());
            browser.reconnect(Runnable::run, System.nanoTime() + TimeUnit.SECONDS.toNanos(2));
            assertTrue(browser.connected());
            browser.connect(true, System.nanoTime());
            assertTrue(broken.closed);
            assertFalse(browser.connected());
            browser.reconnect(Runnable::run, System.nanoTime() + TimeUnit.SECONDS.toNanos(3));
            assertTrue(browser.connected());
            assertTrue(browser.fallback);
        } finally {
            browser.release(owner);
            owner.loop.shutdownNow();
        }
        assertTrue(good.closed);
    }

    @Test public void lastTabCanReleaseWhileConnectionIsOpening() throws Exception {
        var started = new CountDownLatch(1);
        var ready = new CountDownLatch(1);
        var socket = new Socket();
        var browser = new AdBlockBrowser(false, ignored -> {
            started.countDown();
            if (!ready.await(3, TimeUnit.SECONDS)) throw new TimeoutException();
            return socket;
        });
        var owner = new AdBlockSession(1, () -> null, () -> null, null, null, null, null);
        var worker = Executors.newSingleThreadExecutor();
        try {
            browser.owners.put(owner, "profile");
            var opening = worker.submit(() -> browser.connect(false, 0));
            assertTrue(started.await(2, TimeUnit.SECONDS));
            browser.release(owner);
            ready.countDown();
            opening.get(2, TimeUnit.SECONDS);
            assertTrue(socket.closed);
            assertFalse(browser.connected());
        } finally {
            ready.countDown();
            worker.shutdownNow();
            owner.loop.shutdownNow();
        }
    }

    @Test public void degradedInheritanceCoversFrameScriptsAndRequestsWithoutWorkers() throws Exception {
        assertEquals(List.of("Other"), types(AdBlockSession.needsFrameFallback(DegradeReason.NONE), false));
        for (DegradeReason reason : List.of(DegradeReason.FAILURE, DegradeReason.UNVERIFIED_BUILD,
                DegradeReason.UNSUPPORTED_ABI, DegradeReason.MISSING_ARM64_LIBRARY)) {
            assertTrue(reason.name(), types(AdBlockSession.needsFrameFallback(reason), false)
                    .containsAll(List.of("Script", "XHR")));
        }
    }

    @Test public void onlyWorkerTargetsActivateSubresourceInterception() throws Exception {
        var ids = AdBlockFrameFetch.workerIds(new JSONArray("""
                [{type:'page',targetId:'p'},{type:'shared_worker',targetId:''},
                 {type:'shared_worker',targetId:'w'},{type:'service_worker',targetId:'sw'}]
                """));
        assertEquals(Set.of("w"), ids);
        assertEquals(List.of("Other"), types(false, false));
        assertTrue(types(false, true).containsAll(List.of("Other", "XHR", "Script")));
        assertEquals(types(true, false), types(true, true));
        assertTrue(types(true, true).containsAll(List.of("Image", "Stylesheet", "XHR", "Script")));
    }

    private List<String> types(boolean fallback, boolean active) throws Exception {
        JSONArray patterns = AdBlockFrameFetch.patterns(fallback, active).getJSONArray("patterns");
        List<String> result = new ArrayList<>();
        for (int i = 0; i < patterns.length(); i++) result.add(patterns.getJSONObject(i).getString("resourceType"));
        return result;
    }

    @Test public void rejectedTimeoutRetriesOnlyLiveSessionsInSameProfile() {
        var owners = new LinkedHashMap<AdBlockSession, String>();
        for (int i = 0; i < 5; i++) {
            owners.put(new AdBlockSession(i, () -> null, () -> null, null, null, null, null),
                    i == 1 ? "private" : "normal");
        }
        var attempts = new ArrayList<Integer>();
        try {
            assertTrue(AdBlockFrameFetch.dispatch(owners, "normal", session -> {
                attempts.add(session.tabId);
                if (session.tabId == 0) session.loop.shutdown();
                session.loop.schedule(() -> {}, 1, TimeUnit.SECONDS).cancel(false);
                return true;
            }));
            assertEquals(List.of(0, 2), attempts);
            for (var owner : owners.keySet()) if (owner.tabId > 1) owner.closed = true;
            attempts.clear();
            assertFalse(AdBlockFrameFetch.dispatch(owners, "normal", session -> {
                attempts.add(session.tabId);
                session.loop.schedule(() -> {}, 1, TimeUnit.SECONDS);
                return true;
            }));
            assertEquals(List.of(0), attempts);
        } finally {
            for (var owner : owners.keySet()) owner.loop.shutdownNow();
        }
    }

    @Test public void newlyDiscoveredSharedWorkerOtherRequestEntersWorkerPath() {
        var calls = new ArrayList<String>();
        AdBlockFrameFetch.dispatchOtherAfterRefresh(
                false, () -> calls.add("route"),
                Set.of("sw-1"), "sw-1",
                () -> calls.add("worker"),
                () -> calls.add("allow"));
        assertEquals(List.of("worker"), calls);

        calls.clear();
        AdBlockFrameFetch.dispatchOtherAfterRefresh(
                true, () -> calls.add("route"),
                Set.of("sw-1"), "sw-1",
                () -> calls.add("worker"),
                () -> calls.add("allow"));
        assertEquals(List.of("route"), calls);

        calls.clear();
        AdBlockFrameFetch.dispatchOtherAfterRefresh(
                false, () -> calls.add("route"),
                Set.of("sw-2"), "sw-1",
                () -> calls.add("worker"),
                () -> calls.add("allow"));
        assertEquals(List.of("allow"), calls);
    }
}
