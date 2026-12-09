// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;




import io.github.chromix.adblock.AdBlockHookStatus;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.ChromixPolicy;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Scannable M3 Expressive status page for Java hooks, native bridge, and AdBlock runtime entries. */
public final class HookStatusPage {
    record Item(String title, String summary, String details, HookStatus.Health health, String badge) { }

    final View root;
    private final ChromeSettingsPages.Page page;
    private final Activity activity;
    private final Context context;
    private final NativeUi material;
    private final AdBlockService adblock;
    private final LinearLayout contents;

    HookStatusPage(ChromeSettingsPages.Page page, NativeUi material, AdBlockService adblock) {
        this.page = page;
        this.activity = page.activity;
        this.context = NativeUi.settingsContext(activity);
        this.material = material;
        this.adblock = adblock;

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(NativeUi.surface(context));
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);

        contents = new LinearLayout(context);
        contents.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));

        root = NativeScriptUi.settingsFrame(context, scroll,
                (left, right) -> contents.setPadding(left, dp(12), right, dp(20)));

        Runnable previousSave = page.saveState;
        page.saveState = () -> {
            previousSave.run();
            page.args.putInt("hook_status_scroll_y", scroll.getScrollY());
        };
        page.refresh = () -> {
            if (!page.leaving && !activity.isFinishing() && !activity.isDestroyed()) refresh(false);
        };
        refresh(false);
        scroll.post(() -> scroll.scrollTo(0, page.args.getInt("hook_status_scroll_y")));
    }

    private void refresh(boolean announce) {
        HookStatus.check();
        List<HookStatus.Entry> hooks = HookStatus.all();
        List<AdBlockHookStatus.Entry> adEntries = adblock.hookStatus();
        Item nativeBridge = nativeBridgeItem();

        List<Item> coreItems = new ArrayList<>();
        List<Item> settingsItems = new ArrayList<>();
        List<Item> initItems = new ArrayList<>();
        List<Item> adItems = new ArrayList<>();
        List<Item> errorItems = new ArrayList<>();

        coreItems.add(nativeBridge);
        for (HookStatus.Entry entry : hooks) {
            Item item = new Item(entry.title, entry.summary(), entry.details(),
                    entry.health, badgeFor(entry.health, entry.summary()));
            switch (bucket(entry)) {
                case "init" -> initItems.add(item);
                case "core" -> coreItems.add(item);
                default -> settingsItems.add(item);
            }
        }
        for (AdBlockHookStatus.Entry entry : adEntries) {
            adItems.add(new Item(entry.title(), entry.summary(), entry.summary() + "\n" + entry.details(),
                    entry.health(), badgeFor(entry.health(), entry.summary())));
        }

        int ok = 0, pending = 0, errors = 0, done = 0;
        List<Item> all = new ArrayList<>(coreItems.size() + adItems.size() + settingsItems.size() + initItems.size());
        all.addAll(coreItems);
        all.addAll(adItems);
        all.addAll(settingsItems);
        all.addAll(initItems);
        for (Item item : all) {
            switch (item.health) {
                case OK -> ok++;
                case PENDING -> pending++;
                case ERROR -> { errors++; errorItems.add(item); }
                case DONE -> done++;
            }
        }

        String headline = errors > 0 ? "发现 " + errors + " 项异常"
                : pending > 0 ? "运行中 · " + pending + " 项待验证"
                : ok > 0 ? "全部入口正常" : "当前无运行中的入口";
        HookStatus.Health overall = errors > 0 ? HookStatus.Health.ERROR
                : pending > 0 ? HookStatus.Health.PENDING
                : ok > 0 ? HookStatus.Health.OK : HookStatus.Health.DONE;

        contents.removeAllViews();


        // 1. Health Summary Hero Card
        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        hero.setPaddingRelative(dp(16), dp(16), dp(16), dp(12));
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(-1, -2);
        heroLp.bottomMargin = dp(14);

        LinearLayout headlineRow = new LinearLayout(context);
        headlineRow.setOrientation(LinearLayout.HORIZONTAL);
        headlineRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = statusDot(overall, 10);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(10), dp(10));
        dotLp.setMarginEnd(dp(10));
        headlineRow.addView(dot, dotLp);
        TextView titleView = label(headline, 18, true, healthAccent(overall));
        headlineRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1));
        hero.addView(headlineRow, new LinearLayout.LayoutParams(-1, -2));

        StringBuilder metrics = new StringBuilder();
        metrics.append("正常 ").append(ok)
                .append(" · 待验证 ").append(pending)
                .append(" · 异常 ").append(errors);
        if (done > 0) metrics.append(" · 已结束 ").append(done);
        TextView metricView = label(metrics.toString(), 13, false, secondary());
        LinearLayout.LayoutParams metricLp = new LinearLayout.LayoutParams(-1, -2);
        metricLp.topMargin = dp(6);
        hero.addView(metricView, metricLp);

        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(10);

        Button checkBtn = material.compactPrimaryButton(context);
        checkBtn.setText("重新检查");
        checkBtn.setOnClickListener(v -> refresh(true));
        LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(-2, -2);
        checkLp.setMarginEnd(dp(8));
        actions.addView(checkBtn, checkLp);

        Button copyBtn = material.compactOutlinedButton(context);
        copyBtn.setText("复制报告");
        copyBtn.setOnClickListener(v -> copyFullReport());
        actions.addView(copyBtn, new LinearLayout.LayoutParams(-2, -2));

        hero.addView(actions, actLp);
        contents.addView(hero, heroLp);

        // 2. Pinned Errors (only when present)
        if (!errorItems.isEmpty()) {
            addSection("需要关注（" + errorItems.size() + "）", NativeUi.error(context), errorItems);
        }

        // 3. Compact Runtime Environment Card
        addSectionHeader("运行环境", NativeUi.accent(context));
        String envText = HookStatus.runtimeCore() + "\nChrome：" + chromeVersion();
        TextView envCard = label(envText, 13, false, secondary());
        envCard.setLineSpacing(0f, 1.35f);
        envCard.setTextIsSelectable(true);
        envCard.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        envCard.setPaddingRelative(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams envLp = new LinearLayout.LayoutParams(-1, -2);
        envLp.bottomMargin = dp(16);
        contents.addView(envCard, envLp);

        // 4. Consolidated 4 Expressive Groups
        addSection("网页与核心", NativeUi.accent(context), coreItems);
        addSection("广告拦截入口", NativeUi.accent(context), adItems);
        addSection("设置与系统", NativeUi.accent(context), settingsItems);
        addSection("启动与初始化", NativeUi.accent(context), initItems);

        // 5. Subtle Explanatory Footer
        TextView note = label("检查当前进程的目标方法与 Hook 句柄，结合实际回调显示状态。"
                + "未触发的入口保留待验证；回调正常不代表功能测试通过；初始化监听结束后显示已结束。",
                12, false, secondary());
        note.setLineSpacing(0f, 1.3f);
        note.setPaddingRelative(dp(16), dp(4), dp(16), dp(8));
        contents.addView(note, new LinearLayout.LayoutParams(-1, -2));

        if (announce) {
            NativeUi.snackbar(root, "已刷新 · " + headline, null, null);
        }
    }

    private void addSection(String title, int headingColor, List<Item> items) {
        if (items.isEmpty()) return;
        addSectionHeader(title, headingColor);
        LinearLayout group = new LinearLayout(context);
        group.setOrientation(LinearLayout.VERTICAL);
        int total = items.size();
        for (int i = 0; i < total; i++) {
            View row = buildRow(items.get(i), i, total);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            if (i < total - 1) lp.bottomMargin = dp(2);
            group.addView(row, lp);
        }
        LinearLayout.LayoutParams groupLp = new LinearLayout.LayoutParams(-1, -2);
        groupLp.bottomMargin = dp(16);
        contents.addView(group, groupLp);
    }

    private void addSectionHeader(String title, int color) {
        TextView heading = label(title, 14, true, color);
        heading.setPaddingRelative(dp(16), dp(6), dp(16), dp(8));
        heading.setAccessibilityHeading(true);
        contents.addView(heading, new LinearLayout.LayoutParams(-1, -2));
    }

    private View buildRow(Item item, int index, int total) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPaddingRelative(dp(16), dp(12), dp(16), dp(12));
        row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), index, total));
        row.setClipToOutline(true);
        NativeUi.selectable(row, index == 0 || index == total - 1 ? 20 : 5);
        row.setOnClickListener(v -> showDetail(item));

        View dot = statusDot(item.health, 8);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotLp.setMarginEnd(dp(12));
        row.addView(dot, dotLp);

        LinearLayout textCol = new LinearLayout(context);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView titleView = label(item.title, 15, false, primary());
        titleView.setSingleLine(true);
        titleView.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

        TextView summaryView = label(item.summary, 12, false,
                item.health == HookStatus.Health.ERROR ? NativeUi.error(context)
                        : item.health == HookStatus.Health.PENDING ? NativeUi.warning(context)
                        : secondary());
        summaryView.setMaxLines(2);
        summaryView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams sumLp = new LinearLayout.LayoutParams(-1, -2);
        sumLp.topMargin = dp(2);
        textCol.addView(summaryView, sumLp);

        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1);
        colLp.setMarginEnd(dp(10));
        row.addView(textCol, colLp);

        TextView badge = label(item.badge, 11, true, badgeFg(item.health));
        badge.setSingleLine(true);
        badge.setBackground(NativeUi.shape(context, badgeBg(item.health), 6));
        badge.setPaddingRelative(dp(8), dp(3), dp(8), dp(3));
        row.addView(badge, new LinearLayout.LayoutParams(-2, -2));

        return row;
    }

    private void showDetail(Item item) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        Dialog dialog = page.dialog(item.title);
        Context ctx = dialog.getContext();

        LinearLayout box = NativeUi.dialogContainer(ctx);

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = NativeUi.dialogTitle(ctx, item.title, false);
        top.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        TextView badge = label(item.badge, 11, true, badgeFg(item.health));
        badge.setBackground(NativeUi.shape(ctx, badgeBg(item.health), 6));
        badge.setPaddingRelative(dp(8), dp(3), dp(8), dp(3));
        top.addView(badge, new LinearLayout.LayoutParams(-2, -2));
        box.addView(top, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = NativeUi.boundedScroll(ctx, 0.48f);
        TextView detail = new TextView(ctx);
        detail.setText(item.details);
        detail.setTextSize(12);
        detail.setTypeface(Typeface.MONOSPACE);
        detail.setTextColor(primary());
        detail.setLineSpacing(0f, 1.35f);
        detail.setTextIsSelectable(true);
        detail.setBackground(NativeUi.shape(ctx, NativeUi.surfaceHighest(ctx), 14));
        detail.setPaddingRelative(dp(12), dp(10), dp(12), dp(10));
        scroll.addView(detail, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2);
        scrollLp.topMargin = dp(14);
        box.addView(scroll, scrollLp);

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(16);

        Button closeBtn = material.compactNeutralButton(ctx);
        closeBtn.setText("关闭");
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        actions.addView(closeBtn, new LinearLayout.LayoutParams(-2, -2));

        Button copyBtn = material.compactPrimaryButton(ctx);
        copyBtn.setText("复制详情");
        copyBtn.setOnClickListener(v -> {
            copyText(item.title, item.title + "\n" + item.details, "已复制条目详情");
            dialog.dismiss();
        });
        LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(-2, -2);
        copyLp.setMarginStart(dp(8));
        actions.addView(copyBtn, copyLp);
        box.addView(actions, actLp);

        NativeUi.presentDialog(activity, dialog, box, 420);
    }

    private void copyFullReport() {
        refresh(false);
        StringBuilder report = new StringBuilder("chromix Hook 状态\n").append(HookStatus.runtime());
        String version = chromeVersion();
        if (!version.equals("未知")) report.append("\nChrome：").append(version);
        for (HookStatus.Entry entry : HookStatus.all()) {
            report.append("\n\n").append(entry.title).append("\n").append(entry.details());
        }
        for (AdBlockHookStatus.Entry entry : adblock.hookStatus()) {
            report.append("\n\n").append(entry.title()).append("\n")
                    .append(entry.summary()).append("\n").append(entry.details());
        }
        copyText("Hook 状态", report.toString(), "Hook 报告已复制");
    }

    private void copyText(String label, String text, String message) {
        NativeUi.copyText(activity, root, label, text, message);
    }

    private String chromeVersion() {
        try {
            String v = activity.getPackageManager().getPackageInfo(ChromixPolicy.PACKAGE, 0).versionName;
            return v == null || v.isEmpty() ? "未知" : v;
        } catch (Exception ignored) {
            return "未知";
        }
    }

    static Item nativeBridgeItem() {
        NativeDevToolsBridge.State bridgeState = NativeDevToolsBridge.bridgeState();
        String status = NativeDevToolsBridge.status();
        HookStatus.Health health;
        String summary;
        String badge;
        switch (bridgeState) {
            case ACTIVE -> {
                health = HookStatus.Health.OK;
                summary = status;
                badge = "正常";
            }
            case PREPARING -> {
                health = HookStatus.Health.PENDING;
                summary = status;
                badge = "准备中";
            }
            case DEGRADED -> {
                health = HookStatus.Health.ERROR;
                summary = "已降级（纯 CDP） · " + status;
                badge = "降级";
            }
            default -> {
                health = HookStatus.Health.PENDING;
                summary = status;
                badge = "待激活";
            }
        }
        String details = "状态：" + status
                + "\n\n用于跨站点子框架（OOPIF）同步继承预加载脚本；未激活或不支持当前 Chrome 构建时自动降级为纯 CDP 模式，不影响主页面常规功能。";
        return new Item("原生 DevTools 桥接", summary, details, health, badge);
    }

    public static String bucket(HookStatus.Entry entry) {
        return switch (entry.id) {
            case "attach", "loader", "startup_view", "startup_tab_load" -> "init";
            default -> switch (entry.group) {
                case "网页", "网页菜单", "网站控件", "脚本安装" -> "core";
                default -> "settings";
            };
        };
    }

    public static String badgeFor(HookStatus.Health health, String summary) {
        return switch (health) {
            case OK -> "正常";
            case PENDING -> "待验证";
            case ERROR -> "异常";
            case DONE -> summary.contains("已关闭") ? "已关闭"
                    : summary.contains("没有适用") ? "未启用" : "已结束";
        };
    }

    private View statusDot(HookStatus.Health health, int sizeDp) {
        View dot = new View(context);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(healthAccent(health));
        circle.setSize(dp(sizeDp), dp(sizeDp));
        dot.setBackground(circle);
        return dot;
    }

    private int healthAccent(HookStatus.Health health) {
        return switch (health) {
            case OK -> NativeUi.success(context);
            case PENDING -> NativeUi.warning(context);
            case ERROR -> NativeUi.error(context);
            case DONE -> NativeUi.outlineVariant(context);
        };
    }

    private int badgeFg(HookStatus.Health health) {
        return switch (health) {
            case OK -> NativeUi.success(context);
            case PENDING -> NativeUi.warning(context);
            case ERROR -> NativeUi.onErrorContainer(context);
            case DONE -> secondary();
        };
    }

    private int badgeBg(HookStatus.Health health) {
        return switch (health) {
            case OK -> NativeUi.successContainer(context);
            case PENDING -> NativeUi.warningContainer(context);
            case ERROR -> NativeUi.errorContainer(context);
            case DONE -> NativeUi.surfaceHighest(context);
        };
    }

    private TextView label(String text, int sizeSp, boolean medium, int color) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (medium) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private int primary() { return NativeUi.color(context, android.R.attr.textColorPrimary); }
    private int secondary() { return NativeUi.color(context, android.R.attr.textColorSecondary); }
    private int dp(int value) { return NativeUi.dp(context, value); }
}
