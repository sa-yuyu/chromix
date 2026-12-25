package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** User overrides only: never changes metadata or expands the script's execution scope. */
public final class ScriptExclusions {
    public static final int MAX_RULES = 256, MAX_BYTES = 64 * 1024;
    private static final Pattern PARTS = Pattern.compile("^(\\*|https?)://([^/]+)(/.*)$", Pattern.CASE_INSENSITIVE);
    public final List<String> rules;
    private final List<Rule> compiled;

    public ScriptExclusions(List<String> input) {
        if (input.size() > MAX_RULES) throw new IllegalArgumentException("每个脚本最多保存 256 条排除规则");
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        compiled = new ArrayList<>();
        int size = 0;
        for (String value : input) {
            Rule rule = new Rule(value);
            if (!unique.add(rule.text)) continue;
            size += rule.text.getBytes(StandardCharsets.UTF_8).length;
            if (size > MAX_BYTES) throw new IllegalArgumentException("排除规则总大小不能超过 64 KiB");
            compiled.add(rule);
        }
        rules = Collections.unmodifiableList(new ArrayList<>(unique));
    }

    public static String normalize(String rule) { return new Rule(rule).text; }

    boolean usesTld() {
        for (Rule rule : compiled) if (rule.host.endsWith(".tld")) return true;
        return false;
    }

    java.util.Map<String, int[][]> regexPrograms() {
        java.util.Map<String, int[][]> programs = new java.util.LinkedHashMap<>();
        for (Rule rule : compiled) if (rule.regex != null && rule.regex.program() != null) {
            programs.put(rule.text, rule.regex.program());
        }
        return programs;
    }

    java.util.Set<String> jsRegexRules() {
        java.util.Set<String> rules = new LinkedHashSet<>();
        for (Rule rule : compiled) if (rule.regex != null && rule.regex.usesJsRegex()) {
            rules.add(rule.text);
        }
        return rules;
    }

    public boolean matches(String url) {
        URI uri = RemoteUrls.webUri(url);
        if (uri == null) return false;
        try {
            for (Rule rule : compiled) if (rule.matches(uri)) return true;
        } catch (StackOverflowError excessive) { return true; }
        return false;
    }

    public static String defaultRule(String url) {
        URI uri = RemoteUrls.webUri(url);
        if (uri == null) throw new IllegalArgumentException("此页面不支持排除规则");
        String path = uri.getRawPath();
        return normalize(uri.getScheme() + "://" + uri.getRawAuthority()
                + (path == null || path.isEmpty() ? "/" : path)
                + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()) + "*");
    }

    private static final class Rule {
        final String text, scheme, host;
        final int port;
        final boolean subdomains;
        final String path;
        final ScriptUrlPattern regex;
        Rule(String value) {
            if (value == null || value.length() > 8192) throw new IllegalArgumentException("排除规则为空或超过 8192 个字符");
            value = value.trim();
            if (ScriptUrlPattern.isRegex(value)) {
                regex = new ScriptUrlPattern(value); text = value;
                scheme = host = ""; port = -1; subdomains = false; path = null;
                return;
            }
            regex = null;
            if (value.equals("<all_urls>")) value = "*://*/*";
            if (value.isEmpty() || value.chars().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c))
                    || value.contains("#")) throw new IllegalArgumentException("规则不能包含空白或 # 片段，请使用 URL 匹配规则");
            Matcher match = PARTS.matcher(value);
            if (!match.matches()) throw new IllegalArgumentException("规则格式应为 *://example.com/path/*");
            scheme = match.group(1).toLowerCase(Locale.ROOT);
            String authority = match.group(2), portText = "";
            int separator = authority.lastIndexOf(':');
            if (separator > authority.lastIndexOf(']')) {
                portText = authority.substring(separator + 1);
                authority = authority.substring(0, separator);
                if (!portText.equals("*") && (!portText.matches("[0-9]{1,5}") || Integer.parseInt(portText) > 65535)) {
                    throw new IllegalArgumentException("端口应为 0–65535 或 *");
                }
            }
            port = portText.isEmpty() || portText.equals("*") ? -1 : Integer.parseInt(portText);
            subdomains = authority.startsWith("*.");
            String plain = subdomains ? authority.substring(2) : authority;
            if (plain.equals("*") && !subdomains) host = "*";
            else {
                if (!plain.startsWith("[")) plain = ScriptDomains.ascii(plain);
                URI test = RemoteUrls.webUri("https://" + plain + "/");
                if (test == null || !plain.equalsIgnoreCase(test.getHost()) || test.getPort() != -1
                        || subdomains && ScriptDomains.ip(plain)) throw new IllegalArgumentException("无效的域名或通配方式");
                host = plain.toLowerCase(Locale.ROOT);
            }
            String glob;
            try { glob = URI.create("https://example.test" + match.group(3)).toASCIIString().substring("https://example.test".length()); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException("路径中的特殊字符需要进行 URL 编码"); }
            path = glob;
            text = scheme + "://" + (subdomains ? "*." : "") + host
                    + (port == -1 ? "" : ":" + port) + glob;
        }

        boolean matches(URI uri) {
            if (regex != null) return regex.matches(uri.toString(), true);
            if (!scheme.equals("*") && !scheme.equalsIgnoreCase(uri.getScheme())) return false;
            String target = uri.getHost().toLowerCase(Locale.ROOT);
            if (!UserScript.matchHost(subdomains ? "*." + host : host, target)) return false;
            int actualPort = uri.getPort();
            if (actualPort == -1) actualPort = "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
            if (port != -1 && port != actualPort) return false;
            String rawPath = uri.getRawPath();
            if (rawPath == null || rawPath.isEmpty()) rawPath = "/";
            if (uri.getRawQuery() != null) rawPath += "?" + uri.getRawQuery();
            return UserScript.matchGlob(path, rawPath);
        }
    }
}
