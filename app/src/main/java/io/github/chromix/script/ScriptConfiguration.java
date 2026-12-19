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
        config.put("uuid", entry.id);
        boolean willUpdate = false;
        try {
            willUpdate = !ScriptRemote.updateSources(script, entry.sourceUrl).checkUrl().isEmpty();
        } catch (IllegalArgumentException ignored) { /* Invalid update metadata only affects update checks. */ }
        JSONObject meta = new JSONObject(script.info()).put("options", options(willUpdate, entry.updatedAt));
        return config.put("willUpdate", willUpdate).put("info", meta).put("meta", script.metadataBlock());
    }

    private static JSONObject options(boolean willUpdate, long modified) throws Exception {
        JSONObject overrides = new JSONObject().put("merge_tags", true);
        for (String kind : java.util.List.of("matches", "includes", "excludes", "exclude_matches")) {
            overrides.put("merge_" + kind, true).put("use_" + kind, new JSONArray());
        }
        return new JSONObject().put("check_for_updates", willUpdate)
                .put("inject_into", JSONObject.NULL).put("noframes", JSONObject.NULL)
                .put("run_at", JSONObject.NULL).put("override", overrides)
                .put("tags", new JSONArray()).put("user_modified", modified);
    }
}
