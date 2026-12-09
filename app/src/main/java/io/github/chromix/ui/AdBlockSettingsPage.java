package io.github.chromix.ui;




import io.github.chromix.BuildConfig;
import io.github.chromix.script.ScriptSelfTest;
import io.github.chromix.adblock.AdBlockSelfTest;
import android.app.Activity;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** AdBlock settings overview, diagnostic self-test screen, and quick allow-rule actions. */
final class AdBlockSettingsPage {
    private AdBlockSettingsPage() {}

    static View overview(NativeScriptUi ui, ChromeSettingsPages.Page page) {
        NativePreferences prefs = new NativePreferences(page, route -> ui.pages.open(page.activity, route));
        LinearLayout contents = prefs.contents;
        Context context = contents.getContext();
        LinearLayout overview = ui.card(contents);
        overview.setPadding(NativeScriptUi.dp(context, 20), NativeScriptUi.dp(context, 20),
                NativeScriptUi.dp(context, 20), NativeScriptUi.dp(context, 20));
        ui.secondary(overview, "运行状态");
        TextView status = ui.text(overview, "", 24);
        status.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        LinearLayout metrics = ui.actions(overview);
        metrics.setPadding(0, NativeScriptUi.dp(context, 20), 0, 0);
        TextView[] values = new TextView[2];
        String[] labels = {"规则数量", "累计拦截"};
        for (int i = 0; i < labels.length; i++) {
            LinearLayout metric = new LinearLayout(context);
            metric.setOrientation(LinearLayout.VERTICAL);
            metric.setPaddingRelative(i == 0 ? 0 : NativeScriptUi.dp(context, 12), 0,
                    i == 0 ? NativeScriptUi.dp(context, 12) : 0, 0);
            metrics.addView(metric, new LinearLayout.LayoutParams(0, -2, 1));
            values[i] = ui.text(metric, "—", 28);
            values[i].setMaxLines(1);
            values[i].setAutoSizeTextTypeUniformWithConfiguration(12, 28, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
            values[i].setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            values[i].setLayoutParams(new LinearLayout.LayoutParams(-1, -2));
            ui.secondary(metric, labels[i]);
        }
        for (String[] entry : new String[][]{{"订阅来源", "adblock_subscriptions"},
                {"自定义规则", "adblock_rules"}, {"站点例外", "adblock_sites"}}) {
            prefs.link(prefs.screen, entry[0], "", entry[1]);
        }
        java.text.NumberFormat numbers = java.text.NumberFormat.getIntegerInstance();
        page.refresh = () -> {
            if (!ui.alive(page.activity) || page.leaving) return;
            String state = ui.adblock.briefStatus();
            if (!TextUtils.equals(status.getText(), state)) status.setText(state);
            long[] counts = {ui.adblock.ruleCount(), ui.adblock.totalBlocked()};
            for (int i = 0; i < values.length; i++) {
                String value = counts[i] < 0 ? "—" : numbers.format(counts[i]);
                if (!TextUtils.equals(values[i].getText(), value)) values[i].setText(value);
                String description = labels[i] + "，" + (counts[i] < 0 ? "尚未加载" : value);
                if (!TextUtils.equals(values[i].getContentDescription(), description)) {
                    values[i].setContentDescription(description);
                }
            }
        };
        Runnable changed = () -> { if (page.active) page.refresh.run(); };
        prefs.root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                ui.adblock.observeStatus(changed);
                page.refresh.run();
            }
            @Override public void onViewDetachedFromWindow(View view) {
                ui.adblock.removeStatusObserver(changed);
            }
        });
        page.refresh.run();
        return prefs.root;
    }

    static void selfTestPreferences(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs,
            ScriptSelfTest scriptSelfTest) {
        Activity activity = page.activity;
        if (!BuildConfig.DEBUG) {
            prefs.row(prefs.screen, "自动测试仅在测试版可用", "正式版已隐藏内置自动测试。", null);
            return;
        }
        AdBlockSelfTest test = ui.adblock.selfTest;
        Object status = prefs.row(prefs.screen, "测试状态", test.summary(), null);
        prefs.row(prefs.screen, "运行全部测试", "自动打开本机测试网页，请保持标签页在前台。", () -> {
            if (scriptSelfTest.isBusy() || ui.adblock.preparing()) {
                throw new IllegalStateException("请等待用户脚本测试或订阅更新结束");
            }
            test.start(activity);
        });
        prefs.row(prefs.screen, "按分组运行", "仅运行订阅引擎、网页拦截或 Scriptlet/短命框架压测", () -> {
            if (scriptSelfTest.isBusy() || ui.adblock.preparing()) {
                throw new IllegalStateException("请等待用户脚本测试或订阅更新结束");
            }
            AdBlockSelfTest.Group[] groups = AdBlockSelfTest.Group.values();
            String[] labels = new String[groups.length];
            for (int i = 0; i < groups.length; i++) labels[i] = groups[i].label;
            ui.showGroupPicker(activity, "选择广告拦截测试分组", labels, idx -> test.start(activity, groups[idx]));
        });
        prefs.row(prefs.screen, "重跑失败项", "仅重新执行包含上次失败用例的分组，保留其余结果", () -> {
            if (scriptSelfTest.isBusy() || ui.adblock.preparing()) {
                throw new IllegalStateException("请等待用户脚本测试或订阅更新结束");
            }
            if (!test.retryFailed(activity)) ui.toast(activity, "当前没有失败项");
        });
        prefs.row(prefs.screen, "停止测试", "保留已完成结果并清理临时数据", test::cancel);
        prefs.row(prefs.screen, "复制完整报告", "包含环境头、原生桥接状态、逐项耗时与结果",
                () -> ui.copySelfTestReport(activity, "广告拦截自动测试", test.report(false)));
        prefs.row(prefs.screen, "仅复制失败与诊断", "仅复制环境摘要、失败用例与 JS 异常快照",
                () -> ui.copySelfTestReport(activity, "广告拦截失败诊断", test.report(true)));
        Object category = prefs.category("测试结果");
        Object failedSummary = prefs.row(category, "失败项汇总", "当前无失败项", null);
        Map<String, Object> rows = new LinkedHashMap<>();
        AdBlockSelfTest.CASES.forEach((id, name) -> rows.put(id, prefs.row(category, name, "", null)));
        prefs.row(prefs.screen, "测试说明", "使用独立临时数据；不修改订阅，不计入累计拦截。"
                + "内置用例通过不代表所有网站均有效。", null);
        page.refresh = () -> {
            if (!ui.alive(activity)) return;
            prefs.summary(status, test.summary());
            List<String> failedNames = new ArrayList<>();
            rows.forEach((id, row) -> {
                ScriptSelfTest.Result result = test.result(id);
                if ("failed".equals(result.status)) failedNames.add(AdBlockSelfTest.CASES.get(id));
                prefs.summary(row, result.labelWithDuration() + (result.detail.isEmpty() ? "" : " · " + result.detail));
            });
            prefs.summary(failedSummary, failedNames.isEmpty() ? "当前无失败项"
                    : "共 " + failedNames.size() + " 项失败：" + String.join("、", failedNames));
        };
        test.observe(page.refresh);
        page.refresh.run();
    }

    static void appendAllowRule(NativeScriptUi ui, Activity activity, View anchor, String rule) {
        try {
            JSONObject latest = ui.adblockConfig();
            String existing = latest.optString("customRules", "");
            for (String line : existing.split("\\R")) {
                if (line.trim().equalsIgnoreCase(rule)) {
                    if (anchor != null) NativeUi.snackbar(anchor, "放行规则已存在：" + rule, null, null);
                    else ui.toast(activity, "放行规则已存在：" + rule);
                    return;
                }
            }
            String next = existing.isEmpty() ? rule : (existing.endsWith("\n") ? existing + rule : existing + "\n" + rule);
            ui.adblock.save("customRules", next, latest.toString());
            if (anchor != null) {
                NativeUi.snackbar(anchor, "已放行 " + rule, "撤销", () -> removeRule(ui, activity, anchor, rule));
            } else {
                ui.toast(activity, "已添加放行规则 " + rule + "，刷新页面后生效");
            }
        } catch (Exception failure) {
            ui.toast(activity, "添加放行规则失败：" + failure.getMessage());
        }
    }

    private static void removeRule(NativeScriptUi ui, Activity activity, View anchor, String rule) {
        try {
            JSONObject latest = ui.adblockConfig();
            String existing = latest.optString("customRules", "");
            StringBuilder kept = new StringBuilder();
            boolean removed = false;
            for (String line : existing.split("\\R")) {
                if (!removed && line.trim().equalsIgnoreCase(rule)) {
                    removed = true;
                    continue;
                }
                if (kept.length() > 0) kept.append('\n');
                kept.append(line);
            }
            if (!removed) return;
            ui.adblock.save("customRules", kept.toString(), latest.toString());
            if (anchor != null) NativeUi.snackbar(anchor, "已撤销放行规则 " + rule, null, null);
        } catch (Exception failure) {
            ui.toast(activity, "撤销失败：" + failure.getMessage());
        }
    }
}
