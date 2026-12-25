package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure metadata and URL policy; never defaults to running on every website. */
public final class UserScript {
    public static final int MAX_BYTES = 16 * 1024 * 1024;
    private static final Pattern MATCH = Pattern.compile("^(\\*|https?)://([^/]+)(/.*)$");
    public static final Set<String> GRANTS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("none", "unsafeWindow", "GM_info", "GM.info",
            "GM_addStyle", "GM.addStyle", "GM_registerMenuCommand", "GM.registerMenuCommand",
            "GM_unregisterMenuCommand", "GM.unregisterMenuCommand",
            "GM_getValue", "GM.getValue", "GM_setValue", "GM.setValue", "GM_deleteValue", "GM.deleteValue",
            "GM_listValues", "GM.listValues", "GM_getValues", "GM.getValues", "GM_setValues", "GM.setValues",
            "GM_deleteValues", "GM.deleteValues", "GM_addValueChangeListener", "GM.addValueChangeListener",
            "GM_removeValueChangeListener", "GM.removeValueChangeListener",
            "GM_xmlhttpRequest", "GM.xmlHttpRequest", "GM.xmlhttpRequest", "GM_getResourceText", "GM.getResourceText",
            "GM_getResourceURL", "GM.getResourceUrl", "GM.getResourceURL",
            "GM_addElement", "GM.addElement", "GM_log", "GM.log",
            "GM_setClipboard", "GM.setClipboard", "GM_openInTab", "GM.openInTab",
            "GM_cookie", "GM.cookie", "GM_download", "GM.download", "GM_notification", "GM.notification",
            "window.onurlchange", "window.close", "window.focus")));
    public final String source;
    public final String name;
    public final String namespace;
    public final String version;
    public final String description;
    public final String runAt;
    public final Map<String, List<String>> metadata;
    private final int metaStart, metaEnd;
    public final List<String> limitations;
    private final List<ScriptUrlPattern> includes = new ArrayList<>(), excludes = new ArrayList<>();
    private final boolean validPatterns;
    final boolean usesTld;
    final boolean usesValues;
    private static final Pattern VALUE_GRANT = Pattern.compile(
            "GM[_.]((get|set|delete)Values?|listValues|(add|remove)ValueChangeListener)");
    private final Map<String, int[][]> regexPrograms = new LinkedHashMap<>();
    private final Set<String> jsRegexRules = new LinkedHashSet<>();

    private record Header(String source, Map<String, List<String>> fields, int start, int end) {}

    private UserScript(Header header) {
        source = header.source;
        metadata = Collections.unmodifiableMap(header.fields);
        metaStart = header.start;
        metaEnd = header.end;
        name = one("name", "");
        namespace = one("namespace", "");
        version = one("version", "");
        description = one("description", "");
        runAt = one("run-at", "document-end");
        if (name.trim().isEmpty()) throw new IllegalArgumentException("缺少 @name");
        if (name.length() > 200 || namespace.length() > 500) {
            throw new IllegalArgumentException("脚本名称或命名空间过长");
        }
        if (values("match").isEmpty() && values("include").isEmpty()) {
            throw new IllegalArgumentException("必须声明 @match 或 @include，避免意外作用于所有网站");
        }
        boolean tld = false;
        for (String key : Arrays.asList("match", "exclude-match")) {
            for (String value : values(key)) tld |= validateMatch(value);
        }
        usesTld = tld;
        usesValues = values("grant").stream().anyMatch(name -> VALUE_GRANT.matcher(name).matches());
        Set<String> unsupported = new LinkedHashSet<>();
        if (!Arrays.asList("document-start", "document-body", "document-end", "document-idle").contains(runAt)) unsupported.add("@run-at " + runAt);
        for (String key : Arrays.asList("unwrap")) {
            if (metadata.containsKey(key)) unsupported.add("@" + key);
        }
        // VM skips unknown grants while constructing the API. Preserve metadata;
        // only known implementations are exposed and native operations still check grants.
        if (values("grant").contains("none") && values("grant").size() > 1) {
            unsupported.add("@grant none 不能与其他权限混用");
        }
        if (metadata.containsKey("inject-into") && !Arrays.asList("content", "page", "auto").contains(one("inject-into", ""))) {
            unsupported.add("@inject-into " + one("inject-into", ""));
        }
        boolean valid = true;
        for (String key : Arrays.asList("include", "exclude")) {
            for (String rule : values(key)) {
                try {
                    ScriptUrlPattern compiled = new ScriptUrlPattern(rule);
                    (key.equals("include") ? includes : excludes).add(compiled);
                    if (compiled.program() != null) regexPrograms.put(rule, compiled.program());
                    else if (compiled.usesJsRegex()) jsRegexRules.add(rule);
                }
                catch (IllegalArgumentException | StackOverflowError failure) {
                    valid = false; unsupported.add("@" + key + "：" + (failure.getMessage() == null ? "规则过于复杂" : failure.getMessage()));
                }
            }
        }
        validPatterns = valid;
        limitations = Collections.unmodifiableList(new ArrayList<>(unsupported));
    }

    // Keep the declared metadata intact. Only the effective realm gets a default.
    private String injectionTarget() {
        if (metadata.containsKey("inject-into")) return one("inject-into", "");
        return "DOM".equalsIgnoreCase(one("sandbox", "")) ? "content" : "auto";
    }

    public boolean pageWorld() { return injectionTarget().equals("page"); }
    public boolean autoWorld() { return injectionTarget().equals("auto"); }

    public boolean topLevelAwait() { return metadata.containsKey("top-level-await"); }

    public boolean earlyRuntime() {
        return runAt.equals("document-start") || runAt.equals("document-body") || pageWorld() || autoWorld();
    }

    /** Only document-start/document-body scripts must pre-register their own body on every tab. */
    public boolean preRegisterBody() {
        return runAt.equals("document-start") || runAt.equals("document-body");
    }

    // A live page cannot safely provide the pristine globals required by the page bridge.
    // Only auto permits an isolated fallback; it cannot supply the real unsafeWindow.
    boolean canRecoverPopup() {
        return (runAt.equals("document-end") || runAt.equals("document-idle"))
                && autoWorld() && !values("grant").contains("unsafeWindow");
    }

    // Missing @grant and explicit @grant none have different sandbox semantics.
    boolean plainPopup() {
        return canRecoverPopup() && values("grant").size() == 1 && values("grant").contains("none");
    }

    boolean runsInSubframes() {
        return !metadata.containsKey("noframes");
    }

    public static UserScript parse(String source) {
        return new UserScript(parseHeader(source));
    }

    String metadataBlock() { return source.substring(metaStart, metaEnd); }

    static Map<String, List<String>> metadata(String source) {
        return parseHeader(source).fields;
    }

    private static Header parseHeader(String source) {
        if (source == null || source.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("脚本大小不能超过 16 MiB");
        }
        String normalized = source.startsWith("\uFEFF") ? source.substring(1) : source;
        Map<String, List<String>> metadata = new LinkedHashMap<>();
        int metaStart = -1;
        boolean inBlockComment = false;
        // Stop at the metadata terminator without splitting a multi-megabyte script body.
        for (int offset = 0; offset < normalized.length();) {
            int end = normalized.indexOf('\n', offset);
            if (end < 0) end = normalized.length();
            int lineStart = offset;
            String line = normalized.substring(lineStart, end);
            if (line.endsWith("\r")) line = line.substring(0, line.length() - 1);
            offset = end + 1;
            if (metaStart < 0) {
                String trimmed = line.trim();
                if (inBlockComment) {
                    int close = trimmed.indexOf("*/");
                    if (close < 0) continue;
                    inBlockComment = false;
                    trimmed = trimmed.substring(close + 2).trim();
                }
                while (trimmed.startsWith("/*")) {
                    int close = trimmed.indexOf("*/", 2);
                    if (close < 0) { inBlockComment = true; trimmed = ""; break; }
                    trimmed = trimmed.substring(close + 2).trim();
                }
                if (inBlockComment || trimmed.isEmpty()) continue;
                if (trimmed.equals("// ==UserScript==")) metaStart = lineStart + line.lastIndexOf(trimmed);
                else if (trimmed.startsWith("//")) continue;
                else throw new IllegalArgumentException("脚本开头必须是 // ==UserScript==");
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.equals("// ==/UserScript==")) {
                metadata.replaceAll((key, value) -> Collections.unmodifiableList(value));
                return new Header(normalized, metadata, metaStart, lineStart + line.indexOf(trimmed) + trimmed.length());
            }
            if (!trimmed.isEmpty() && !trimmed.startsWith("//")) {
                throw new IllegalArgumentException("元数据块中只能包含注释");
            }
            MetaEntry entry = parseMetaEntry(line);
            if (entry != null) {
                String key = entry.key;
                int colon = key.indexOf(':');
                if (colon >= 0) {
                    String base = key.substring(0, colon);
                    if (!base.equals("name") && !base.equals("description")) continue;
                    key = base + key.substring(colon).toLowerCase(Locale.ROOT);
                }
                metadata.computeIfAbsent(key, ignored -> new ArrayList<>()).add(entry.value);
            }
        }
        throw new IllegalArgumentException("缺少完整的 UserScript 元数据块");
    }

    private record MetaEntry(String key, String value) {}

    private static MetaEntry parseMetaEntry(String line) {
        int len = line.length(), i = 0;
        while (i < len && isAsciiSpace(line.charAt(i))) i++;
        if (i + 2 > len || line.charAt(i) != '/' || line.charAt(i + 1) != '/') return null;
        i += 2;
        while (i < len && isAsciiSpace(line.charAt(i))) i++;
        if (i >= len || line.charAt(i) != '@') return null;
        int keyStart = ++i;
        while (i < len && isKeyChar(line.charAt(i))) i++;
        if (i == keyStart) return null;
        if (i < len && line.charAt(i) == ':') {
            int tagStart = ++i;
            while (i < len && isAsciiAlphaNum(line.charAt(i))) i++;
            if (i == tagStart) return null;
            while (i < len && line.charAt(i) == '-') {
                tagStart = ++i;
                while (i < len && isAsciiAlphaNum(line.charAt(i))) i++;
                if (i == tagStart) return null;
            }
        }
        String key = line.substring(keyStart, i);
        if (i == len) return new MetaEntry(key, "");
        if (!isAsciiSpace(line.charAt(i))) return null;
        while (i < len && isAsciiSpace(line.charAt(i))) i++;
        for (int j = i; j < len; j++) {
            char ch = line.charAt(j);
            if (ch == '\r' || ch == '\n' || ch == '\u0085' || ch == '\u2028' || ch == '\u2029') return null;
        }
        return new MetaEntry(key, line.substring(i).trim());
    }

    private static boolean isAsciiSpace(char ch) {
        return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\u000B' || ch == '\f' || ch == '\r';
    }

    private static boolean isAsciiAlphaNum(char ch) {
        return (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9');
    }

    private static boolean isKeyChar(char ch) {
        return isAsciiAlphaNum(ch) || ch == '_' || ch == '-';
    }

    public List<String> values(String key) { return metadata.getOrDefault(key, Collections.emptyList()); }
    Map<String, int[][]> regexPrograms() { return new LinkedHashMap<>(regexPrograms); }
    Set<String> jsRegexRules() { return new LinkedHashSet<>(jsRegexRules); }

    // Display translations never participate in installation or update identity.
    public String displayName(Locale locale) { return localized("name", locale, name); }
    public String displayDescription(Locale locale) { return localized("description", locale, description); }

    private String localized(String key, Locale locale, String fallback) {
        String language = locale.getLanguage().toLowerCase(Locale.ROOT);
        if (language.isEmpty()) return fallback;
        var candidates = new java.util.LinkedHashSet<String>();
        candidates.add(locale.stripExtensions().toLanguageTag().toLowerCase(Locale.ROOT));
        if (!locale.getCountry().isEmpty()) candidates.add(language + "-" + locale.getCountry().toLowerCase(Locale.ROOT));
        if (!locale.getScript().isEmpty()) candidates.add(language + "-" + locale.getScript().toLowerCase(Locale.ROOT));
        candidates.add(language);
        for (String tag : candidates) {
            for (String translation : values(key + ":" + tag)) {
                if (!translation.isEmpty()) return translation;
            }
        }
        return fallback;
    }

    /** Preserve declaration order, with the final address winning for a repeated name. */
    Map<String, String> resources(boolean strict) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String declaration : values("resource")) {
            String[] parts = declaration.split("\\s+", 2);
            if (parts.length != 2) {
                if (strict) throw new IllegalArgumentException("无效的 @resource / Invalid @resource");
                continue;
            }
            result.put(parts[0], parts[1]);
        }
        return result;
    }

    /** Public metadata follows VM's parser and preinject names. Defaults used for
     * scheduling belong to the outer configuration, not the declaration. */
    public Map<String, Object> info() {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : List.of("description", "name", "namespace", "version")) result.put(key, one(key, ""));
        result.put("runAt", one("run-at", ""));
        result.put("matches", values("match"));
        result.put("includes", values("include"));
        result.put("excludes", values("exclude"));
        result.put("excludeMatches", values("exclude-match"));
        result.put("require", values("require"));
        result.put("grant", values("grant"));
        List<Map<String, String>> resources = new ArrayList<>();
        resources(false).forEach((name, url) -> resources.add(Map.of("name", name, "url", url)));
        result.put("resources", resources);
        metadata.forEach((key, entries) -> {
            switch (key) {
                case "match", "include", "exclude", "exclude-match", "resource", "run-at" -> { }
                case "inject-into" -> result.put("injectInto", entries.get(0));
                case "noframes", "unwrap" -> result.put(key, true);
                case "top-level-await" -> result.put("topLevelAwait", true);
                case "tag" -> result.put("tags", entries);
                case "connect", "antifeature", "compatible" -> result.put(key, entries);
                default -> result.putIfAbsent(key, entries.get(0));
            }
        });
        if (!result.containsKey("homepageURL") && result.containsKey("homepage"))
            result.put("homepageURL", result.get("homepage"));
        return result;
    }

    private String one(String key, String fallback) {
        List<String> list = values(key);
        return list.isEmpty() ? fallback : list.get(0);
    }

    public boolean matches(String url) {
        URI uri = RemoteUrls.webUri(url);
        if (uri == null || !validPatterns) return false;
        try {
            boolean included = values("match").stream().anyMatch(rule -> matchRule(rule, uri))
                    || includes.stream().anyMatch(rule -> rule.matches(url, false));
            return included && values("exclude-match").stream().noneMatch(rule -> matchRule(rule, uri))
                    && excludes.stream().noneMatch(rule -> rule.matches(url, true));
        } catch (StackOverflowError excessive) { return false; }
    }

    /** Splits `host:port`, preserving IPv6 literals such as `[::1]:3000`. Returns port=null when no separator is present. */
    private static String[] splitHostPort(String authority) {
        int colon = authority.lastIndexOf(':');
        return colon > authority.lastIndexOf(']')
                ? new String[]{authority.substring(0, colon), authority.substring(colon + 1)}
                : new String[]{authority, null};
    }

    /** Validate the rule and tell the early bootstrap whether it needs the PSL. */
    private static boolean validateMatch(String rule) {
        if (rule.equals("<all_urls>")) return false;
        if (rule.length() > 4096) throw new IllegalArgumentException("@match 规则过长: " + rule.length());
        Matcher m = MATCH.matcher(rule);
        if (!m.matches()) throw new IllegalArgumentException("无效的 @match: " + rule);
        String[] hp = splitHostPort(m.group(2));
        String host = hp[0], port = hp[1];
        if (port != null && !port.equals("*")) {
            if (!port.matches("[0-9]{1,5}") || Integer.parseInt(port) > 65535) {
                throw new IllegalArgumentException("@match 端口无效: " + port);
            }
        }
        if (host.equals("*")) return false;
        boolean anySub = host.startsWith("*.");
        String base = anySub ? host.substring(2) : host;
        boolean ipv6 = base.startsWith("[") && base.endsWith("]");
        if (ipv6) {
            if (anySub) throw new IllegalArgumentException("@match 主机不支持此通配方式: " + host);
        } else {
            if (base.endsWith(".*")) base = base.substring(0, base.length() - 2);
            else if (base.endsWith("*")) base = base.substring(0, base.length() - 1);
        }
        if (base.isEmpty() || base.contains("*")
                || RemoteUrls.webUri("https://" + base + "/") == null
                || (!ipv6 && base.contains(":"))
                || base.contains("?") || base.contains("#")) {
            throw new IllegalArgumentException("@match 主机不支持此通配方式: " + host);
        }
        return host.toLowerCase(Locale.ROOT).endsWith(".tld");
    }

    static boolean matchHost(String expected, String host) {
        if (expected.equals("*")) return true;
        boolean anySub = expected.startsWith("*.");
        String base = anySub ? expected.substring(2) : expected;
        if (matchesHostTail(host, base)) return true;
        if (!anySub) return false;
        int dot = host.indexOf('.');
        while (dot >= 0) {
            if (matchesHostTail(host.substring(dot + 1), base)) return true;
            dot = host.indexOf('.', dot + 1);
        }
        return false;
    }

    private static boolean matchesHostTail(String candidate, String base) {
        if (base.endsWith(".tld")) {
            int start = base.length() - 3;
            return candidate.regionMatches(0, base, 0, start)
                    && ScriptDomains.isPublicSuffix(candidate.substring(start));
        }
        if (base.endsWith("*")) return candidate.regionMatches(0, base, 0, base.length() - 1)
                && (!base.endsWith(".*") || candidate.length() >= base.length());
        return candidate.equals(base);
    }

    private static boolean matchPort(String expected, URI uri) {
        if (expected == null || expected.isEmpty() || expected.equals("*")) return true;
        int actual = uri.getPort();
        if (actual == -1) actual = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
        return Integer.parseInt(expected) == actual;
    }

    private static boolean matchRule(String rule, URI uri) {
        if (rule.equals("<all_urls>")) return true;
        Matcher m = MATCH.matcher(rule);
        if (!m.matches()) return false;
        if (!m.group(1).equals("*") && !m.group(1).equalsIgnoreCase(uri.getScheme())) return false;
        String[] hp = splitHostPort(m.group(2).toLowerCase(Locale.ROOT));
        String host = uri.getHost().toLowerCase(Locale.ROOT);
        boolean hostMatches = matchHost(hp[0], host) && matchPort(hp[1], uri);
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) path = "/";
        if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
        return hostMatches && glob(m.group(3), path);
    }

    private static boolean glob(String pattern, String value) {
        return matchGlob(pattern, value);
    }

    static boolean matchGlob(String pattern, String value) {
        String[] parts = pattern.split("\\*", -1);
        int offset = 0;
        if (parts.length > 1 && !value.endsWith(parts[parts.length - 1])) return false;
        for (int i = 0; i < parts.length; i++) {
            String part = parts[i];
            int found = value.indexOf(part, offset);
            if (found < 0 || (i == 0 && found != 0)) return false;
            offset = found + part.length();
        }
        return parts.length > 1 || offset == value.length();
    }
}
