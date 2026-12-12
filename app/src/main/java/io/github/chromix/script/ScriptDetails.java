package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Installed metadata for the native details page; declarations are not capability promises. */
public final class ScriptDetails {
    public static int bytes(UserScript script) { return script.source.getBytes(StandardCharsets.UTF_8).length; }

    public static String size(UserScript script) {
        int bytes = bytes(script);
        return bytes < 1024 ? bytes + " B" : String.format(Locale.getDefault(), "%.1f KiB", bytes / 1024.0);
    }

    public static String sites(UserScript script) {
        List<String> rows = new ArrayList<>();
        for (String key : new String[]{"match", "include", "exclude-match", "exclude"}) {
            for (String value : script.values(key)) rows.add("@" + key + "  " + value);
        }
        return String.join("\n", rows);
    }

    public static String features(UserScript script) {
        List<String> rows = new ArrayList<>();
        rows.add("运行时机：" + script.runAt);
        rows.add(script.metadata.containsKey("noframes") ? "执行范围：仅主框架" : "执行范围：匹配的主框架与子框架");
        List<String> grants = script.values("grant");
        rows.add(grants.isEmpty() || (grants.size() == 1 && grants.contains("none"))
                ? "权限：无 GM 特权 API" : "权限：" + String.join("、", grants));
        if (grants.contains("GM_cookie") || grants.contains("GM.cookie")) rows.add("Cookie：支持读取、写入和删除");
        for (String key : new String[]{"require", "resource", "connect", "inject-into", "top-level-await", "unwrap", "noframes"}) {
            for (String value : script.values(key)) rows.add("@" + key + (value.isEmpty() ? "" : "  " + value));
        }
        if (!script.limitations.isEmpty()) rows.add("暂不支持，脚本不会执行：" + String.join("、", script.limitations));
        return String.join("\n", rows);
    }

    public static String homepage(UserScript script) {
        return homepage(script, "");
    }

    public static String homepage(UserScript script, String sourceUrl) {
        String declared = declaredHome(script);
        if (!declared.isEmpty()) return declared;
        String inferred = sourceHome(sourceUrl);
        if (!inferred.isEmpty()) return inferred;
        for (String candidate : script.values("downloadURL")) {
            inferred = sourceHome(candidate);
            if (!inferred.isEmpty()) return inferred;
        }
        for (String candidate : script.values("updateURL")) {
            inferred = sourceHome(candidate);
            if (!inferred.isEmpty()) return inferred;
        }
        java.net.URI namespace = RemoteUrls.webUri(script.namespace);
        if (namespace != null && !namespace.getHost().equalsIgnoreCase("tampermonkey.net")
                && !namespace.getHost().equalsIgnoreCase("www.tampermonkey.net")) return script.namespace;
        return "";
    }

    private static String declaredHome(UserScript script) {
        for (String key : new String[]{"homepageURL", "homepage", "website", "source"}) {
            for (String value : script.values(key)) {
                if (RemoteUrls.webUri(value) != null) return value;
            }
        }
        return "";
    }

    /** Same well-known installation hosts used by Violentmonkey; no speculative URL guessing. */
    private static String sourceHome(String value) {
        java.net.URI uri = RemoteUrls.webUri(value);
        if (uri == null) return "";
        String host = uri.getHost().toLowerCase(Locale.ROOT), path = uri.getRawPath();
        if (path == null) return "";
        if (host.startsWith("update.") && (host.equals("update.greasyfork.org") || host.equals("update.sleazyfork.org"))) host = host.substring(7);
        if (host.equals("greasyfork.org") || host.equals("sleazyfork.org")) {
            java.util.regex.Matcher id = java.util.regex.Pattern.compile("^/(?:[^/]+/)?scripts/(\\d+)(?:[-/].*)?$").matcher(path);
            return id.matches() ? "https://" + host + "/scripts/" + id.group(1) : "";
        }
        String[] parts = path.split("/");
        if ((host.equals("github.com") || host.equals("raw.githubusercontent.com")) && parts.length >= 3) {
            return "https://github.com/" + parts[1] + "/" + parts[2];
        }
        if (host.equals("openuserjs.org") && parts.length >= 4
                && (parts[1].equals("install") || parts[1].equals("scripts"))) {
            return "https://openuserjs.org/scripts/" + parts[2] + "/" + parts[3].replaceFirst("(\\.min)?\\.user\\.js$", "");
        }
        return "";
    }

    public static String support(UserScript script, String sourceUrl) {
        for (String value : script.values("supportURL")) if (RemoteUrls.webUri(value) != null) return value;
        String home = homepage(script, sourceUrl), base = sourceHome(home);
        if (base.isEmpty()) return "";
        return base + (base.startsWith("https://greasyfork.org/") || base.startsWith("https://sleazyfork.org/") ? "/feedback" : "/issues");
    }

    public static String icon(UserScript script, String sourceUrl) {
        for (String key : new String[]{"icon", "iconURL", "defaulticon"}) for (String value : script.values(key)) {
            if (value.startsWith("data:image/") && value.length() <= 350_000) return value;
            String resolved = value;
            try { if (RemoteUrls.webUri(sourceUrl) != null) resolved = java.net.URI.create(sourceUrl).resolve(value).toString(); }
            catch (IllegalArgumentException ignored) { continue; }
            if (RemoteUrls.webUri(resolved) != null) return resolved;
        }
        return "";
    }
}
