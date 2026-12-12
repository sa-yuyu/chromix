package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import okhttp3.Cookie;
import okhttp3.HttpUrl;

/** Native-only HTTP cookie policy. GM_cookie's explicit read permission is independent. */
final class ScriptRequestCookies {
    static final class Stored {
        final String name, value, domain, path, sameSite;
        final boolean secure, session, partitioned;
        final double expires;
        Stored(String name, String value, String domain, String path, String sameSite,
                boolean secure, boolean session, boolean partitioned, double expires) {
            this.name = name; this.value = value; this.domain = domain; this.path = path;
            this.sameSite = sameSite; this.secure = secure; this.session = session;
            this.partitioned = partitioned; this.expires = expires;
        }
    }

    static boolean sameSite(String first, String second) {
        URI a = RemoteUrls.webUri(first), b = RemoteUrls.webUri(second);
        if (a == null || b == null || !a.getScheme().equalsIgnoreCase(b.getScheme())) return false;
        String hostA = a.getHost().toLowerCase(Locale.ROOT), hostB = b.getHost().toLowerCase(Locale.ROOT);
        if (hostA.equals(hostB)) return true;
        String site = ScriptDomains.registrable(hostA);
        return !site.isEmpty() && site.equals(ScriptDomains.registrable(hostB));
    }

    private static boolean invalidValue(String value) {
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) < 0x20 || value.charAt(i) >= 0x7f || value.charAt(i) == ';') return true;
        return false;
    }

    static boolean shadowsSecure(Map<String, Object> update, String name, String domain, String path) {
        String replacement = ((String) update.get("domain")).replaceFirst("^\\.", "");
        domain = domain.replaceFirst("^\\.", "");
        return name.equals(update.get("name"))
                && (ScriptCookieQuery.suffix(domain, replacement) || ScriptCookieQuery.suffix(replacement, domain))
                && ScriptCookieQuery.pathMatches((String) update.get("path"), path);
    }

    static String header(List<Stored> source, String address, String page, long now) {
        URI target = RemoteUrls.webUri(address);
        if (target == null) throw new IllegalArgumentException("无效的 Cookie 请求地址");
        String host = target.getHost().toLowerCase(Locale.ROOT);
        String path = target.getRawPath(); if (path == null || path.isEmpty()) path = "/";
        boolean sameSite = sameSite(address, page), https = target.getScheme().equalsIgnoreCase("https");
        List<Stored> selected = new ArrayList<>();
        for (Stored cookie : source) {
            String domain = cookie.domain.toLowerCase(Locale.ROOT);
            boolean hostOnly = !domain.startsWith("."); if (!hostOnly) domain = domain.substring(1);
            if (cookie.partitioned || !Double.isFinite(cookie.expires) || !cookie.session && cookie.expires <= now / 1000.0
                    || cookie.secure && !https || domain.isEmpty()
                    || !(hostOnly ? host.equals(domain) : ScriptCookieQuery.suffix(host, domain))
                    || !cookie.path.startsWith("/") || !ScriptCookieQuery.pathMatches(path, cookie.path)
                    || !sameSite && !(cookie.sameSite.equalsIgnoreCase("None") && cookie.secure)
                    || invalidValue(cookie.name) || invalidValue(cookie.value) || cookie.name.contains("=")) continue;
            selected.add(cookie);
            if (selected.size() > 512) throw new IllegalArgumentException("请求 Cookie 数量超过 512");
        }
        // Longer paths precede shorter ones; preserve the browser order for equal paths.
        selected.sort(Comparator.comparingInt((Stored cookie) -> cookie.path.length()).reversed());
        StringBuilder result = new StringBuilder();
        for (Stored cookie : selected) {
            if (result.length() > 0) result.append("; ");
            result.append(cookie.name).append('=').append(cookie.value);
            if (result.length() > 64 * 1024) throw new IllegalArgumentException("请求 Cookie 超过 64 KiB");
        }
        return result.toString();
    }

    /** Ignore invalid Set-Cookie, as a browser does; return CDP parameters without exposing values to JS. */
    static List<Map<String, Object>> response(List<String> headers, String address, String page) {
        if (headers.size() > 128 || headers.stream().mapToInt(s -> s.getBytes(StandardCharsets.UTF_8).length).sum() > 64 * 1024)
            throw new IllegalArgumentException("响应 Cookie 过多");
        HttpUrl url = HttpUrl.get(address);
        List<Map<String, Object>> result = new ArrayList<>();
        for (String header : headers) {
            if (header.getBytes(StandardCharsets.UTF_8).length > 4096) continue;
            Cookie cookie = Cookie.parse(url, header);
            if (cookie == null || cookie.name().isEmpty() || invalidValue(cookie.name()) || invalidValue(cookie.value())) continue;
            boolean partitioned = false, hasDomain = false, rootPath = false;
            String sameSite = "Lax";
            String[] attributes = header.split(";");
            for (int i = 1; i < attributes.length; i++) {
                String[] pair = attributes[i].trim().split("=", 2);
                String key = pair[0].trim();
                if (key.equalsIgnoreCase("Partitioned")) partitioned = true;
                if (key.equalsIgnoreCase("Domain")) hasDomain = true;
                if (key.equalsIgnoreCase("Path") && pair.length == 2) rootPath = pair[1].trim().equals("/");
                if (key.equalsIgnoreCase("SameSite") && pair.length == 2) sameSite = switch (pair[1].trim().toLowerCase(Locale.ROOT)) {
                    case "none" -> "None"; case "strict" -> "Strict"; default -> "Lax";
                };
            }
            if (partitioned || cookie.secure() && !url.isHttps() || sameSite.equals("None") && !cookie.secure()
                    || !sameSite(address, page) && !sameSite.equals("None")) continue;
            String prefix = cookie.name().toLowerCase(Locale.ROOT);
            if (prefix.startsWith("__secure-") && (!cookie.secure() || !url.isHttps())) continue;
            if (prefix.startsWith("__host-") && (!cookie.secure() || !url.isHttps() || hasDomain || !rootPath || !cookie.path().equals("/"))) continue;
            if ((prefix.startsWith("__http-") || prefix.startsWith("__host-http-")) && (!url.isHttps() || !cookie.secure() || !cookie.httpOnly())) continue;
            if (!cookie.hostOnly() && ScriptDomains.registrable(cookie.domain()).isEmpty()) continue;
            Map<String, Object> params = new LinkedHashMap<>();
            params.put("name", cookie.name()); params.put("value", cookie.value());
            // Omitting url avoids CDP forcing Secure solely because the response URL is HTTPS.
            params.put("domain", cookie.hostOnly() ? cookie.domain() : "." + cookie.domain());
            params.put("path", cookie.path()); params.put("secure", cookie.secure()); params.put("httpOnly", cookie.httpOnly());
            params.put("sameSite", sameSite);
            if (cookie.persistent()) params.put("expires", Math.max(0, cookie.expiresAt() / 1000.0));
            result.add(params);
        }
        return result;
    }
}
