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
        if (instance.trace() == null) return;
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
                if (count > 0) log.scriptOutputDropped(entry.id, entry.script.name, instance.url, Math.min(count, Integer.MAX_VALUE));
            } else if (output.opt("text") instanceof String text) {
                if (text.length() > 8192 || (bytes += (id.length() + text.length()) * 2) > 32000) break;
                log.scriptOutput(entry.id, entry.script.name, instance.url, text);
            }
        }
    }

    private void scriptError(ScriptStore.Entry entry, String category, int count) {
        log.scriptError(entry.id, entry.script.name, category, count);
    }

    private static void bridge(Instance instance, ModuleLog.Level level, String code, String status) {
        ScriptTrace trace = instance.trace();
        if (trace != null) instance.bridgeIncident = trace.bridge(instance.bridgeIncident, level, code, status,
                instance.missedCallbacks, instance.replies.size() + instance.pendingCookieReads.size());
    }

    static void missed(Instance instance) {
        if (++instance.missedCallbacks < 3) return;
        instance.failure = "等待页面恢复响应";
        if (instance.missedCallbacks == 3) {
            bridge(instance, ModuleLog.Level.WARN, "SM-BRIDGE-LOST", "等待页面恢复响应");
            if (instance.bridgeIncident != 0) instance.transfers.stalled();
        }
    }

    static void acknowledged(Instance instance, JSONObject result) {
        ScriptTrace trace = instance.trace();
        if (trace != null && instance.earlyHandle.mainFrame() && result.opt("hidden") instanceof Boolean hidden)
            trace.visibility(hidden);
        if (instance.bridgeIncident != 0)
            bridge(instance, ModuleLog.Level.INFO, "SM-BRIDGE-RESTORED", "已恢复");
        instance.bridgeIncident = 0;
        instance.missedCallbacks = 0;
        instance.failure = null;
    }

    static void end(Instance instance) {
        if (instance.bridgeIncident == 0) return;
        bridge(instance, ModuleLog.Level.INFO, "SM-BRIDGE-END", "停止重试");
        instance.bridgeIncident = 0;
    }

    void instanceError(Instance instance, String reason) {
        instance.failure = reason;
        bridge(instance, ModuleLog.Level.ERROR, "SM-BRIDGE-FAILED", "处理失败");
        instance.bridgeIncident = 0;
    }
}
