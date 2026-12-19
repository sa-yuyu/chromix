// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.RemoteUrls;
import io.github.chromix.core.ScriptDevTools;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** One browser interceptor for shared workers and the remote-frame fallback. */
final class AdBlockFrameFetch {
    private static final List<String> TYPES = List.of("Script", "XHR", "Image", "Stylesheet", "Font", "Media", "Ping", "Other");
    private static AdBlockFrameFetch shared;
    final boolean fallback;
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
    final ScriptDevTools client;

    private AdBlockFrameFetch(boolean fallback) throws Exception {
        this.fallback = fallback;
        client = ScriptDevTools.browser(this::event, ignored -> clear());
        try {
            JSONArray patterns = new JSONArray();
            for (String type : fallback ? TYPES : List.of("XHR")) {
                patterns.put(AdBlockCosmetics.object("resourceType", type, "urlPattern", "http*"));
            }
            client.command("Fetch.enable", AdBlockCosmetics.object("patterns", patterns));
        } catch (Exception error) { client.close(); throw error; }
    }

    static synchronized AdBlockFrameFetch acquire(AdBlockSession owner, String profile, boolean fallback) throws Exception {
        if (shared == null || shared.client.isClosed()) shared = new AdBlockFrameFetch(fallback);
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
        Consumer<JSONObject> route = routes.get(frame);
        if (route != null && covers(type)) {
            route.accept(params);
            return;
        }
        String request = params.optString("requestId");
        if (frame.isEmpty() || !covers(type)) {
            allow(request);
            return;
        }
        // Even a shared_worker-only discovery filter forces creation of page agents.
        // That prevents noopener tabs from registering scripts before navigation.
        // A worker's paused request already carries its DevTools target ID.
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

    // A shared worker has no unique tab. Only borrow a live profile's engine,
    // never its document, temporary bypasses, per-tab counts or log.
    private void workerRequest(Worker worker, JSONObject params) {
        String id = params.optString("requestId");
        for (var entry : owners.entrySet()) {
            AdBlockSession source = entry.getKey();
            if (source.closed || !entry.getValue().equals(worker.profile())) continue;
            JSONObject config = source.configuration.get();
            AdBlockEngine engine = source.engine.get();
            if (engine == null || engine.isUnavailable() || !worker.accepts(entry.getValue(), config)) break;
            if (matching.incrementAndGet() <= 128) {
                try {
                    JSONObject request = params.getJSONObject("request");
                    String type = AdBlockFrames.subresourceType(params.optString("resourceType"), "other");
                    JSONObject details = AdBlockCosmetics.object("url", request.getString("url"),
                            "method", request.optString("method", "GET"), "originURL", worker.url(),
                            "topURL", worker.url(), "type", type);
                    String origin = AdBlockRequestAction.requestOrigin(request);
                    var decision = engine.match(details, false);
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
                    return;
                } catch (Exception ignored) { /* Invalid request or session already shutting down. */ }
            }
            matching.decrementAndGet();
            break;
        }
        allow(id);
    }

    void allow(String request) {
        client.commandAsync("Fetch.continueRequest", AdBlockCosmetics.object("requestId", request), 1500);
    }
}
