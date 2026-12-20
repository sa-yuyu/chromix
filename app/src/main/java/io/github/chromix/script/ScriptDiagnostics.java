// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.core.ModuleLog;
import io.github.chromix.script.ScriptEngine.Instance;
import org.json.JSONArray;
import org.json.JSONObject;

final class ScriptDiagnostics {
    private final ScriptEngine engine;
    private final ModuleLog log;

    ScriptDiagnostics(ScriptEngine engine, ModuleLog log) {
        this.engine = engine;
        this.log = log;
    }

    void record(Instance instance, JSONObject result) {
        if (instance.incognito()) return;
        recordErrors(instance, result.optJSONArray("errors"));
        recordLogs(instance, result.optJSONArray("logs"), false);
        recordLogs(instance, result.optJSONArray("logDrops"), true);
    }

    private void recordErrors(Instance instance, JSONArray errors) {
        if (errors == null) return;
        for (int i = 0; i < Math.min(errors.length(), 16); i++) {
            JSONObject error = errors.optJSONObject(i);
            if (error == null) continue;
            String id = error.optString("id");
            if (!instance.sources.containsKey(id)) continue;
            ScriptStore.Entry entry = engine.authorized(instance, id);
            if (entry == null) continue;
            String category = switch (error.optString("category")) {
                case "TypeError", "RangeError", "ReferenceError", "SyntaxError", "URIError",
                        "EvalError", "DOMException", "AggregateError" -> error.optString("category");
                default -> "Error";
            };
            int count = error.optInt("count");
            if (count > 0) scriptError(entry, category, count);
        }
    }
    private void recordLogs(Instance instance, JSONArray outputs, boolean dropped) {
        if (!instance.bridge || outputs == null) return;
        int bytes = 0;
        for (int i = 0; i < Math.min(outputs.length(), 100); i++) {
            JSONObject output = outputs.optJSONObject(i);
            if (output == null) continue;
            String id = output.optString("id");
            if (!instance.sources.containsKey(id)) continue;
            ScriptStore.Entry entry = engine.authorized(instance, id);
            if (entry == null || !ScriptEngine.grant(entry.script, "GM_log", "GM.log")) continue;
            if (dropped) {
                long count = output.optLong("count");
                if (count > 0) log.scriptOutputDropped(entry.script.name, instance.url, Math.min(count, Integer.MAX_VALUE));
            } else if (output.opt("text") instanceof String text) {
                if (text.length() > 8192 || (bytes += (id.length() + text.length()) * 2) > 32000) break;
                log.scriptOutput(entry.script.name, instance.url, text);
            }
        }
    }

    private void scriptError(ScriptStore.Entry entry, String category, int count) {
        log.error(ModuleLog.Source.SCRIPT, entry.id, ModuleLog.scriptName(entry.script.name), category, count);
    }
    void instanceError(Instance instance, String reason) {
        instance.failure = reason;
        if (!instance.incognito()) {
            log.error(ModuleLog.Source.SCRIPT, "runtime", "脚本运行环境", reason, 1);
        }
    }
}
