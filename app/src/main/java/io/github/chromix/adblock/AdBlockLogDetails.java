// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;


import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ModuleLog.RequestStatus;
import java.util.List;
import io.github.chromix.adblock.AdBlockDecision.Origin;

/** Converts engine diagnostics into display fields before they enter the module history. */
public final class AdBlockLogDetails {
    static void complete(ModuleLog log, long id, AdBlockDecision decision, String outcome) {
        if (id == 0) return;
        RequestStatus status = switch (outcome) {
            case "allowed" -> RequestStatus.ALLOWED;
            case "blocked" -> RequestStatus.BLOCKED;
            case "rewritten" -> RequestStatus.REWRITTEN;
            case "substituted" -> RequestStatus.SUBSTITUTED;
            case "failed" -> RequestStatus.FAILED;
            default -> RequestStatus.UNKNOWN;
        };
        ModuleLog.Level level = switch (status) {
            case FAILED -> ModuleLog.Level.ERROR;
            case BLOCKED, REWRITTEN, SUBSTITUTED -> ModuleLog.Level.INFO;
            default -> ModuleLog.Level.DEBUG;
        };
        log.complete(id, status, safeRule(decision.rule()), details(decision, outcome), level);
    }

    static String details(AdBlockDecision decision, String outcome) {
        StringBuilder details = new StringBuilder();
        String reason = decision.reason();
        field(details, "原因", switch (reason) {
            case "rule", "network-rule" -> "命中拦截规则";
            case "exception-rule", "exception" -> "命中例外规则";
            case "no-match" -> "未命中规则";
            case "site-exception" -> "本站已设为例外";
            case "strict-bypass" -> "严格拦截临时放行";
            case "main-frame-not-supported" -> "主页面请求";
            case "unsupported" -> "不支持的请求类型";
            case "no-origin" -> "缺少来源文档";
            case "removeparam" -> "清理查询参数";
            case "redirect-resource" -> "使用内置替代资源";
            case "match-timeout" -> "匹配超时";
            case "match-failed" -> "匹配失败";
            case "disconnected" -> "连接已断开";
            case "disabled", "not-ready" -> "过滤未就绪";
            case "configuration-changed" -> "配置已更改";
            case "document-changed" -> "页面已变化";
            case "invalid-query-rewrite", "query-rewrite-limit", "invalid-decision" -> "规则结果无效或达到限制";
            default -> "";
        });
        field(details, "命中规则", safeRule(decision.rule()));
        sources(details, decision.origins());
        field(details, "改写地址", ModuleLog.safeOrigin(decision.rewriteUrl()));
        String evaluated = decision.evaluatedUrl();
        if (!evaluated.equals(decision.rewriteUrl())) field(details, "匹配地址", ModuleLog.safeOrigin(evaluated));
        String resource = decision.redirectResource();
        if ("substituted".equals(outcome)) field(details, "替代资源", resource);
        if (!decision.modifierStatus().isEmpty()) field(details, "修饰状态", "未应用修饰规则");
        List<AdBlockDecision.Modifier> modifiers = decision.modifiers();
        for (int i = 0; i < modifiers.size() && details.length() < 4096; i++) {
            AdBlockDecision.Modifier item = modifiers.get(i);
            field(details, "修饰规则", safeRule(item.rule()));
            sources(details, item.origins());
        }
        if (decision.modifiersTruncated()) details.append("\n…");
        return clip(details.toString());
    }
    /** Filter text comes from installed lists, never from request headers or bodies. */
    static String blockedDetails(AdBlockDecision decision) {
        StringBuilder out = new StringBuilder();
        List<Origin> origins = decision.origins();
        if (origins.isEmpty()) {
            out.append("订阅来源　未能定位\n命中规则　").append(decision.rule().isEmpty() ? "未提供" : decision.rule());
            return out.toString();
        }
        for (int i = 0; i < origins.size() && out.length() < 12 * 1024; i++) {
            Origin origin = origins.get(i);
            if (out.length() > 0) out.append("\n\n");
            String source = origin.source(), title = origin.title();
            if ("user-rules".equals(source)) title = "自定义规则";
            if (title.isEmpty()) title = ModuleLog.safeUrl(source);
            out.append("订阅来源　").append(title);
            String resource = ModuleLog.safeUrl(origin.resource());
            if (!resource.isEmpty()) out.append("\n子列表　").append(resource);
            int line = origin.line();
            if (line > 0) out.append(" · 第 ").append(line).append(" 行");
            String raw = origin.raw().isEmpty() ? decision.rule() : origin.raw();
            out.append("\n命中规则　").append(raw);
            if (origin.truncated()) out.append("…（规则过长，已截断）");
        }
        if (decision.originsTruncated()) out.append("\n…（还有其他来源）");
        return out.toString();
    }
    static String primaryRule(AdBlockDecision decision) {
        if (decision == null) return "";
        List<Origin> origins = decision.origins();
        if (!origins.isEmpty()) {
            String raw = origins.get(0).raw();
            if (!raw.isEmpty()) return raw;
        }
        return decision.rule();
    }

    static String primarySource(AdBlockDecision decision) {
        if (decision == null) return "";
        List<Origin> origins = decision.origins();
        if (origins.isEmpty()) return "";
        Origin first = origins.get(0);
        String source = first.source();
        if ("user-rules".equals(source)) return "自定义规则";
        String title = first.title();
        return title.isEmpty() ? ModuleLog.safeUrl(source) : title;
    }

    private static final java.util.regex.Pattern SAFE_RULE_PATTERN = java.util.regex.Pattern.compile(
            "^[\\x21-\\x7E&&[^?]]{1,256}$");
    private static final java.util.regex.Pattern SECRET_RULE_OPTION = java.util.regex.Pattern.compile(
            "(?i)(?:\\$|,)(?:header|requestheader|responseheader|cookie|authorization|token|auth)\\b");

    public static String safeRule(String rule) {
        if (rule == null || rule.isEmpty()) return "";
        if (rule.length() <= 256 && SAFE_RULE_PATTERN.matcher(rule).matches()
                && !SECRET_RULE_OPTION.matcher(rule).find()) {
            return rule;
        }
        return "请在规则来源中查看";
    }
    private static void sources(StringBuilder details, List<Origin> origins) {
        for (int i = 0; i < origins.size() && details.length() < 4096; i++) {
            Origin origin = origins.get(i);
            String source = origin.source();
            String resource = ModuleLog.safeOrigin(origin.resource());
            if (!resource.isEmpty()) field(details, "子列表", resource);
            field(details, "规则来源", ("user-rules".equals(source) ? "自定义规则" : ModuleLog.safeOrigin(source))
                    + " · 第 " + origin.line() + " 行");
        }
    }
    private static void field(StringBuilder out, String label, String value) {
        if (value.isEmpty() || out.length() >= 4096) return;
        if (out.length() > 0) out.append('\n');
        out.append(label).append("　").append(clip(value));
    }
    private static String clip(String text) { return text.length() > 4096 ? text.substring(0, 4096) + "…" : text; }
}
