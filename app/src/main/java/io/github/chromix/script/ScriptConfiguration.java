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
        try {
            String update = ScriptRemote.updateSources(script, entry.sourceUrl).checkUrl();
            if (!update.isEmpty()) config.put("updateUrl", update);
        } catch (IllegalArgumentException ignored) { /* Invalid update metadata only affects update checks. */ }
        return config.put("info", new JSONObject(script.info())).put("meta", script.metadataBlock());
    }
}
