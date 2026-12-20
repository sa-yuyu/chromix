// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import org.json.JSONObject;

/** Live page registrations outlast a browser socket. Paused requests belong to one socket only. */
final class AdBlockBrowser {
    interface Connection {
        boolean isClosed();
        void close();
        void upgrade() throws Exception;
        CompletableFuture<JSONObject> send(String method, JSONObject params, int timeout);
        default void allow(String request) {
            send("Fetch.continueRequest", AdBlockCosmetics.object("requestId", request), 1500);
        }
    }

    interface Factory { Connection open(AdBlockBrowser browser) throws Exception; }

    private static AdBlockBrowser shared;
    final ConcurrentMap<AdBlockSession, String> owners = new ConcurrentHashMap<>();
    final ConcurrentMap<String, BiConsumer<Connection, JSONObject>> routes = new ConcurrentHashMap<>();
    private final Factory factory;
    volatile boolean fallback;
    private volatile Connection current;
    private final AtomicBoolean recovering = new AtomicBoolean();
    private int failures;
    private volatile long retryAt;

    AdBlockBrowser(boolean fallback, Factory factory) {
        this.fallback = fallback;
        this.factory = factory;
    }

    static AdBlockBrowser acquire(AdBlockSession owner, String profile, boolean fallback) {
        AdBlockBrowser browser;
        synchronized (AdBlockBrowser.class) {
            if (shared == null) shared = new AdBlockBrowser(fallback, AdBlockFrameFetch::new);
            browser = shared;
            browser.owners.put(owner, profile);
        }
        browser.connect(fallback, System.nanoTime());
        return browser;
    }

    void release(AdBlockSession owner) {
        synchronized (AdBlockBrowser.class) {
            if (owners.remove(owner) == null || !owners.isEmpty()) return;
            if (shared == this) shared = null;
            routes.clear();
        }
        Connection socket = current;
        if (socket != null) socket.close();
    }

    boolean connected() {
        Connection socket = current;
        return socket != null && !socket.isClosed();
    }

    boolean owns(String frame, BiConsumer<Connection, JSONObject> route) {
        return connected() && routes.get(frame) == route;
    }

    private boolean due(long now) {
        long deadline = retryAt;
        return deadline == 0 || now - deadline >= 0;
    }

    // Called by the existing per-tab tick. Only one background job serves all owners.
    void reconnect(Executor executor, long now) {
        if (connected() || owners.isEmpty() || !due(now) || !recovering.compareAndSet(false, true)) return;
        try {
            executor.execute(() -> {
                try { connect(false, now); }
                finally { recovering.set(false); }
            });
        } catch (RejectedExecutionException stopped) { recovering.set(false); }
    }

    // Only setup threads take this lock. Releasing the last tab never waits for CDP.
    synchronized void connect(boolean requireFallback, long now) {
        boolean upgrade = requireFallback && !fallback;
        fallback |= requireFallback;
        if (!due(now) || owners.keySet().stream().noneMatch(owner -> !owner.closed)) return;
        Connection next = current;
        try {
            if (connected()) {
                if (upgrade) next.upgrade();
                return;
            }
            // Chrome 159 binds a Worker to its loader factory at creation. Enumerating
            // pre-existing targets here cannot attach them to the replacement socket.
            next = factory.open(this);
            synchronized (AdBlockBrowser.class) {
                if (!owners.isEmpty() && !next.isClosed()) {
                    current = next;
                    failures = 0;
                    retryAt = 0;
                    return;
                }
            }
        } catch (Exception unavailable) {
            if (unavailable instanceof InterruptedException) Thread.currentThread().interrupt();
        }
        if (next != null) next.close();
        current = null;
        retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(1L << failures);
        failures = Math.min(failures + 1, 5);
    }
}
