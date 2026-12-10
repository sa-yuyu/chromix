// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;


import io.github.chromix.script.UserScript;
import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URI;
import java.util.*;

/** Convert a trusted engine decision into one bounded request-stage CDP action. */
public final class AdBlockRequestAction {
    public final String method, outcome;
    public final JSONObject params, decision;
    private AdBlockRequestAction(String method, String outcome, JSONObject params, JSONObject decision) {
        this.method = method; this.outcome = outcome; this.params = params; this.decision = decision;
    }
    static AdBlockRequestAction create(String id, JSONObject request, JSONObject proposed, String origin) throws Exception {
        JSONObject decision = new JSONObject(proposed.toString());
        JSONObject params = new JSONObject().put("requestId", id);
        String action = decision.optString("action");
        if ("rewrite".equals(action)) {
            String target = decision.optString("rewriteURL");
            if (supportsQueryRewrite(request) && queryRewrite(request.optString("url"), target)) {
                if ("main_frame".equals(request.optString("type"))) {
                    JSONArray headers = new JSONArray();
                    header(headers, "Location", target);
                    header(headers, "Cache-Control", "no-store");
                    params.put("responseCode", 307).put("responseHeaders", headers).put("body", "");
                    return new AdBlockRequestAction("Fetch.fulfillRequest", "rewritten", params, decision);
                }
                return new AdBlockRequestAction("Fetch.continueRequest", "rewritten", params.put("url", target), decision);
            }
            decision = AdBlockSession.allow("invalid-query-rewrite"); action = "allow";
        }
        if ("block".equals(action)) {
            return new AdBlockRequestAction("Fetch.failRequest", "blocked", params.put("errorReason", "BlockedByClient"), decision);
        }
        if (!"allow".equals(action)) decision = AdBlockSession.allow("invalid-decision");
        return new AdBlockRequestAction("Fetch.continueRequest", "allowed", params, decision);
    }
    private static void header(JSONArray headers, String name, String value) throws Exception {
        headers.put(new JSONObject().put("name", name).put("value", value));
    }
    static String responseControl(JSONObject request, String name) {
        JSONObject headers = request.optJSONObject("headers");
        if (headers == null) return "";
        for (Iterator<String> keys = headers.keys(); keys.hasNext();) {
            String key = keys.next();
            if (key.equalsIgnoreCase(name)) {
                String value = headers.optString(key);
                return value.length() <= 256 ? value : "invalid";
            }
        }
        return "";
    }
    public static AdBlockRequestAction strictBlock(String id, String blockedUrl, String bypassUrl, JSONObject proposed) throws Exception {
        JSONObject decision = new JSONObject(proposed.toString());
        String rule = escapeHtml(decision.optString("rule", ""));
        String host = escapeHtml(UserScript.site(blockedUrl));
        String safeUrl = escapeHtml(blockedUrl);
        String safeBypass = escapeHtml(bypassUrl);
        String html = "<!doctype html><html lang=\"zh-CN\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
                + "<title>已拦截此页面</title>"
                + "<style>body{font-family:system-ui,sans-serif;max-width:560px;margin:12vh auto;padding:20px;color:#202124;background:#f8f9fa;}"
                + ".card{background:#fff;border-radius:16px;padding:24px;box-shadow:0 2px 12px rgba(0,0,0,.08);}"
                + "h1{margin:0 0 12px;font-size:20px;color:#b3261e;}p{margin:8px 0;line-height:1.6;word-break:break-all;font-size:14px;color:#444746;}"
                + "code{background:#f1f3f4;padding:2px 6px;border-radius:6px;font-size:12px;}"
                + ".btn{display:inline-block;margin-top:16px;padding:10px 18px;border-radius:20px;text-decoration:none;font-weight:600;font-size:14px;background:#1a73e8;color:#fff;}</style>"
                + "</head><body><div class=\"card\"><h1>广告拦截已阻止访问此页面</h1>"
                + "<p>站点：<code>" + host + "</code></p>"
                + "<p>网址：" + safeUrl + "</p>"
                + (rule.isEmpty() ? "" : "<p>命中规则：<code>" + rule + "</code></p>")
                + "<a class=\"btn\" href=\"" + safeBypass + "\">临时放行此站点（10 分钟）</a>"
                + "</div></body></html>";
        JSONArray headers = new JSONArray();
        header(headers, "Content-Type", "text/html; charset=utf-8");
        header(headers, "Cache-Control", "no-store");
        header(headers, "Referrer-Policy", "no-referrer");
        header(headers, "Cross-Origin-Opener-Policy", "same-origin");
        header(headers, "Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; script-src 'none'");
        String body = Base64.getEncoder().encodeToString(html.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        JSONObject params = new JSONObject().put("requestId", id).put("responseCode", 200)
                .put("responseHeaders", headers).put("body", body);
        return new AdBlockRequestAction("Fetch.fulfillRequest", "blocked", params, decision);
    }

    private static final Set<String> REMOVABLE_RESPONSE_HEADERS = Set.of(
            "location", "refresh", "report-to", "set-cookie", "x-pingback", "link", "nel");

    private static boolean containsControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7F) return true;
        }
        return false;
    }

    public static AdBlockRequestAction responseModify(String id, JSONArray originalHeaders, JSONObject mods, JSONObject proposed) throws Exception {
        return responseModify(id, 200, "", originalHeaders, mods, proposed);
    }

    public static AdBlockRequestAction responseModify(String id, int responseCode, String responsePhrase,
                                               JSONArray originalHeaders, JSONObject mods, JSONObject proposed) throws Exception {
        JSONObject decision = new JSONObject(proposed.toString());
        Set<String> remove = new HashSet<>();
        JSONArray removeArr = mods == null ? null : mods.optJSONArray("removeHeaders");
        if (removeArr != null) for (int i = 0; i < removeArr.length(); i++) {
            String h = removeArr.optString(i).trim().toLowerCase(Locale.ROOT);
            if (!h.isEmpty() && REMOVABLE_RESPONSE_HEADERS.contains(h)) remove.add(h);
        }
        JSONArray out = new JSONArray();
        if (originalHeaders != null) for (int i = 0; i < originalHeaders.length(); i++) {
            JSONObject item = originalHeaders.optJSONObject(i);
            if (item == null) continue;
            String name = item.optString("name");
            if (name.isEmpty() || name.startsWith(":")) continue;
            if (remove.contains(name.toLowerCase(Locale.ROOT))) continue;
            out.put(new JSONObject().put("name", name).put("value", item.optString("value")));
        }
        JSONArray cspArr = mods == null ? null : mods.optJSONArray("csp");
        if (cspArr != null) for (int i = 0; i < cspArr.length(); i++) {
            String v = cspArr.optString(i).trim();
            if (!v.isEmpty() && !containsControlChars(v)) header(out, "Content-Security-Policy", v);
        }
        JSONArray permArr = mods == null ? null : mods.optJSONArray("permissions");
        if (permArr != null) for (int i = 0; i < permArr.length(); i++) {
            String v = permArr.optString(i).trim();
            if (!v.isEmpty() && !containsControlChars(v)) header(out, "Permissions-Policy", v);
        }
        // CDP Fetch.continueResponse rejects overriding responseHeaders unless responseCode is also provided.
        JSONObject params = new JSONObject().put("requestId", id)
                .put("responseCode", responseCode > 0 ? responseCode : 200)
                .put("responseHeaders", out);
        if (responsePhrase != null && !responsePhrase.isEmpty()) params.put("responsePhrase", responsePhrase);
        return new AdBlockRequestAction("Fetch.continueResponse", "modified", params, decision);
    }

    private static String escapeHtml(String value) {
        if (value == null) return "";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    static boolean supportsQueryRewrite(JSONObject request) {
        if (supportsModifiers(request)) return true;
        String method = request.optString("method", "GET"), url = request.optString("url");
        return ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))
                && (url.startsWith("https://") || url.startsWith("http://"))
                && "main_frame".equals(request.optString("type"));
    }

    static boolean supportsModifiers(JSONObject request) {
        String method = request.optString("method", "GET"), url = request.optString("url");
        return ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method))
                && (url.startsWith("https://") || url.startsWith("http://"))
                && Set.of("script", "stylesheet", "image", "font", "media", "xmlhttprequest", "sub_frame", "other").contains(request.optString("type"));
    }
    static boolean queryRewrite(String before, String after) {
        if (after.isEmpty() || after.length() >= before.length()) return false;
        try {
            URI a = new URI(before), b = new URI(after);
            if (!Objects.equals(a.getScheme(), b.getScheme()) || !Objects.equals(a.getRawAuthority(), b.getRawAuthority())
                    || !Objects.equals(a.getRawPath(), b.getRawPath()) || !Objects.equals(a.getRawFragment(), b.getRawFragment())
                    || a.getRawQuery() == null) return false;
            if (b.getRawQuery() == null) return true;
            // uBO preserves order/encoding, but serializes an empty value without '='.
            String[] original = a.getRawQuery().split("&", -1); int position = 0;
            for (String token : b.getRawQuery().split("&", -1)) {
                while (position < original.length && !queryPart(original[position]).equals(queryPart(token))) position++;
                if (position++ >= original.length) return false;
            }
            return true;
        } catch (Exception ignored) { return false; }
    }
    private static String queryPart(String value) {
        int equal = value.indexOf('=');
        return equal == value.length() - 1 && equal >= 0 ? value.substring(0, equal) : value;
    }
    static String requestOrigin(JSONObject request) {
        JSONObject headers = request.optJSONObject("headers"); if (headers == null) return "";
        for (Iterator<String> keys = headers.keys(); keys.hasNext();) {
            String name = keys.next(); if (!name.equalsIgnoreCase("Origin")) continue;
            String value = headers.optString(name);
            if (value.equals("null")) return value;
            if (value.length() > 4096) return "";
            try {
                URI origin = new URI(value);
                if (Set.of("http", "https").contains(origin.getScheme()) && origin.getHost() != null
                        && origin.getRawUserInfo() == null && origin.getRawPath().isEmpty()
                        && origin.getRawQuery() == null && origin.getRawFragment() == null) return value;
            } catch (Exception ignored) { }
            return "";
        }
        return "";
    }
}
