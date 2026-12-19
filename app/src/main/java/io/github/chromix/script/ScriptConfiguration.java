package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;

/** Shared immutable inputs for immediate injection and the startup cache. */
final class ScriptConfiguration {
    // VM exposes the script preference even when @updateURL disables actual checks.
    // Chromix has no per-script override, so use the VM default.
    private static final boolean CHECK_FOR_UPDATES = true;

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
        JSONObject meta = new JSONObject(script.info()).put("options", options(entry.updatedAt));
        return config.put("willUpdate", CHECK_FOR_UPDATES).put("info", meta).put("meta", script.metadataBlock());
    }

    private static JSONObject options(long modified) throws Exception {
        JSONObject overrides = new JSONObject().put("merge_tags", true);
        for (String kind : java.util.List.of("matches", "includes", "excludes", "exclude_matches")) {
            overrides.put("merge_" + kind, true).put("use_" + kind, new JSONArray());
        }
        return new JSONObject().put("check_for_updates", CHECK_FOR_UPDATES)
                .put("inject_into", JSONObject.NULL).put("noframes", JSONObject.NULL)
                .put("run_at", JSONObject.NULL).put("override", overrides)
                .put("tags", new JSONArray()).put("user_modified", modified);
    }
}
