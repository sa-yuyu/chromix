package io.github.chromix.script;

import org.json.JSONArray;
import org.json.JSONObject;

/** Late, explicit @grant none scripts only. Never serialize the bridge configuration into a live page. */
final class PlainPopup {
    private PlainPopup() {}

    static String expression(JSONObject config, double origin, String url, String version, JSONObject platform) throws Exception {
        JSONObject info = new JSONObject().put("scriptHandler", "chromix").put("version", version)
                .put("injectInto", "page").put("sandboxMode", "MAIN_WORLD").put("isIncognito", false)
                .put("script", config.getJSONObject("info")).put("scriptMetaStr", config.optString("meta"))
                .put("scriptSource", config.getString("source")).put("platform", platform)
                .put("uuid", config.optString("uuid", config.optString("id")))
                .put("scriptWillUpdate", config.optBoolean("willUpdate"))
                .put("scriptUpdateURL", config.optString("updateUrl")).put("downloadMode", "native");
        if (config.has("updatedAt")) info.put("scriptLastModified", config.get("updatedAt"));
        StringBuilder body = new StringBuilder();
        JSONArray requires = config.optJSONArray("requires");
        if (requires != null) for (int i = 0; i < requires.length(); i++) {
            body.append(requires.getString(i)).append("\n;\n");
        }
        body.append(config.getString("source")).append('\n');
        String guard = "window === window.top && window.opener && window.opener.location.origin === location.origin"
                + " && performance.timeOrigin === " + origin + " && location.href === " + JSONObject.quote(url);
        // Compile directly in the selected context; no Function constructor or page-owned GM transport.
        return "(async () => { const matches = () => { try { return " + guard + "; } catch (_) { return false; } };"
                + "if (!matches()) return false;"
                + "if (document.readyState === 'loading') await new Promise(r => "
                + "document.addEventListener('DOMContentLoaded', () => r(), {once:true}));"
                + ("document-idle".equals(config.getString("runAt")) ? "await new Promise(r => setTimeout(r,0));" : "")
                + "if (!matches()) return false; const GM_info = " + info + "; ("
                + (config.optBoolean("topLevelAwait") ? "async " : "")
                + "function(GM_info,GM,unsafeWindow){\n" + body
                + "}).call(window,GM_info,{__proto__:null,info:GM_info});return true;})()";
    }
}
