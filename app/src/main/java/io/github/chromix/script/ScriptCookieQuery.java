package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import java.net.URI;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Cookie selection and script scope checks, independent of Chrome's obfuscated classes. */
final class ScriptCookieQuery {
    // The Cookie client always uses the requesting tab and rejects incognito tabs.
    static final String CURRENT_STORE = "0";
    static final class OptionError extends IllegalArgumentException {
        OptionError(String message) { super(message); }
    }

    static void validateOptions(Map<String, Object> options, Set<String> accepted) {
        for (String key : options.keySet()) {
            if ("storeId".equals(key)) {
                if (!CURRENT_STORE.equals(string(options, key))) throw new IllegalArgumentException("不支持的 Cookie 存储区");
            } else if (!accepted.contains(key)) throw new OptionError("不支持的 Cookie 选项：" + key);
        }
    }

    private static final Set<String> FIELDS = Set.of("url", "domain", "name", "path", "secure", "session");
    final URI url;
    final String domain, name, path;
    final Boolean secure, session;
    final boolean domainOnly;
    private final java.util.function.Predicate<String> scope;

    ScriptCookieQuery(UserScript script, String currentUrl, Map<String, Object> options) {
        this(script, currentUrl, options, ignored -> true);
    }

    ScriptCookieQuery(UserScript script, String currentUrl, Map<String, Object> options,
            java.util.function.Predicate<String> customScope) {
        scope = address -> script.matches(address) && customScope.test(address);
        validateOptions(options, FIELDS);
        String address = string(options, "url");
        String inputDomain = string(options, "domain");
        domain = inputDomain == null ? null : normalizeDomain(inputDomain);
        name = string(options, "name"); path = string(options, "path");
        secure = bool(options, "secure"); session = bool(options, "session");
        domainOnly = address == null && domain != null;
        if (domainOnly) address = "https://" + domain + "/";
        else if (address == null) address = currentUrl;
        else {
            try { address = URI.create(currentUrl).resolve(address).toString(); }
            catch (RuntimeException failure) { throw new IllegalArgumentException("无效的 Cookie URL"); }
        }
        url = RemoteUrls.webUri(address);
        if (url == null || !scope.test(address)) {
            throw new IllegalArgumentException("Cookie 目标必须符合脚本的匹配和排除规则");
        }
    }

    static String string(Map<String, Object> input, String key) {
        if (!input.containsKey(key)) return null;
        Object value = input.get(key);
        if (!(value instanceof String) || ((String) value).length() > 8192) {
            throw new OptionError("Cookie " + key + " 必须是字符串");
        }
        return (String) value;
    }

    static Boolean bool(Map<String, Object> input, String key) {
        if (!input.containsKey(key)) return null;
        Object value = input.get(key);
        if (!(value instanceof Boolean)) throw new OptionError("Cookie " + key + " 必须是布尔值");
        return (Boolean) value;
    }

    static String normalizeDomain(String value) {
        String host = value.startsWith(".") ? value.substring(1) : value;
        URI uri = RemoteUrls.webUri("https://" + host + "/");
        if (host.isEmpty() || uri == null || !host.equalsIgnoreCase(uri.getHost())
                || uri.getPort() != -1 || host.endsWith(".")) throw new IllegalArgumentException("无效的 Cookie domain");
        return host.toLowerCase(Locale.ROOT);
    }

    static boolean suffix(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    static boolean pathMatches(String request, String cookie) {
        return request.equals(cookie) || request.startsWith(cookie)
                && (cookie.endsWith("/") || request.length() > cookie.length() && request.charAt(cookie.length()) == '/');
    }

    boolean includes(UserScript script, String cookieName, String cookieDomain, String cookiePath,
            boolean cookieSecure, boolean httpOnly, double expires, boolean isSession, boolean partitioned,
            boolean allowHttpOnly, long now) {
        if (!scope.test(url.toString())) return false;
        if (httpOnly && !allowHttpOnly || partitioned || !Double.isFinite(expires)
                || !isSession && expires <= now / 1000.0) return false;
        boolean hostOnly = !cookieDomain.startsWith(".");
        String host = (hostOnly ? cookieDomain : cookieDomain.substring(1)).toLowerCase(Locale.ROOT);
        if (host.isEmpty() || cookiePath.isEmpty() || !cookiePath.startsWith("/")) return false;
        if (name != null && !name.equals(cookieName) || path != null && !path.equals(cookiePath)
                || secure != null && secure != cookieSecure || session != null && session != isSession
                || domain != null && !suffix(host, domain)) return false;
        if (domainOnly) {
            // A broad domain query cannot escape a script's subdomain/path exclusions.
            return scope.test("https://" + host + cookiePath);
        }
        String targetHost = url.getHost().toLowerCase(Locale.ROOT);
        String targetPath = url.getRawPath();
        if (targetPath == null || targetPath.isEmpty()) targetPath = "/";
        return (hostOnly ? targetHost.equals(host) : suffix(targetHost, host))
                && (!cookieSecure || "https".equalsIgnoreCase(url.getScheme())) && pathMatches(targetPath, cookiePath);
    }

}
