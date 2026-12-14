package io.github.chromix.selftest;

import io.github.chromix.core.DiagnosticMessages;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

public final class SelfTestReport {
    private SelfTestReport() {}

    public static String formatSeconds(long ms) {
        return ms < 1000 ? ms + " ms" : String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
    }

    public static JSONObject formatDebugStatus(boolean busy, boolean running, String summary, String launchUrl,
            long durationMs, List<String> order, Map<String, SelfTestResult> snapshot) {
        try {
            long passed = 0, failed = 0, skipped = 0, pending = 0, cancelled = 0;
            JSONArray rows = new JSONArray();
            for (String id : order) {
                SelfTestResult r = snapshot.get(id);
                if (r == null) continue;
                switch (r.status) {
                    case "passed" -> passed++;
                    case "failed" -> failed++;
                    case "skipped" -> skipped++;
                    case "cancelled" -> cancelled++;
                    default -> pending++;
                }
                String detail = r.detail == null ? "" : r.detail.replace('\n', ' ').replace('\r', ' ').trim();
                if (detail.length() > 240) detail = detail.substring(0, 240) + "...";
                rows.put(new JSONObject().put("id", id).put("status", r.status)
                        .put("detail", detail).put("durationMs", r.durationMs));
            }
            String safeSummary = summary == null ? "" : summary.replace('\n', ' ').replace('\r', ' ').trim();
            return new JSONObject().put("busy", busy).put("running", running)
                    .put("summary", safeSummary)
                    .put("launchUrl", launchUrl == null ? "" : launchUrl)
                    .put("durationMs", durationMs)
                    .put("passed", passed).put("failed", failed).put("skipped", skipped)
                    .put("pending", pending).put("cancelled", cancelled)
                    .put("results", rows);
        } catch (org.json.JSONException failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static String formatReport(String title, String version, String browser, String abi, String bridge,
                               long startedAt, long totalDurationMs, String summary,
                               Map<String, String> cases, Map<String, SelfTestResult> results,
                               String sessionDiag, List<String> jsExceptions, boolean failuresOnly) {
        return formatReport(null, title, version, browser, abi, bridge, startedAt, totalDurationMs, summary, cases, results, sessionDiag, jsExceptions, failuresOnly);
    }

    public static String formatReport(android.content.res.Resources strings, String title, String version, String browser, String abi, String bridge,
                               long startedAt, long totalDurationMs, String summary,
                               Map<String, String> cases, Map<String, SelfTestResult> results,
                               String sessionDiag, List<String> jsExceptions, boolean failuresOnly) {
        StringBuilder text = new StringBuilder(title)
                .append((strings == null ? "\n模块：" : "\n" + strings.getString(io.github.chromix.R.string.report_module) + ": ")).append(version)
                .append("\nChrome：").append(DiagnosticMessages.display(strings, browser)).append(" (").append(abi).append(')')
                .append((strings == null ? "\n原生桥接：" : "\n" + strings.getString(io.github.chromix.R.string.report_bridge) + ": ")).append(bridge)
                .append((strings == null ? "\n时间：" : "\n" + strings.getString(io.github.chromix.R.string.report_time) + ": ")).append(startedAt == 0 ? (strings == null ? "尚未运行" : strings.getString(io.github.chromix.R.string.report_never))
                        : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(startedAt)));
        if (totalDurationMs >= 0) text.append((strings == null ? "\n耗时：" : "\n" + strings.getString(io.github.chromix.R.string.report_duration) + ": ")).append(formatSeconds(totalDurationMs));
        text.append('\n').append(summary).append('\n');

        List<String> ordered = new ArrayList<>();
        List<String> failed = new ArrayList<>(), others = new ArrayList<>();
        for (String id : cases.keySet()) {
            SelfTestResult r = results.get(id);
            if (r != null && "failed".equals(r.status)) failed.add(id);
            else others.add(id);
        }
        ordered.addAll(failed);
        if (!failuresOnly) ordered.addAll(others);
        if (failuresOnly && failed.isEmpty()) {
            text.append((strings == null ? "\n（无失败项）" : "\n" + strings.getString(io.github.chromix.R.string.no_failures)));
        } else {
            for (String id : ordered) {
                SelfTestResult r = results.get(id);
                if (r == null) continue;
                text.append('\n').append(strings == null ? r.labelWithDuration() : r.labelWithDuration(strings)).append(" · ").append(cases.get(id));
                if (!r.detail.isEmpty()) text.append("\n  ").append(DiagnosticMessages.display(strings, r.detail));
            }
        }
        if ((sessionDiag != null && !sessionDiag.isEmpty()) || (jsExceptions != null && !jsExceptions.isEmpty())) {
            text.append((strings == null ? "\n\n诊断快照：" : "\n\n" + strings.getString(io.github.chromix.R.string.report_diag) + ": "));
            if (sessionDiag != null && !sessionDiag.isEmpty()) text.append("\n  ").append(DiagnosticMessages.display(strings, sessionDiag));
            if (jsExceptions != null && !jsExceptions.isEmpty()) {
                for (String ex : jsExceptions) text.append((strings == null ? "\n  JS异常：" : "\n  " + strings.getString(io.github.chromix.R.string.report_exception) + ": ")).append(ex);
            }
        }
        return text.toString();
    }
}
