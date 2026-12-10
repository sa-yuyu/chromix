package io.github.chromix.adblock;

import android.content.res.Resources;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.HashSet;
import java.util.Set;

public final class AdBlockPresets {
    private record Source(String title, String url, boolean enabled, boolean trusted, String country) {}

    private static final Source[] SOURCES = {
            new Source("EasyList", "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easylist.txt", true, false, ""),
            new Source("AdGuard Chinese", "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/platforms/extension/ublock/filters/224.txt", true, false, "CN"),
            new Source("AdGuard Mobile Ads", "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/platforms/extension/ublock/filters/11.txt", true, false, ""),
            new Source("uBlock filters", "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt", true, true, ""),
            new Source("EasyPrivacy", "https://raw.githubusercontent.com/easylist/easylist/gh-pages/easyprivacy.txt", false, false, ""),
            new Source("AdGuard Cookie Notices", "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/platforms/extension/ublock/filters/18.txt", false, false, "")
    };

    private AdBlockPresets() {}

    // Configurations written before origin was recorded used these earlier preset URLs.
    private static final Set<String> LEGACY_URLS = Set.of(
            "https://easylist.to/easylist/easylist.txt",
            "https://easylist.to/easylist/easyprivacy.txt",
            "https://filters.adtidy.org/extension/ublock/filters/224.txt",
            "https://filters.adtidy.org/extension/ublock/filters/11.txt",
            "https://filters.adtidy.org/extension/ublock/filters/18.txt",
            "https://ublockorigin.github.io/uAssets/filters/filters.txt");

    public static boolean isBuiltIn(JSONObject subscription) throws JSONException {
        if (subscription.has("builtIn")) return subscription.getBoolean("builtIn");
        String url = subscription.getString("url");
        for (Source source : SOURCES) {
            if (source.url.equals(url)) return true;
        }
        return LEGACY_URLS.contains(url);
    }

    static JSONArray select(JSONArray subscriptions, boolean builtIn) throws JSONException {
        JSONArray selected = new JSONArray();
        for (int i = 0; i < subscriptions.length(); i++) {
            JSONObject sub = subscriptions.getJSONObject(i);
            if (isBuiltIn(sub) == builtIn) selected.put(sub);
        }
        return selected;
    }

    public static JSONArray resetBuiltIns(JSONArray subscriptions, String country) throws JSONException {
        JSONArray result = select(subscriptions, false);
        addMissing(result, country);
        return result;
    }

    public static String systemCountry() {
        return Resources.getSystem().getConfiguration().getLocales().get(0).getCountry();
    }

    /** Append missing sources only. In particular, a matching user URL keeps its existing trust. */
    public static int addMissing(JSONArray subscriptions, String country) throws JSONException {
        Set<String> existing = new HashSet<>();
        for (int i = 0; i < subscriptions.length(); i++) {
            existing.add(subscriptions.getJSONObject(i).getString("url"));
        }
        int before = subscriptions.length();
        for (Source source : SOURCES) {
            if (!source.country.isEmpty() && !source.country.equalsIgnoreCase(country)) continue;
            if (!existing.add(source.url)) continue;
            JSONObject entry = new JSONObject().put("url", source.url).put("title", source.title)
                    .put("enabled", source.enabled).put("builtIn", true);
            if (source.trusted) entry.put("trusted", true);
            subscriptions.put(entry);
        }
        return subscriptions.length() - before;
    }
}
