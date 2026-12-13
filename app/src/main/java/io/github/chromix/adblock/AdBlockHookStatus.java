// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;


import io.github.chromix.host.HookStatus;
import java.util.ArrayList;
import java.util.List;

/** Observed production runtime capabilities, not additional LSPosed hook handles or self-test results. */
public final class AdBlockHookStatus {
    public record Tab(int id, boolean ready, String failure, long observed, long confirmed, long failOpen,
                      String cosmetics, String scriptlets, boolean scriptletFailure) { }
    public record Entry(String id, String title, String summary, String details, HookStatus.Health health) { }

    static List<Entry> entries(boolean enabled, boolean preparing, boolean engineReady, String engineStatus,
                               long rules, long scriptletRules, List<Tab> tabs) {
        long connected = tabs.stream().filter(Tab::ready).count();
        long failed = tabs.stream().filter(tab -> tab.failure != null).count();
        long observed = 0, confirmed = 0, failOpen = 0;
        StringBuilder connections = new StringBuilder(), cosmetics = new StringBuilder(), scriptlets = new StringBuilder();
        for (Tab tab : tabs) {
            observed += tab.observed; confirmed += tab.confirmed; failOpen += tab.failOpen;
            connections.append("\n标签页 ").append(tab.id).append("：")
                    .append(tab.failure != null ? tab.failure : tab.ready ? "Fetch 已获确认" : "等待连接");
            cosmetics.append("\n标签页 ").append(tab.id).append("：").append(tab.cosmetics);
            scriptlets.append("\n标签页 ").append(tab.id).append("：").append(tab.scriptlets);
        }
        String idle = !enabled ? "已关闭" : !engineReady ? preparing ? "规则准备中" : "引擎未就绪" : "等待网页连接";
        boolean scriptletFailure = tabs.stream().anyMatch(Tab::scriptletFailure);
        List<Entry> result = new ArrayList<>();
        result.add(new Entry("engine", "广告规则引擎", !enabled ? "已关闭" : engineReady ? "可用 · " + rules + " 条规则" : idle,
                engineStatus + (scriptletRules >= 0 ? "\nScriptlet 规则：" + scriptletRules : "") + "\n状态来自生产引擎。",
                !enabled ? HookStatus.Health.OFF : engineReady ? HookStatus.Health.OK
                        : preparing ? HookStatus.Health.PENDING : HookStatus.Health.ERROR));
        result.add(new Entry("connection", "广告请求入口", !enabled ? idle : connected > 0 ? "已连接 " + connected + " 个标签页"
                + (failed > 0 ? " · " + failed + " 个异常" : "") : failed > 0 ? "连接异常 · " + failed + " 个标签页" : idle,
                "Page / Network / Fetch 的当前连接与协议确认。" + connections,
                !enabled ? HookStatus.Health.OFF : failed > 0 || (!engineReady && !preparing) ? HookStatus.Health.ERROR
                        : connected > 0 ? HookStatus.Health.OK : HookStatus.Health.PENDING));
        result.add(new Entry("requests", "请求回调与动作确认", !enabled ? idle : observed == 0 ? "尚未观察到请求回调"
                : "已接收 " + observed + " · 已确认 " + confirmed + " · 故障放行 " + failOpen,
                "只统计当前生产连接。确认包含放行、拦截、参数清理和替代资源，不等于拦截数量或测试通过。",
                !enabled ? HookStatus.Health.OFF : observed == 0 ? HookStatus.Health.PENDING
                        : failOpen > 0 && confirmed == 0 ? HookStatus.Health.ERROR
                        : failOpen > 0 ? HookStatus.Health.PENDING : HookStatus.Health.OK));
        result.add(new Entry("cosmetics", "元素隐藏入口", !enabled || connected == 0 ? idle : "查看各标签页执行状态",
                "隔离环境与样式应用的实际状态；协议确认不代表视觉效果验收。" + cosmetics,
                !enabled ? HookStatus.Health.OFF : connected == 0 ? HookStatus.Health.PENDING : HookStatus.Health.OK));
        result.add(new Entry("scriptlets", "Scriptlet 新文档入口", !enabled ? idle : scriptletRules == 0 ? "没有适用的规则"
                : scriptletFailure ? "存在注册或同步调用异常" : connected == 0 ? idle : "查看注册与执行状态",
                "预注册与观察到执行分别记录；调用次数不等于广告拦截数量，异步效果仍需页面验证。" + scriptlets,
                !enabled ? HookStatus.Health.OFF : scriptletRules == 0 ? HookStatus.Health.NO_RULES
                        : scriptletFailure ? HookStatus.Health.ERROR
                        : connected == 0 ? HookStatus.Health.PENDING : HookStatus.Health.OK));
        return result;
    }
}
