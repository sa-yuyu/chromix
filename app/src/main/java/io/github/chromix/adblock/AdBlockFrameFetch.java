// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.RemoteUrls;
import io.github.chromix.core.CdpClient;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;

/** One browser interceptor for shared workers and the remote-frame fallback. */
final class AdBlockFrameFetch implements AdBlockBrowser.Connection {
    private static final List<String> TYPES = List.of("Script", "XHR", "Image", "Stylesheet", "Font", "Media", "Ping", "Other");
    private final AdBlockBrowser browser;
    private volatile Set<String> workers = Set.of();
    private volatile long checkedAt;
    record Worker(String profile, String url) {
        static Worker read(String frame, JSONObject info) {
            if (frame.isEmpty() || info == null || !frame.equals(info.optString("targetId"))
                    || !"shared_worker".equals(info.optString("type"))) return null;
            String profile = info.optString("browserContextId");
            String url = info.optString("url");
            return profile.isEmpty() || RemoteUrls.webUri(url) == null ? null : new Worker(profile, url);
        }

        boolean accepts(String context, JSONObject config) {
            return profile.equals(context) && config != null && config.optBoolean("enabled")
                    && AdBlockService.siteEnabled(config, RemoteUrls.site(url));
        }
    }

    private final AtomicInteger lookups = new AtomicInteger();
    private final AtomicInteger matching = new AtomicInteger();
    private final CdpClient client;

    AdBlockFrameFetch(AdBlockBrowser browser) throws Exception {
        this.browser = browser;
        client = CdpClient.browser(this::event, ignored -> {});
        try {
            client.commandAsync("Fetch.enable", patterns(browser.fallback, false), 2000).get(3, TimeUnit.SECONDS);
        } catch (Exception error) { client.close(); throw error; }
    }

    @Override public boolean isClosed() { return client.isClosed(); }
    @Override public void close() { client.close(); }
    @Override public CompletableFuture<JSONObject> send(String method, JSONObject params, int timeout) {
        return client.commandAsync(method, params, timeout);
    }

    static JSONObject patterns(boolean fallback, boolean active) {
        JSONArray patterns = new JSONArray();
        for (String type : fallback ? TYPES : active ? List.of("Other", "XHR", "Script") : List.of("Other")) {
            patterns.put(AdBlockCosmetics.object("resourceType", type, "urlPattern", "http*"));
        }
        return AdBlockCosmetics.object("patterns", patterns);
    }

    // Serialize this one-way upgrade with the reader's worker pattern updates.
    @Override public void upgrade() throws Exception {
        CompletableFuture<JSONObject> change;
        synchronized (this) { change = send("Fetch.enable", patterns(true, false), 1500); }
        change.get(2, TimeUnit.SECONDS);
    }

    static boolean covers(String type) {
        // Chromium maps both Fetch and XHR to Blink's kXhr.
        return TYPES.contains(type) || "Fetch".equals(type);
    }

    private void event(JSONObject message) {
        if (!"Fetch.requestPaused".equals(message.optString("method"))) return;
        JSONObject params = message.optJSONObject("params");
        if (params == null) return;
        String frame = params.optString("frameId");
        String type = params.optString("resourceType");
        String request = params.optString("requestId");
        BiConsumer<AdBlockBrowser.Connection, JSONObject> route = browser.routes.get(frame);
        if ("Other".equals(type) && !workers.contains(frame)) {
            // Chrome 159 reports the SharedWorker entry script on its creator as Other.
            // Install the subresource patterns before letting that script start.
            refreshWorkers(() -> dispatchOtherAfterRefresh(
                    route != null && browser.owns(frame, route),
                    () -> route.accept(this, params),
                    workers, frame,
                    () -> lookupWorker(frame, request, params),
                    () -> allow(request)));
            return;
        }
        if (route != null && covers(type)) {
            route.accept(this, params);
            return;
        }
        Set<String> current = workers;
        if (!current.isEmpty() && System.nanoTime() - checkedAt >= TimeUnit.SECONDS.toNanos(1)) {
            checkedAt = System.nanoTime();
            refreshWorkers(() -> {});
        }
        if (!current.contains(frame) || !covers(type)) {
            allow(request);
            return;
        }
        lookupWorker(frame, request, params);
    }

    static void dispatchOtherAfterRefresh(boolean ownsRoute, Runnable routeAction, Set<String> workers,
                                          String frame, Runnable workerAction, Runnable allowAction) {
        if (ownsRoute) routeAction.run();
        else if (workers.contains(frame)) workerAction.run();
        else allowAction.run();
    }

    private void lookupWorker(String frame, String request, JSONObject params) {
        if (lookups.incrementAndGet() > 128) {
            lookups.decrementAndGet();
            allow(request);
            return;
        }
        client.commandAsync("Target.getTargetInfo", AdBlockCosmetics.object("targetId", frame), 500, false)
                .whenComplete((reply, error) -> {
                    lookups.decrementAndGet();
                    if (client.isClosed()) return;
                    Worker worker = error == null ? Worker.read(frame, reply.optJSONObject("targetInfo")) : null;
                    if (worker == null) allow(request);
                    else workerRequest(worker, params);
                });
    }

    // Persistent discovery forces page agents to be created before noopener registration.
    // Keep only opaque IDs from a filtered snapshot. Resolve the live URL/profile on use.
    static Set<String> workerIds(JSONArray targets) {
        Set<String> result = new HashSet<>();
        for (int i = 0; i < targets.length(); i++) {
            JSONObject info = targets.optJSONObject(i);
            if (info != null && "shared_worker".equals(info.optString("type"))
                    && !info.optString("targetId").isEmpty()) result.add(info.optString("targetId"));
        }
        return result;
    }

    private void refreshWorkers(Runnable resume) {
        if (lookups.incrementAndGet() > 128) {
            lookups.decrementAndGet();
            resume.run();
            return;
        }
        JSONArray filter = new JSONArray().put(AdBlockCosmetics.object("type", "shared_worker"))
                .put(AdBlockCosmetics.object("exclude", true));
        client.commandAsync("Target.getTargets", AdBlockCosmetics.object("filter", filter), 500, false)
                .whenComplete((reply, error) -> {
                    lookups.decrementAndGet();
                    if (client.isClosed()) return;
                    JSONArray targets = error == null ? reply.optJSONArray("targetInfos") : null;
                    if (targets != null) updateWorkers(workerIds(targets));
                    // The CDP writer sends pattern changes before this continuation.
                    resume.run();
                });
    }

    private synchronized void updateWorkers(Set<String> ids) {
        boolean wasActive = !workers.isEmpty();
        workers = ids;
        checkedAt = System.nanoTime();
        boolean active = !ids.isEmpty();
        if (browser.fallback || active == wasActive) return;
        client.commandAsync("Fetch.enable", patterns(false, active), 1500)
                .whenComplete((reply, error) -> { if (error != null) client.close(); });
    }

    // A shared worker has no unique tab. Only borrow a live profile's engine,
    // never its document, temporary bypasses, per-tab counts or log.
    private void workerRequest(Worker worker, JSONObject params) {
        String id = params.optString("requestId");
        if (matching.incrementAndGet() > 128) {
            matching.decrementAndGet();
            allow(id);
            return;
        }
        try {
            JSONObject request = params.getJSONObject("request");
            String type = AdBlockFrames.subresourceType(params.optString("resourceType"), "other");
            JSONObject details = AdBlockCosmetics.object("url", request.getString("url"),
                    "method", request.optString("method", "GET"), "originURL", worker.url(),
                    "topURL", worker.url(), "type", type);
            String origin = AdBlockRequestAction.requestOrigin(request);
            if (dispatch(browser.owners, worker.profile(), source -> {
                JSONObject config = source.configuration.get();
                AdBlockEngine engine = source.engine.get();
                if (engine == null || engine.isUnavailable() || !worker.accepts(worker.profile(), config)) return false;
                CompletableFuture<JSONObject> decision = new CompletableFuture<>();
                var timeout = source.loop.schedule(() -> decision.completeExceptionally(new TimeoutException()),
                        1200, TimeUnit.MILLISECONDS);
                decision.whenComplete((result, error) -> {
                    timeout.cancel(false);
                    matching.decrementAndGet();
                    if (client.isClosed()) return;
                    if (error != null || source.closed || engine != source.engine.get()
                            || config != source.configuration.get() || !worker.profile().equals(browser.owners.get(source))) {
                        allow(id);
                        return;
                    }
                    try {
                        var action = AdBlockRequestAction.create(id, details, AdBlockDecision.from(result), origin);
                        client.commandAsync(action.method, action.params, 1500).whenComplete((response, failure) -> {
                            if (failure != null && !client.isClosed() && !CdpErrors.isStaleRequest(failure)) allow(id);
                        });
                    } catch (Exception failure) { allow(id); }
                });
                try {
                    engine.match(details, false).whenComplete((result, error) -> {
                        if (error == null) decision.complete(result);
                        else decision.completeExceptionally(error);
                    });
                } catch (RuntimeException error) { decision.completeExceptionally(error); }
                return true;
            })) return;
        } catch (Exception ignored) { /* Invalid request. */ }
        matching.decrementAndGet();
        allow(id);
    }

    static boolean dispatch(Map<AdBlockSession, String> sessions, String profile, Predicate<AdBlockSession> start) {
        for (var entry : sessions.entrySet()) {
            AdBlockSession source = entry.getKey();
            if (source.closed || !profile.equals(entry.getValue())) continue;
            try { return start.test(source); }
            catch (RejectedExecutionException ignored) { /* Closed before the timeout could be armed. */ }
        }
        return false;
    }
}
