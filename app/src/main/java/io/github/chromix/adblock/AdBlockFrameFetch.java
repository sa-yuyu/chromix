// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.ScriptDevTools;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;

/** One browser interceptor for subresources issued before a remote frame can enable Fetch. */
final class AdBlockFrameFetch {
    private static final List<String> TYPES = List.of("Script", "XHR", "Image", "Stylesheet", "Font", "Media", "Ping", "Other");
    private static AdBlockFrameFetch shared;
    private int owners;
    private final ConcurrentMap<String, Consumer<JSONObject>> routes = new ConcurrentHashMap<>();
    final ScriptDevTools client;

    private AdBlockFrameFetch() throws Exception {
        client = ScriptDevTools.browser(this::event, ignored -> routes.clear());
        try {
            JSONArray patterns = new JSONArray();
            for (String type : TYPES) {
                patterns.put(AdBlockCosmetics.object("resourceType", type, "urlPattern", "http*"));
            }
            client.command("Fetch.enable", AdBlockCosmetics.object("patterns", patterns));
        } catch (Exception error) { client.close(); throw error; }
    }

    static synchronized AdBlockFrameFetch acquire() throws Exception {
        if (shared == null || shared.client.isClosed()) shared = new AdBlockFrameFetch();
        shared.owners++;
        return shared;
    }

    void release() {
        synchronized (AdBlockFrameFetch.class) {
            if (--owners != 0) return;
            if (shared == this) shared = null;
        }
        routes.clear();
        client.close();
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
        Consumer<JSONObject> route = routes.get(params.optString("frameId"));
        if (route == null || !covers(params.optString("resourceType"))) allow(params.optString("requestId"));
        else route.accept(params);
    }

    void allow(String request) {
        client.commandAsync("Fetch.continueRequest", AdBlockCosmetics.object("requestId", request), 1500);
    }
}
