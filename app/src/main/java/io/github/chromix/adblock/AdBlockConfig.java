package io.github.chromix.adblock;

import io.github.chromix.core.RemoteUrls;

import io.github.chromix.core.DownloadRequest;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/** Persistent user configuration for the blocker; downloaded lists and logs are stored separately. */
public final class AdBlockConfig {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TITLE_LENGTH = 200;
    private final String json;
    public final boolean enabled;
    public final int subscriptionCount;
    public final int customSubscriptionCount;
    public final int strippedTrustedSubscriptions;

    private enum Source { EDIT, BACKUP, STORED }

    private AdBlockConfig(JSONObject object, Source source) throws JSONException {
        boolean fromBackup = source == Source.BACKUP;
        checkSize(object.toString());
        if (!Integer.valueOf(2).equals(object.get("version"))) {
            throw new IllegalArgumentException("不支持的广告拦截配置版本");
        }
        enabled = requireBoolean(object, "enabled");
        String rules = requireString(object, "customRules");
        if (rules.getBytes(StandardCharsets.UTF_8).length > 1024 * 1024) {
            throw new IllegalArgumentException("自定义广告规则超过 1 MiB");
        }
        if (source != Source.STORED) AdBlockListDirectives.validateCustomRules(rules);
        JSONArray subscriptions = object.getJSONArray("subscriptions");
        int rawSubscriptionCount = subscriptions.length();
        if (rawSubscriptionCount > 100) throw new IllegalArgumentException("广告订阅超过 100 个");
        Set<String> urls = new HashSet<>();
        JSONArray canonicalSubscriptions = new JSONArray();
        int customCount = 0;
        int stripped = 0;
        for (int i = 0; i < rawSubscriptionCount; i++) {
            JSONObject subscription = subscriptions.getJSONObject(i);
            boolean builtIn = AdBlockPresets.isBuiltIn(subscription);
            if (fromBackup && builtIn) continue;
            String url = requireString(subscription, "url");
            URI uri = RemoteUrls.webUri(url);
            if (url.length() > 4096 || uri == null || !urls.add(url)) {
                throw new IllegalArgumentException("广告订阅网址无效或重复");
            }
            String title = requireString(subscription, "title");
            if (title.trim().isEmpty()) {
                title = DownloadRequest.urlPathBasename(url).trim();
                int extension = title.lastIndexOf('.');
                if (extension > 0 && extension < title.length() - 1) {
                    title = title.substring(0, extension).trim();
                }
                if (title.isEmpty()) title = uri.getHost();
                if (title.length() > MAX_TITLE_LENGTH) {
                    int end = Character.isHighSurrogate(title.charAt(MAX_TITLE_LENGTH - 1))
                            ? MAX_TITLE_LENGTH - 1 : MAX_TITLE_LENGTH;
                    title = title.substring(0, end);
                }
            } else if (title.length() > MAX_TITLE_LENGTH) {
                throw new IllegalArgumentException("广告订阅名称过长");
            }
            boolean subEnabled = requireBoolean(subscription, "enabled");
            boolean trusted = false;
            if (subscription.has("trusted")) {
                trusted = requireBoolean(subscription, "trusted");
                if (fromBackup) {
                    if (trusted) stripped++;
                    trusted = false;
                } else if (trusted && !url.toLowerCase(java.util.Locale.ROOT).startsWith("https://")) {
                    throw new IllegalArgumentException("仅 HTTPS 订阅源可设为受信任");
                }
            }
            if (!builtIn) customCount++;
            JSONObject entry = new JSONObject()
                    .put("url", url)
                    .put("title", title)
                    .put("enabled", subEnabled).put("builtIn", builtIn);
            if (trusted) entry.put("trusted", true);
            canonicalSubscriptions.put(entry);
        }
        subscriptionCount = canonicalSubscriptions.length();
        customSubscriptionCount = customCount;
        strippedTrustedSubscriptions = stripped;
        JSONArray sites = object.getJSONArray("disabledSites");
        if (sites.length() > 1000) throw new IllegalArgumentException("广告拦截站点例外超过 1000 个");
        Set<String> hosts = new HashSet<>();
        JSONArray canonicalSites = new JSONArray();
        for (int i = 0; i < sites.length(); i++) {
            Object value = sites.get(i);
            if (!(value instanceof String)) throw new IllegalArgumentException("广告拦截站点例外无效");
            String site = (String) value;
            String host = RemoteUrls.site("https://" + site + "/");
            if (site.isEmpty() || site.length() > 255 || !site.equalsIgnoreCase(host) || !hosts.add(host)) {
                throw new IllegalArgumentException("广告拦截站点例外必须是不重复的主机名");
            }
            canonicalSites.put(host);
        }
        json = new JSONObject()
                .put("version", 2)
                .put("enabled", enabled)
                .put("subscriptions", canonicalSubscriptions)
                .put("customRules", rules)
                .put("disabledSites", canonicalSites)
                .toString();
        // Generated titles and defaults also count towards the database read limit.
        checkSize(json);
    }

    private static void checkSize(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("广告拦截配置超过 2 MiB");
        }
    }

    private static String requireString(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof String)) throw new IllegalArgumentException("广告拦截字段无效：" + key);
        return (String) value;
    }

    private static boolean requireBoolean(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof Boolean)) throw new IllegalArgumentException("广告拦截开关无效：" + key);
        return (Boolean) value;
    }

    public static AdBlockConfig parse(JSONObject object) throws JSONException { return new AdBlockConfig(object, Source.EDIT); }

    public static AdBlockConfig parseForBackup(JSONObject object) throws JSONException { return new AdBlockConfig(object, Source.BACKUP); }

    /** Existing installations may contain invalid directives. Keep those rules editable. */
    public static AdBlockConfig fromStorage(JSONObject object) throws JSONException {
        return new AdBlockConfig(object, Source.STORED);
    }

    public AdBlockConfig withField(String field, Object value) throws JSONException {
        JSONObject updated = toJson().put(field, value);
        // Unrelated settings (including the off switch) never introduce new rule text.
        return "customRules".equals(field) ? parse(updated) : fromStorage(updated);
    }

    public AdBlockConfig withSiteEnabled(String site, boolean enabled) throws JSONException {
        JSONObject updated = toJson();
        JSONArray sites = updated.getJSONArray("disabledSites");
        for (int i = sites.length() - 1; i >= 0; i--) {
            if (site.equalsIgnoreCase(sites.getString(i))) sites.remove(i);
        }
        if (!enabled) sites.put(site);
        return fromStorage(updated);
    }

    public static AdBlockConfig defaults() throws JSONException {
        return parse(new JSONObject().put("version", 2).put("enabled", false)
                .put("subscriptions", new JSONArray())
                .put("customRules", "").put("disabledSites", new JSONArray()));
    }

    // Return a copy so neither the caller nor a backup preview can mutate validated configuration.
    public JSONObject toJson() throws JSONException { return new JSONObject(json); }

    public JSONObject toBackupJson() throws JSONException {
        JSONObject backup = toJson();
        AdBlockListDirectives.validateCustomRules(backup.getString("customRules"));
        return backup.put("subscriptions", AdBlockPresets.select(backup.getJSONArray("subscriptions"), false));
    }

    public static AdBlockConfig replaceUserData(AdBlockConfig base, AdBlockConfig incoming) throws JSONException {
        JSONObject restored = incoming.toJson();
        JSONArray subscriptions = AdBlockPresets.select(base.toJson().getJSONArray("subscriptions"), true);
        Set<String> urls = new HashSet<>();
        for (int i = 0; i < subscriptions.length(); i++) {
            urls.add(subscriptions.getJSONObject(i).getString("url"));
        }
        appendCustomSubscriptions(subscriptions, urls, restored.getJSONArray("subscriptions"));
        return parse(restored.put("subscriptions", subscriptions));
    }

    /** Merge incoming backup config into existing config without elevating trust or dropping existing items. */
    public static AdBlockConfig merge(AdBlockConfig base, AdBlockConfig incoming) throws JSONException {
        JSONObject cur = base.toJson(), add = incoming.toJson();
        JSONArray mergedSubs = new JSONArray();
        Set<String> seenUrls = new HashSet<>();
        JSONArray baseSubs = cur.getJSONArray("subscriptions");
        for (int i = 0; i < baseSubs.length(); i++) {
            JSONObject sub = baseSubs.getJSONObject(i);
            seenUrls.add(sub.getString("url"));
            mergedSubs.put(sub);
        }
        appendCustomSubscriptions(mergedSubs, seenUrls, add.getJSONArray("subscriptions"));
        JSONArray mergedSites = new JSONArray();
        Set<String> seenSites = new HashSet<>();
        for (JSONArray src : new JSONArray[]{cur.getJSONArray("disabledSites"), add.getJSONArray("disabledSites")}) {
            for (int i = 0; i < src.length(); i++) {
                String host = src.getString(i);
                if (seenSites.add(host.toLowerCase(java.util.Locale.ROOT))) mergedSites.put(host);
            }
        }
        String mergedRules = mergeRuleLines(cur.getString("customRules"), add.getString("customRules"));
        return parse(new JSONObject()
                .put("version", 2)
                .put("enabled", cur.getBoolean("enabled") || add.getBoolean("enabled"))
                .put("subscriptions", mergedSubs)
                .put("customRules", mergedRules)
                .put("disabledSites", mergedSites));
    }

    private static void appendCustomSubscriptions(JSONArray target, Set<String> seenUrls, JSONArray source)
            throws JSONException {
        for (int i = 0; i < source.length(); i++) {
            JSONObject sub = source.getJSONObject(i);
            if (AdBlockPresets.isBuiltIn(sub)) continue;
            String url = sub.getString("url");
            if (seenUrls.add(url)) {
                target.put(new JSONObject()
                        .put("url", url)
                        .put("title", sub.getString("title"))
                        .put("enabled", sub.getBoolean("enabled")).put("builtIn", false));
            }
        }
    }

    public static int countRuleLines(String rules) {
        if (rules == null || rules.isEmpty()) return 0;
        int count = 0;
        for (String line : rules.split("\\r?\\n")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("!")) count++;
        }
        return count;
    }

    private static String mergeRuleLines(String base, String incoming) {
        StringBuilder out = new StringBuilder();
        Set<String> seen = new HashSet<>();
        for (String block : new String[]{base, incoming}) {
            AdBlockRuleText rules = new AdBlockRuleText(block.replace("\r\n", "\n").replace('\r', '\n'));
            for (int i = 0; i < rules.size(); i++) {
                String rule = rules.get(i);
                // Identical lines in different branches have different meanings.
                if (rule.startsWith("!#if ")) {
                    StringBuilder group = new StringBuilder(rule);
                    int depth = 1;
                    while (depth > 0 && i + 1 < rules.size()) {
                        String next = rules.get(++i);
                        group.append('\n').append(next);
                        if (next.startsWith("!#if ")) depth++;
                        else if (next.trim().equals("!#endif")) depth--;
                    }
                    rule = group.toString();
                }
                if (seen.add(rule)) {
                    if (out.length() > 0) out.append('\n');
                    out.append(rule);
                }
            }
        }
        return out.toString();
    }
}
