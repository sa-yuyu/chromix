package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;

/** Shared immutable inputs for immediate injection and the startup cache. */
final class ScriptConfiguration {
    private ScriptConfiguration() {}

    static JSONObject build(ScriptStore.Entry entry, JSONObject assets) throws Exception {
        UserScript script = entry.script;
        JSONObject config = new JSONObject().put("id", entry.id).put("source", script.source)
                .put("runAt", script.runAt).put("topLevelAwait", script.topLevelAwait())
                .put("grants", new JSONArray(script.values("grant")));
        if (assets.has("error")) config.put("error", assets.getString("error"));
        else {
            config.put("requires", assets.getJSONArray("requires")).put("resources", assets.getJSONObject("resources"));
        }
        config.put("uuid", entry.id).put("updatedAt", entry.updatedAt);
        String update = script.values("updateURL").isEmpty() ? entry.sourceUrl : script.values("updateURL").get(0);
        if (!update.isEmpty() && !update.equalsIgnoreCase("none")) {
            try { config.put("updateUrl", ScriptRemote.url(update)); } catch (IllegalArgumentException ignored) { }
        }
        int metaStart = Math.max(0, script.source.indexOf("// ==UserScript=="));
        return config.put("info", new JSONObject(script.info()))
                .put("meta", script.source.substring(metaStart, script.source.indexOf("// ==/UserScript==") + 18));
    }
}
