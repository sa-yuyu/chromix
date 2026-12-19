// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.RemoteUrls;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Session-local exceptions checked before engine matching. A null decision continues to the engine. */
final class AdBlockRequestPolicy {
    private final String strictBypassParam = "__cpab_allow_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final Map<String, Long> strictBypass = new HashMap<>();
    private final Map<String, BypassNonce> pendingBypassTokens = new LinkedHashMap<>();
    private final java.util.function.LongSupplier clock;
    AdBlockRequestPolicy() { this(() -> System.nanoTime() / 1_000_000L); }
    AdBlockRequestPolicy(java.util.function.LongSupplier clock) { this.clock = clock; }
    private record BypassNonce(String host, long expiresAt) {}

    AdBlockDecision exception(JSONObject config, JSONObject details) throws Exception {
        if (config == null || !config.optBoolean("enabled")) return AdBlockDecision.allow("disabled");
        String host = RemoteUrls.site(details.optString("topURL"));
        if (isSiteDisabled(config, host)) return AdBlockDecision.allow("site-exception");
        if (!"main_frame".equals(details.optString("type"))) return null;
        long now = clock.getAsLong();
        strictBypass.values().removeIf(expiry -> expiry <= now);
        String cleaned = consumeBypassParam(details.optString("url"), host, details.optString("method", "GET"));
        if (cleaned != null) {
            strictBypass.put(host.toLowerCase(Locale.ROOT), now + 600_000L);
            return AdBlockDecision.from(new JSONObject().put("action", "rewrite")
                    .put("reason", "strict-bypass").put("rewriteURL", cleaned));
        }
        Long expiry = strictBypass.get(host.toLowerCase(Locale.ROOT));
        return expiry != null ? AdBlockDecision.allow("strict-bypass") : null;
    }

    private String consumeBypassParam(String url, String host, String method) {
        if (!"GET".equalsIgnoreCase(method) || host == null || host.isEmpty()) return null;
        int q = url.indexOf('?');
        if (q < 0) return null;
        int hash = url.indexOf('#', q);
        String beforeQuery = url.substring(0, q);
        String query = hash >= 0 ? url.substring(q + 1, hash) : url.substring(q + 1);
        String frag = hash >= 0 ? url.substring(hash) : "";
        String prefix = strictBypassParam + "=";
        String matchedToken = null;
        StringBuilder kept = new StringBuilder();
        for (String pair : query.split("&", -1)) {
            if (matchedToken == null && pair.startsWith(prefix)) {
                matchedToken = pair.substring(prefix.length());
                continue;
            }
            if (kept.length() > 0) kept.append('&');
            kept.append(pair);
        }
        if (matchedToken == null || matchedToken.isEmpty()) return null;
        long now = clock.getAsLong();
        BypassNonce nonce = pendingBypassTokens.get(matchedToken);
        if (nonce == null || nonce.expiresAt < now || !nonce.host.equalsIgnoreCase(host)) {
            if (nonce != null && nonce.expiresAt < now) pendingBypassTokens.remove(matchedToken);
            return null;
        }
        String cleaned = beforeQuery + (kept.length() > 0 ? "?" + kept : "") + frag;
        if (!AdBlockRequestAction.queryRewrite(url, cleaned)) return null;
        pendingBypassTokens.remove(matchedToken);
        return cleaned;
    }

    String appendBypassParam(String url, String host) {
        long now = clock.getAsLong();
        pendingBypassTokens.values().removeIf(n -> n.expiresAt < now);
        while (pendingBypassTokens.size() >= 32) {
            pendingBypassTokens.remove(pendingBypassTokens.keySet().iterator().next());
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        String targetHost = host == null ? "" : host.toLowerCase(Locale.ROOT);
        pendingBypassTokens.put(token, new BypassNonce(targetHost, now + 120_000L));
        String pair = strictBypassParam + "=" + token;
        int hash = url.indexOf('#');
        String base = hash >= 0 ? url.substring(0, hash) : url;
        String frag = hash >= 0 ? url.substring(hash) : "";
        return base + (base.contains("?") ? "&" : "?") + pair + frag;
    }

    private JSONObject cachedDisabledConfig;
    private Set<String> cachedDisabledSites = Set.of();

    private boolean isSiteDisabled(JSONObject settings, String host) {
        if (settings == null || host == null || host.isEmpty()) return false;
        if (settings != cachedDisabledConfig) {
            JSONArray sites = settings.optJSONArray("disabledSites");
            if (sites == null || sites.length() == 0) {
                cachedDisabledSites = Set.of();
            } else {
                Set<String> set = new HashSet<>(sites.length() * 2);
                for (int i = 0; i < sites.length(); i++) {
                    String s = sites.optString(i);
                    if (!s.isEmpty()) set.add(s.toLowerCase(Locale.ROOT));
                }
                cachedDisabledSites = set;
            }
            cachedDisabledConfig = settings;
        }
        return cachedDisabledSites.contains(host.toLowerCase(Locale.ROOT));
    }
}
