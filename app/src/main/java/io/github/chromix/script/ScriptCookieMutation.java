package io.github.chromix.script;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Validates the WebExtension Cookie options before translating them to CDP. */
final class ScriptCookieMutation {
    private static final Set<String> SET_FIELDS = Set.of("url", "name", "value", "domain", "path",
            "secure", "httpOnly", "sameSite", "expirationDate");
    private static final Set<String> DELETE_FIELDS = Set.of("url", "name");
    final String method, name;
    final URI url;
    final boolean httpOnly;
    final Map<String, Object> parameters;

    ScriptCookieMutation(String method, UserScript script, String currentUrl, Map<String, Object> fields,
            Predicate<String> customScope, boolean allowHttpOnly) {
        this(method, script, currentUrl, fields, customScope, allowHttpOnly, false);
    }

    ScriptCookieMutation(String method, UserScript script, String currentUrl, Map<String, Object> fields,
            Predicate<String> customScope, boolean allowHttpOnly, boolean incognito) {
        if (!"set".equals(method) && !"delete".equals(method)) {
            throw new IllegalArgumentException("未知的 Cookie 操作");
        }
        this.method = method;
        Set<String> accepted = "set".equals(method) ? SET_FIELDS : DELETE_FIELDS;
        ScriptCookieQuery.validateOptions(fields, accepted, incognito);
        Map<String, Object> target = new LinkedHashMap<>();
        if (fields.containsKey("url")) target.put("url", fields.get("url"));
        url = new ScriptCookieQuery(script, currentUrl, target, customScope, incognito).url;
        String inputName = ScriptCookieQuery.string(fields, "name");
        if (inputName == null && "delete".equals(method)) throw new ScriptCookieQuery.OptionError("删除 Cookie 必须指定 name");
        name = inputName == null ? "" : inputName;
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("name", name);
        if ("delete".equals(method)) {
            httpOnly = false;
            parameters = Collections.unmodifiableMap(params);
            return;
        }
        Boolean hidden = ScriptCookieQuery.bool(fields, "httpOnly");
        httpOnly = Boolean.TRUE.equals(hidden);
        authorize(script, customScope, allowHttpOnly);
        String value = ScriptCookieQuery.string(fields, "value");
        value = value == null ? "" : value;
        if (invalidText(name) || name.indexOf('=') >= 0 || invalidText(value)) {
            throw new IllegalArgumentException("Cookie 名称或值包含无效字符");
        }
        String host = url.getHost().toLowerCase(Locale.ROOT);
        String explicitDomain = ScriptCookieQuery.string(fields, "domain");
        boolean hasExplicitDomain = explicitDomain != null && !explicitDomain.isEmpty();
        String domain;
        String effectiveHost;
        if (!hasExplicitDomain) {
            domain = host;
            effectiveHost = host;
        } else {
            effectiveHost = ScriptCookieQuery.normalizeDomain(explicitDomain);
            if (!ScriptCookieQuery.suffix(host, effectiveHost)) throw new IllegalArgumentException("Cookie domain 必须属于目标 URL");
            if (ScriptDomains.ip(effectiveHost) || "localhost".equals(effectiveHost)) {
                if (!host.equals(effectiveHost)) throw new IllegalArgumentException("无效的 Cookie domain");
                domain = effectiveHost;
            } else {
                if (ScriptDomains.registrable(effectiveHost).isEmpty()) throw new IllegalArgumentException("不能为公共后缀设置 Cookie");
                // CDP treats a domain without a leading dot as host-only. WebExtension
                // cookies.set treats an explicit domain as a domain cookie instead.
                domain = "." + effectiveHost;
            }
        }
        String path = ScriptCookieQuery.string(fields, "path");
        if (path == null || path.isEmpty()) path = defaultPath(url);
        if (!path.startsWith("/") || invalidText(path)) throw new IllegalArgumentException("无效的 Cookie path");
        String portSuffix = url.getPort() != -1 && (!hasExplicitDomain || host.equals(effectiveHost)) ? ":" + url.getPort() : "";
        String effectiveTarget = url.getScheme().toLowerCase(Locale.ROOT) + "://" + effectiveHost + portSuffix + path;
        if (!script.matches(effectiveTarget) || (customScope != null && !customScope.test(effectiveTarget))) {
            throw new IllegalArgumentException("Cookie domain 或 path 超出脚本匹配范围");
        }
        Boolean requestedSecure = ScriptCookieQuery.bool(fields, "secure");
        boolean isHttps = "https".equalsIgnoreCase(url.getScheme());
        boolean secure = requestedSecure == null ? isHttps : requestedSecure;
        if (secure && !isHttps) {
            throw new IllegalArgumentException("非 HTTPS 网址不能设置 Secure Cookie");
        }
        String sameSite = ScriptCookieQuery.string(fields, "sameSite");
        if ("no_restriction".equals(sameSite) && !secure) {
            throw new IllegalArgumentException("SameSite=None Cookie 必须设置 Secure");
        }
        String lowerName = name.toLowerCase(Locale.ROOT);
        if (lowerName.startsWith("__secure-") && (!secure || !isHttps)) {
            throw new IllegalArgumentException("__Secure- Cookie 必须用于 HTTPS 且设置 Secure");
        }
        if (lowerName.startsWith("__host-") && (!secure || !isHttps || hasExplicitDomain || !"/".equals(path))) {
            throw new IllegalArgumentException("__Host- Cookie 必须用于 HTTPS、无 domain、path=/ 且设置 Secure");
        }
        if ((lowerName.startsWith("__http-") || lowerName.startsWith("__host-http-"))
                && (!isHttps || !secure || !httpOnly)) {
            throw new IllegalArgumentException("__Http- Cookie 必须用于 HTTPS 且设置 Secure 与 HttpOnly");
        }
        params.put("domain", domain); params.put("path", path); params.put("value", value);
        params.put("secure", secure); params.put("httpOnly", httpOnly);
        // Omit the CDP url parameter: Network.setCookie forces Secure for HTTPS URLs,
        // which would ignore an explicit secure:false. The validated domain preserves scope.
        if (sameSite != null) switch (sameSite) {
            case "no_restriction" -> params.put("sameSite", "None");
            case "lax" -> params.put("sameSite", "Lax");
            case "strict" -> params.put("sameSite", "Strict");
            case "unspecified" -> { }
            default -> throw new IllegalArgumentException("无效的 Cookie sameSite");
        }
        if (fields.containsKey("expirationDate")) {
            Object expires = fields.get("expirationDate");
            if (!(expires instanceof Number) || !Double.isFinite(((Number) expires).doubleValue())) {
                throw new IllegalArgumentException("Cookie expirationDate 必须是有限的秒数");
            }
            // CDP uses negative expiration as a session-cookie sentinel, whereas a
            // negative Unix timestamp passed to cookies.set means already expired.
            params.put("expires", Math.max(0, ((Number) expires).doubleValue()));
        }
        parameters = Collections.unmodifiableMap(params);
    }

    void authorize(UserScript script, Predicate<String> customScope, boolean allowHttpOnly) {
        if (!script.matches(url.toString()) || !customScope.test(url.toString())) {
            throw new IllegalArgumentException("Cookie 目标必须符合脚本的匹配和排除规则");
        }
        if (httpOnly && !allowHttpOnly) throw new IllegalArgumentException("请先在全局和脚本设置中允许访问 HttpOnly Cookie");
    }

    private static String defaultPath(URI url) {
        String path = url.getRawPath();
        int slash = path == null ? -1 : path.lastIndexOf('/');
        return slash <= 0 ? "/" : path.substring(0, slash);
    }

    private static boolean invalidText(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c == 0x7f || c == ';') return true;
        }
        return !value.equals(value.trim());
    }
}
