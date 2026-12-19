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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONObject;

/** One browser interceptor for shared workers and the remote-frame fallback. */
final class AdBlockFrameFetch {
    private static final List<String> TYPES = List.of("Script", "XHR", "Image", "Stylesheet", "Font", "Media", "Ping", "Other");
    private static AdBlockFrameFetch shared;
    volatile boolean fallback;
    private volatile Set<String> workers = Set.of();
    private volatile long checkedAt;
    private final ConcurrentMap<AdBlockSession, String> owners = new ConcurrentHashMap<>();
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
    private final ConcurrentMap<String, Consumer<JSONObject>> routes = new ConcurrentHashMap<>();
    final CdpClient client;

    private AdBlockFrameFetch(boolean fallback) throws Exception {
        this.fallback = fallback;
        client = CdpClient.browser(this::event, ignored -> clear());
        try {
            client.command("Fetch.enable", patterns(fallback, false));
        } catch (Exception error) { client.close(); throw error; }
    }

    static JSONObject patterns(boolean fallback, boolean active) {
        JSONArray patterns = new JSONArray();
        for (String type : fallback ? TYPES : active ? List.of("Other", "XHR", "Script") : List.of("Other")) {
            patterns.put(AdBlockCosmetics.object("resourceType", type, "urlPattern", "http*"));
        }
        return AdBlockCosmetics.object("patterns", patterns);
    }

    // Serialize this one-way upgrade with the reader's worker pattern updates.
    private synchronized CompletableFuture<JSONObject> upgrade() {
        fallback = true;
        return client.commandAsync("Fetch.enable", patterns(true, false), 1500);
    }

    static synchronized AdBlockFrameFetch acquire(AdBlockSession owner, String profile, boolean fallback) throws Exception {
        if (shared == null || shared.client.isClosed()) shared = new AdBlockFrameFetch(fallback);
        else if (fallback && !shared.fallback) {
            try { shared.upgrade().get(2, TimeUnit.SECONDS); }
            catch (Exception error) { shared.client.close(); throw error; }
        }
        shared.owners.put(owner, profile);
        return shared;
    }

    void release(AdBlockSession owner) {
        synchronized (AdBlockFrameFetch.class) {
            if (owners.remove(owner) == null || !owners.isEmpty()) return;
            if (shared == this) shared = null;
        }
        client.close();
        clear();
    }

    private void clear() {
        workers = Set.of();
        routes.clear();
        owners.clear();
    }

    void register(String frame, Consumer<JSONObject> route) {
        routes.put(frame, route);
    }

    void unregister(String frame, Consumer<JSONObject> route) {
        routes.remove(frame, route);
    }

    static boolean covers(String type) {
        // Chromium maps both Fetch and XHR to Blink's kXhr.
        return TYPES.contains(type) || "Fetch".equals(type);
    }

    boolean owns(String frame, Consumer<JSONObject> route) {
        return !client.isClosed() && routes.get(frame) == route;
    }

    private void event(JSONObject message) {
        if (!"Fetch.requestPaused".equals(message.optString("method"))) return;
        JSONObject params = message.optJSONObject("params");
        if (params == null) return;
        String frame = params.optString("frameId");
        String type = params.optString("resourceType");
        String request = params.optString("requestId");
        Consumer<JSONObject> route = routes.get(frame);
        if ("Other".equals(type) && !workers.contains(frame)) {
            // Chrome 159 reports the SharedWorker entry script on its creator as Other.
            // Install the subresource patterns before letting that script start.
            refreshWorkers(() -> {
                if (route != null && owns(frame, route)) route.accept(params);
                else allow(request);
            });
            return;
        }
        if (route != null && covers(type)) {
            route.accept(params);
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
        if (fallback || active == wasActive) return;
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
            if (dispatch(owners, worker.profile(), source -> {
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
                            || config != source.configuration.get() || !worker.profile().equals(owners.get(source))) {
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

    void allow(String request) {
        client.commandAsync("Fetch.continueRequest", AdBlockCosmetics.object("requestId", request), 1500);
    }
}
