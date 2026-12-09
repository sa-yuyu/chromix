// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;



import io.github.chromix.mcp.BrowserMcpBridge;
import io.github.chromix.mcp.ScriptMcp;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;

/** M3 Expressive settings page for global normal-tab AI browser control via MCP. */
final class McpSettingsPage extends LinearLayout {
    private static final int MODE_HTTP = 0;
    private static final int MODE_JSON = 1;
    private static final int MODE_ADB = 2;
    private static final int COLLAPSED_TAB_LIMIT = 3;
    private static final int RECENT_ACTIVITY_LIMIT = 5;

    final View root;

    private final Activity activity;
    private final ChromeSettingsPages.Page page;
    private final NativeUi material;
    private final ScriptMcp mcp;
    private final DateFormat timeFormat = DateFormat.getTimeInstance(DateFormat.MEDIUM);

    private final TextView statusPill;
    private final TextView lanPill;
    private final TextView evalPill;
    private final TextView heroMetrics;
    private final CompoundButton masterToggle;
    private boolean bindingMaster;

    private final LinearLayout connectionSection;
    private final Button[] modeChips = new Button[3];
    private final TextView connectionHint;
    private final TextView commandPreview;
    private final Button copyPrimaryBtn;
    private int connectMode;

    private final LinearLayout lanRow;
    private final TextView lanSub;
    private final CompoundButton lanToggle;
    private boolean bindingLan;

    private final LinearLayout evalRow;
    private final TextView evalSub;
    private final CompoundButton evalToggle;
    private boolean bindingEval;

    private final TextView persistSub;
    private final CompoundButton persistToggle;
    private boolean bindingPersist;

    private final TextView tabsTitle;
    private final LinearLayout tabsContainer;
    private boolean tabsExpanded;

    private final LinearLayout activitySection;
    private final Button clearActivityBtn;
    private final LinearLayout activityContainer;

    private final Runnable observer = this::refresh;

    McpSettingsPage(ChromeSettingsPages.Page page, NativeUi material, ScriptMcp mcp, Runnable openMcpLog) {
        super(NativeUi.settingsContext(page.activity));
        this.activity = page.activity;
        this.page = page;
        this.material = material;
        this.mcp = mcp;
        this.connectMode = Math.max(MODE_HTTP, Math.min(MODE_ADB, page.args.getInt("mcp_connect_mode", MODE_HTTP)));
        this.tabsExpanded = page.args.getBoolean("mcp_tabs_expanded", false);

        Context context = getContext();
        setOrientation(VERTICAL);
        setBackgroundColor(NativeUi.surface(context));
        NativeUi.focusPageOnAttach(this);

        ScrollView scroll = new ScrollView(context);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        addView(scroll, new LayoutParams(-1, -1));

        LinearLayout content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        scroll.addView(content, new ViewGroup.LayoutParams(-1, -2));


        // 1. Hero status card + master switch
        LinearLayout hero = new LinearLayout(context);
        hero.setOrientation(VERTICAL);
        hero.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        hero.setPaddingRelative(dp(18), dp(16), dp(16), dp(16));
        content.addView(hero, new LayoutParams(-1, -2));

        LinearLayout heroTop = rowLayout(context);
        hero.addView(heroTop, new LayoutParams(-1, -2));

        LinearLayout heroTitles = new LinearLayout(context);
        heroTitles.setOrientation(VERTICAL);
        heroTop.addView(heroTitles, new LayoutParams(0, -2, 1));

        heroTitles.addView(label(context, "chromix MCP", 19, true, primary(context)));

        LinearLayout badgeRow = rowLayout(context);
        heroTitles.addView(badgeRow, topMargin(6));

        statusPill = pill(context, "未开启");
        badgeRow.addView(statusPill, new LayoutParams(-2, -2));

        lanPill = pill(context, "局域网");
        LayoutParams lanPillLp = new LayoutParams(-2, -2);
        lanPillLp.setMarginStart(dp(6));
        badgeRow.addView(lanPill, lanPillLp);

        evalPill = pill(context, "JS 已开放");
        LayoutParams evalPillLp = new LayoutParams(-2, -2);
        evalPillLp.setMarginStart(dp(6));
        badgeRow.addView(evalPill, evalPillLp);

        masterToggle = material.toggle(context);
        masterToggle.setContentDescription("启用 MCP 服务");
        masterToggle.setOnCheckedChangeListener((button, checked) -> {
            if (bindingMaster) return;
            try {
                mcp.setEnabled(checked);
            } catch (Exception failure) {
                notify("MCP 启动失败：" + failure.getMessage());
            }
            refresh();
        });
        LayoutParams toggleLp = new LayoutParams(-2, -2);
        toggleLp.setMarginStart(dp(12));
        heroTop.addView(masterToggle, toggleLp);

        heroMetrics = label(context, "", 13, false, secondary(context));
        heroMetrics.setLineSpacing(0f, 1.35f);
        hero.addView(heroMetrics, topMargin(10));

        // 2. Connection configuration (promoted right under Hero when running)
        connectionSection = new LinearLayout(context);
        connectionSection.setOrientation(VERTICAL);
        content.addView(connectionSection, topMargin(16));

        connectionSection.addView(sectionHeading(context, "连接方式"));

        LinearLayout connCard = new LinearLayout(context);
        connCard.setOrientation(VERTICAL);
        connCard.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        connCard.setPaddingRelative(dp(16), dp(10), dp(16), dp(14));
        connectionSection.addView(connCard, new LayoutParams(-1, -2));

        HorizontalScrollView chipScroll = new HorizontalScrollView(context);
        chipScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout chipRow = new LinearLayout(context);
        chipRow.setOrientation(HORIZONTAL);
        chipScroll.addView(chipRow, new ViewGroup.LayoutParams(-2, -2));
        connCard.addView(chipScroll, new LayoutParams(-1, -2));

        String[] modeNames = {"HTTP 地址", "MCP JSON", "ADB 转发"};
        for (int i = 0; i < modeNames.length; i++) {
            final int mode = i;
            Button chip = material.button(context, false);
            chip.setOnClickListener(v -> {
                if (connectMode == mode) return;
                connectMode = mode;
                refreshConnection();
            });
            LayoutParams cp = new LayoutParams(-2, -2);
            if (i > 0) cp.setMarginStart(dp(8));
            chipRow.addView(chip, cp);
            modeChips[i] = chip;
        }

        connectionHint = label(context, "", 12, false, secondary(context));
        connectionHint.setLineSpacing(0f, 1.3f);
        connCard.addView(connectionHint, topMargin(4));

        commandPreview = new TextView(context);
        commandPreview.setTextSize(12);
        commandPreview.setTypeface(Typeface.MONOSPACE);
        commandPreview.setTextColor(primary(context));
        commandPreview.setBackground(NativeUi.shape(context, NativeUi.surface(context), 14));
        commandPreview.setPadding(dp(12), dp(10), dp(12), dp(10));
        commandPreview.setTextIsSelectable(true);
        connCard.addView(commandPreview, topMargin(8));

        LinearLayout connActions = rowLayout(context);
        connCard.addView(connActions, topMargin(10));

        copyPrimaryBtn = material.compactPrimaryButton(context);
        copyPrimaryBtn.setOnClickListener(v -> copyCurrentConfig());
        connActions.addView(copyPrimaryBtn, new LayoutParams(-2, -2));

        Button rotateBtn = material.compactDangerButton(context);
        rotateBtn.setText("重置令牌");
        rotateBtn.setOnClickListener(v -> confirmRotateToken());
        LayoutParams rotateLp = new LayoutParams(-2, -2);
        rotateLp.setMarginStart(dp(8));
        connActions.addView(rotateBtn, rotateLp);

        // 3. Security & Permissions (M3 Expressive grouped rows)
        content.addView(sectionHeading(context, "安全与权限"), topMargin(16));

        LinearLayout permGroup = new LinearLayout(context);
        permGroup.setOrientation(VERTICAL);
        content.addView(permGroup, new LayoutParams(-1, -2));

        // Row 0: LAN
        lanToggle = material.toggle(context);
        lanToggle.setContentDescription("允许局域网连接");
        lanSub = label(context, "", 12, false, secondary(context));
        lanRow = buildSwitchRow(context, "允许局域网连接 (Wi-Fi)", lanSub, lanToggle, 0, 3);
        lanToggle.setOnCheckedChangeListener((v, checked) -> {
            if (bindingLan) return;
            if (checked && !mcp.enabled()) {
                refresh();
                notify("请先开启 MCP 服务");
                return;
            }
            applyLanSetting(checked);
        });
        LayoutParams permRow0Lp = new LayoutParams(-1, -2);
        permRow0Lp.bottomMargin = dp(2);
        permGroup.addView(lanRow, permRow0Lp);

        // Row 1: Eval
        evalToggle = material.toggle(context);
        evalToggle.setContentDescription("允许执行页面 JS");
        evalSub = label(context, "", 12, false, secondary(context));
        evalRow = buildSwitchRow(context, "允许执行页面 JS（browser_eval）", evalSub, evalToggle, 1, 3);
        evalToggle.setOnCheckedChangeListener((v, checked) -> {
            if (bindingEval) return;
            if (checked && !mcp.enabled()) {
                refresh();
                notify("请先开启 MCP 服务");
                return;
            }
            mcp.setEvalEnabled(checked);
            refresh();
        });
        LayoutParams permRow1Lp = new LayoutParams(-1, -2);
        permRow1Lp.bottomMargin = dp(2);
        permGroup.addView(evalRow, permRow1Lp);

        // Row 2: Persist
        persistToggle = material.toggle(context);
        persistToggle.setContentDescription("重启后保持开启与固定令牌");
        persistSub = label(context, "", 12, false, secondary(context));
        LinearLayout persistRow = buildSwitchRow(context, "重启后保持开启与固定令牌", persistSub, persistToggle, 2, 3);
        persistToggle.setOnCheckedChangeListener((v, checked) -> {
            if (bindingPersist) return;
            mcp.setPersistEnabled(checked);
            refresh();
        });
        permGroup.addView(persistRow, new LayoutParams(-1, -2));

        // 4. Open normal tabs (Expressive group with collapse/expand)
        LinearLayout tabsHead = rowLayout(context);
        tabsHead.setPaddingRelative(dp(16), dp(4), dp(8), dp(2));
        content.addView(tabsHead, topMargin(14));

        tabsTitle = label(context, "可接管标签页 (0)", 14, true, NativeUi.accent(context));
        tabsTitle.setAccessibilityHeading(true);
        tabsHead.addView(tabsTitle, new LayoutParams(0, -2, 1));

        Button refreshTabsBtn = material.textButton(context);
        refreshTabsBtn.setText("刷新");
        refreshTabsBtn.setOnClickListener(v -> refresh());
        tabsHead.addView(refreshTabsBtn, new LayoutParams(-2, -2));

        tabsContainer = new LinearLayout(context);
        tabsContainer.setOrientation(VERTICAL);
        content.addView(tabsContainer, new LayoutParams(-1, -2));

        // 5. Recent activity (clickable items for full detail + jump to MCP log)
        activitySection = new LinearLayout(context);
        activitySection.setOrientation(VERTICAL);
        content.addView(activitySection, topMargin(14));

        LinearLayout activityHead = rowLayout(context);
        activityHead.setPaddingRelative(dp(16), dp(4), dp(8), dp(2));
        activitySection.addView(activityHead, new LayoutParams(-1, -2));

        TextView activityTitle = label(context, "最近调用", 14, true, NativeUi.accent(context));
        activityTitle.setAccessibilityHeading(true);
        activityHead.addView(activityTitle, new LayoutParams(0, -2, 1));

        if (openMcpLog != null) {
            Button openLogBtn = material.textButton(context);
            openLogBtn.setText("模块日志");
            openLogBtn.setOnClickListener(v -> openMcpLog.run());
            activityHead.addView(openLogBtn, new LayoutParams(-2, -2));
        }

        clearActivityBtn = material.textButton(context);
        clearActivityBtn.setText("清空");
        clearActivityBtn.setOnClickListener(v -> {
            mcp.clearActivity();
            refresh();
        });
        activityHead.addView(clearActivityBtn, new LayoutParams(-2, -2));

        activityContainer = new LinearLayout(context);
        activityContainer.setOrientation(VERTICAL);
        activitySection.addView(activityContainer, new LayoutParams(-1, -2));

        // Lifecycle, state persistence & scroll restoration
        Runnable previousSave = page.saveState;
        page.saveState = () -> {
            previousSave.run();
            page.args.putInt("mcp_scroll_y", scroll.getScrollY());
            page.args.putInt("mcp_connect_mode", connectMode);
            page.args.putBoolean("mcp_tabs_expanded", tabsExpanded);
        };
        page.refresh = this::refresh;
        addOnAttachStateChangeListener(new OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {
                mcp.observe(observer);
                refresh();
            }
            @Override public void onViewDetachedFromWindow(View v) {
                mcp.unobserve(observer);
            }
        });

        refresh();
        scroll.post(() -> scroll.scrollTo(0, page.args.getInt("mcp_scroll_y")));
        this.root = NativeScriptUi.settingsFrame(context, this, (left, right) ->
                content.setPadding(left, dp(12), right, dp(24)));
    }

    private void refresh() {
        boolean running = mcp.enabled();
        boolean persistOn = mcp.persistEnabled();
        boolean lanOn = running && mcp.lanEnabled();
        boolean evalOn = running && mcp.evalEnabled();
        List<BrowserMcpBridge.TabInfo> tabs = mcp.normalTabs();
        List<BrowserMcpBridge.ActivityEntry> logs = mcp.recentActivity();

        bindingMaster = true;
        try { masterToggle.setChecked(running); } finally { bindingMaster = false; }

        bindingLan = true;
        try {
            lanToggle.setEnabled(running);
            lanToggle.setChecked(lanOn);
            lanRow.setEnabled(running);
        } finally { bindingLan = false; }
        lanSub.setText(!running
                ? "开启 MCP 服务后可调整；默认仅监听本机 127.0.0.1"
                : (lanOn
                        ? "已监听 0.0.0.0（明文 HTTP），仅限可信内网使用；公共 Wi-Fi 请改用 ADB 转发或加密隧道"
                        : "仅监听本机 127.0.0.1；开启后以明文 HTTP 监听 0.0.0.0，请勿在公共 Wi-Fi 开启"));

        bindingEval = true;
        try {
            evalToggle.setEnabled(running);
            evalToggle.setChecked(evalOn);
            evalRow.setEnabled(running);
        } finally { bindingEval = false; }
        evalSub.setText(!running
                ? "开启 MCP 服务后可调整；允许 AI 在页面执行任意 JS"
                : "高权限调试能力：允许 AI 在页面执行任意 JS；关闭 MCP 后自动复位");

        bindingPersist = true;
        try { persistToggle.setChecked(persistOn); } finally { bindingPersist = false; }
        persistSub.setText(persistOn
                ? "已生效：重启 Chrome 自动恢复监听状态与当前令牌"
                : "开启后重启 Chrome 自动保持运行，且令牌保持不变");

        stylePill(statusPill, running ? "运行中" : "未开启", running ? 1 : 0);
        lanPill.setVisibility(lanOn ? VISIBLE : GONE);
        stylePill(lanPill, "局域网", 2);
        evalPill.setVisibility(evalOn ? VISIBLE : GONE);
        stylePill(evalPill, "JS 已开放", 2);

        heroMetrics.setText(running
                ? "已连接 " + mcp.clientCount()
                + " · 普通标签页 " + tabs.size()
                + " · 累计调用 " + mcp.totalCalls() + " 次"
                + (persistOn ? " · 固定令牌" : "")
                + "\n仅接管普通页，已自动排除无痕标签页"
                : (persistOn
                        ? "已启用固定令牌；开启开关后重启 Chrome 会自动保持运行"
                        : "开启后可供本地或局域网 AI 客户端接管 Chrome 普通标签页（已排除无痕页）"));

        connectionSection.setVisibility(running ? VISIBLE : GONE);
        if (running) refreshConnection();

        renderTabs(tabs);
        renderActivity(running, logs);
    }

    private void refreshConnection() {
        boolean lanOn = mcp.lanEnabled();
        String[] modeNames = {"HTTP 地址", "MCP JSON", "ADB 转发"};
        for (int i = 0; i < modeChips.length; i++) {
            NativeUi.styleFilterChip(modeChips[i], connectMode == i, modeNames[i]);
        }
        switch (connectMode) {
            case MODE_JSON -> {
                connectionHint.setText("可直接粘贴到支持远程 HTTP MCP 的客户端配置中；屏幕已脱敏，复制时包含完整令牌。");
                commandPreview.setText(mcp.httpConfigJsonPreview());
                copyPrimaryBtn.setText("复制 MCP JSON");
            }
            case MODE_ADB -> {
                connectionHint.setText("通过 USB / 无线 ADB 转发本机抽象套接字，无需开放局域网端口；复制时包含完整令牌。");
                commandPreview.setText(mcp.connectionPreview());
                copyPrimaryBtn.setText("复制 ADB 命令");
            }
            default -> {
                connectionHint.setText(lanOn
                        ? "支持 Streamable HTTP (/mcp) 与 SSE (/sse)，当前为局域网明文 HTTP，仅限可信内网直连；屏幕已脱敏。"
                        : "支持 Streamable HTTP (/mcp) 与 SSE (/sse)，当前仅监听本机 127.0.0.1；屏幕已脱敏。");
                commandPreview.setText(mcp.httpPreview());
                copyPrimaryBtn.setText("复制 HTTP 地址");
            }
        }
    }

    private void copyCurrentConfig() {
        switch (connectMode) {
            case MODE_JSON -> copyToClipboard("chromix MCP JSON", mcp.httpConfigJson(), "MCP 配置 JSON（含令牌）已复制");
            case MODE_ADB -> copyToClipboard("MCP ADB 连接命令", mcp.connection(), "ADB 连接命令（含令牌）已复制");
            default -> copyToClipboard("chromix MCP HTTP 地址", mcp.httpUrlWithToken(), "HTTP 地址（含令牌）已复制");
        }
    }

    private void renderTabs(List<BrowserMcpBridge.TabInfo> tabs) {
        Context context = getContext();
        tabsTitle.setText("可接管标签页 (" + tabs.size() + ")");
        tabsContainer.removeAllViews();

        if (tabs.isEmpty()) {
            TextView empty = label(context, "暂无打开的普通标签页（无痕页已自动排除）", 13, false, secondary(context));
            empty.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), 0, 1));
            empty.setPaddingRelative(dp(16), dp(14), dp(16), dp(14));
            tabsContainer.addView(empty, new LayoutParams(-1, -2));
            return;
        }

        List<BrowserMcpBridge.TabInfo> ordered = orderActiveFirst(tabs);
        boolean canToggle = ordered.size() > COLLAPSED_TAB_LIMIT;
        int showCount = (!canToggle || tabsExpanded) ? ordered.size() : COLLAPSED_TAB_LIMIT;
        int totalRows = showCount + (canToggle ? 1 : 0);

        for (int i = 0; i < showCount; i++) {
            View row = buildTabRow(ordered.get(i), i, totalRows);
            LayoutParams lp = new LayoutParams(-1, -2);
            if (i < totalRows - 1) lp.bottomMargin = dp(2);
            tabsContainer.addView(row, lp);
        }

        if (canToggle) {
            int remaining = ordered.size() - COLLAPSED_TAB_LIMIT;
            TextView toggleRow = label(context,
                    tabsExpanded ? "收起标签页列表" : "展开其余 " + remaining + " 个标签页",
                    13, true, NativeUi.accent(context));
            toggleRow.setGravity(Gravity.CENTER);
            toggleRow.setMinimumHeight(dp(48));
            toggleRow.setPaddingRelative(dp(16), dp(12), dp(16), dp(12));
            toggleRow.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), totalRows - 1, totalRows));
            toggleRow.setClipToOutline(true);
            NativeUi.selectable(toggleRow, 20);
            toggleRow.setOnClickListener(v -> {
                tabsExpanded = !tabsExpanded;
                renderTabs(mcp.normalTabs());
            });
            tabsContainer.addView(toggleRow, new LayoutParams(-1, -2));
        }
    }

    private static List<BrowserMcpBridge.TabInfo> orderActiveFirst(List<BrowserMcpBridge.TabInfo> tabs) {
        if (tabs.size() <= 1 || tabs.get(0).active()) return tabs;
        List<BrowserMcpBridge.TabInfo> result = new ArrayList<>(tabs.size());
        for (BrowserMcpBridge.TabInfo tab : tabs) if (tab.active()) result.add(tab);
        for (BrowserMcpBridge.TabInfo tab : tabs) if (!tab.active()) result.add(tab);
        return result;
    }

    private View buildTabRow(BrowserMcpBridge.TabInfo tab, int index, int total) {
        Context context = getContext();
        LinearLayout row = rowLayout(context);
        row.setMinimumHeight(dp(54));
        row.setPaddingRelative(dp(16), dp(10), dp(16), dp(10));
        row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), index, total));

        LinearLayout labels = new LinearLayout(context);
        labels.setOrientation(VERTICAL);
        row.addView(labels, new LayoutParams(0, -2, 1));

        String titleText = tab.title().isEmpty() ? "未命名标签页 #" + tab.tabId() : tab.title();
        TextView title = label(context, titleText, 14, false, primary(context));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        labels.addView(title);

        TextView url = label(context, tab.url().isEmpty() ? "about:blank" : tab.url(), 12, false, secondary(context));
        url.setSingleLine(true);
        url.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        labels.addView(url, topMargin(2));

        if (tab.active()) {
            TextView current = pill(context, "当前页");
            stylePill(current, "当前页", 1);
            LayoutParams lp = new LayoutParams(-2, -2);
            lp.setMarginStart(dp(10));
            row.addView(current, lp);
        }
        return row;
    }

    private void renderActivity(boolean running, List<BrowserMcpBridge.ActivityEntry> logs) {
        Context context = getContext();
        boolean visible = running || !logs.isEmpty();
        activitySection.setVisibility(visible ? VISIBLE : GONE);
        if (!visible) return;

        clearActivityBtn.setVisibility(logs.isEmpty() ? GONE : VISIBLE);
        activityContainer.removeAllViews();

        if (logs.isEmpty()) {
            TextView empty = label(context, "服务运行中，尚无工具调用记录", 13, false, secondary(context));
            empty.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), 0, 1));
            empty.setPaddingRelative(dp(16), dp(14), dp(16), dp(14));
            activityContainer.addView(empty, new LayoutParams(-1, -2));
            return;
        }

        int limit = Math.min(logs.size(), RECENT_ACTIVITY_LIMIT);
        for (int i = 0; i < limit; i++) {
            View row = buildActivityRow(logs.get(i), i, limit);
            LayoutParams lp = new LayoutParams(-1, -2);
            if (i < limit - 1) lp.bottomMargin = dp(2);
            activityContainer.addView(row, lp);
        }
    }

    private View buildActivityRow(BrowserMcpBridge.ActivityEntry entry, int index, int total) {
        Context context = getContext();
        LinearLayout row = rowLayout(context);
        row.setMinimumHeight(dp(54));
        row.setPaddingRelative(dp(16), dp(10), dp(16), dp(10));
        row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), index, total));
        row.setClipToOutline(true);
        NativeUi.selectable(row, index == 0 || index == total - 1 ? 20 : 5);
        row.setOnClickListener(v -> showActivityDetail(entry));

        TextView badge = new TextView(context);
        badge.setText(entry.ok() ? "✓" : "×");
        badge.setContentDescription(entry.ok() ? "成功" : "失败");
        badge.setTextSize(12);
        badge.setGravity(Gravity.CENTER);
        badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        badge.setTextColor(entry.ok() ? NativeUi.success(context) : NativeUi.error(context));
        badge.setBackground(NativeUi.shape(context,
                entry.ok() ? NativeUi.successContainer(context) : NativeUi.errorContainer(context), 10));
        LayoutParams badgeLp = new LayoutParams(dp(22), dp(22));
        badgeLp.setMarginEnd(dp(10));
        row.addView(badge, badgeLp);

        LinearLayout middle = new LinearLayout(context);
        middle.setOrientation(VERTICAL);
        row.addView(middle, new LayoutParams(0, -2, 1));

        TextView tool = label(context, entry.tool(), 14, true, primary(context));
        tool.setSingleLine(true);
        tool.setEllipsize(TextUtils.TruncateAt.END);
        middle.addView(tool);

        if (!entry.summary().isEmpty()) {
            TextView summary = label(context, entry.summary(), 12, false, secondary(context));
            summary.setSingleLine(true);
            summary.setEllipsize(TextUtils.TruncateAt.END);
            middle.addView(summary, topMargin(2));
        }

        TextView meta = label(context,
                timeFormat.format(new Date(entry.timeMs())) + " · " + entry.durationMs() + "ms",
                11, false, secondary(context));
        LayoutParams metaLp = new LayoutParams(-2, -2);
        metaLp.setMarginStart(dp(8));
        row.addView(meta, metaLp);
        return row;
    }

    private void showActivityDetail(BrowserMcpBridge.ActivityEntry entry) {
        Dialog dialog = page.dialog(entry.tool());
        Context ctx = dialog.getContext();

        LinearLayout box = NativeUi.dialogContainer(ctx);

        LinearLayout header = rowLayout(ctx);
        TextView title = NativeUi.dialogTitle(ctx, entry.tool(), false);
        header.addView(title, new LayoutParams(0, -2, 1));

        TextView badge = pill(ctx, entry.ok() ? "成功" : "失败");
        badge.setTextColor(entry.ok() ? NativeUi.success(ctx) : NativeUi.error(ctx));
        badge.setBackground(NativeUi.shape(ctx,
                entry.ok() ? NativeUi.successContainer(ctx) : NativeUi.errorContainer(ctx), 12));
        LayoutParams bLp = new LayoutParams(-2, -2);
        bLp.setMarginStart(dp(8));
        header.addView(badge, bLp);
        box.addView(header, new LayoutParams(-1, -2));

        TextView meta = label(ctx,
                timeFormat.format(new Date(entry.timeMs())) + " · 耗时 " + entry.durationMs() + " ms",
                12, false, secondary(ctx));
        box.addView(meta, topMargin(4));

        String detailText = entry.summary().isEmpty() ? "无附加摘要" : entry.summary();
        ScrollView detailScroll = NativeUi.boundedScroll(ctx, 0.42f);
        TextView detail = new TextView(ctx);
        detail.setText(detailText);
        detail.setTextSize(12);
        detail.setTypeface(Typeface.MONOSPACE);
        detail.setTextColor(primary(ctx));
        detail.setTextIsSelectable(true);
        detail.setBackground(NativeUi.shape(ctx, NativeUi.surfaceHighest(ctx), 14));
        detail.setPadding(dp(12), dp(10), dp(12), dp(10));
        detailScroll.addView(detail, new ViewGroup.LayoutParams(-1, -2));
        LayoutParams scrollLp = new LayoutParams(-1, -2);
        scrollLp.topMargin = dp(14);
        box.addView(detailScroll, scrollLp);

        LinearLayout actions = rowLayout(ctx);
        actions.setGravity(Gravity.END);
        Button closeBtn = material.compactNeutralButton(ctx);
        closeBtn.setText("关闭");
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        actions.addView(closeBtn, new LayoutParams(-2, -2));

        Button copyBtn = material.compactPrimaryButton(ctx);
        copyBtn.setText("复制详情");
        copyBtn.setOnClickListener(v -> {
            String full = entry.tool() + " (" + (entry.ok() ? "OK" : "ERROR") + ", " + entry.durationMs() + "ms)\n" + detailText;
            copyToClipboard("MCP 调用详情", full, "调用详情已复制");
            dialog.dismiss();
        });
        LayoutParams copyLp = new LayoutParams(-2, -2);
        copyLp.setMarginStart(dp(8));
        actions.addView(copyBtn, copyLp);
        box.addView(actions, topMargin(16));

        NativeUi.presentDialog(activity, dialog, box, 420);
    }

    private void confirmRotateToken() {
        Dialog dialog = page.dialog("重置 MCP 访问令牌？");
        Context ctx = dialog.getContext();

        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogHeroIcon(ctx, "更新",
                NativeUi.errorContainer(ctx), NativeUi.onErrorContainer(ctx)));
        box.addView(NativeUi.dialogTitle(ctx, "重置 MCP 访问令牌？", true), new LayoutParams(-1, -2));
        box.addView(NativeUi.dialogBody(ctx, "重置后会立刻生成新令牌，当前已连接的 AI 客户端需要更新配置才能继续连接。", true), topMargin(12));

        LinearLayout actions = rowLayout(ctx);
        actions.setGravity(Gravity.END);

        Button cancelBtn = material.tonalButton(ctx);
        cancelBtn.setText("取消");
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancelBtn, new LayoutParams(-2, -2));

        Button confirmBtn = material.dangerButton(ctx);
        confirmBtn.setText("确认重置");
        confirmBtn.setOnClickListener(v -> {
            dialog.dismiss();
            try {
                mcp.rotateToken();
                refresh();
                notify("MCP 令牌已重置");
            } catch (Throwable err) {
                notify("令牌重置失败：" + err.getMessage());
            }
        });
        LayoutParams confirmLp = new LayoutParams(-2, -2);
        confirmLp.setMarginStart(dp(8));
        actions.addView(confirmBtn, confirmLp);
        box.addView(actions, topMargin(22));

        NativeUi.presentDialog(activity, dialog, box, 400);
    }

    private void applyLanSetting(boolean enabled) {
        try {
            mcp.setLanEnabled(enabled);
            notify(enabled
                    ? "已开启局域网监听（明文 HTTP），仅限可信内网使用"
                    : "已恢复仅本机监听（127.0.0.1）");
        } catch (Throwable err) {
            notify("切换局域网监听失败：" + err.getMessage());
        }
        refresh();
    }

    private void copyToClipboard(String label, String text, String message) {
        if (text == null || text.isEmpty()) {
            notify("请先开启 MCP 服务");
            return;
        }
        NativeUi.copyText(activity, root, label, text, message);
    }

    private void notify(String message) {
        NativeUi.snackbar(this, message, null, null);
    }

    private LinearLayout buildSwitchRow(Context context, String title, TextView subtitleView,
                                        CompoundButton toggle, int index, int total) {
        LinearLayout row = rowLayout(context);
        row.setMinimumHeight(dp(60));
        row.setPaddingRelative(dp(16), dp(12), dp(14), dp(12));
        row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), index, total));
        row.setClipToOutline(true);
        NativeUi.selectable(row, index == 0 || index == total - 1 ? 20 : 5);

        LinearLayout copy = new LinearLayout(context);
        copy.setOrientation(VERTICAL);
        copy.addView(label(context, title, 15, true, primary(context)));
        subtitleView.setLineSpacing(0f, 1.25f);
        copy.addView(subtitleView, topMargin(3));

        LayoutParams copyLp = new LayoutParams(0, -2, 1);
        copyLp.setMarginEnd(dp(12));
        row.addView(copy, copyLp);
        row.addView(toggle, new LayoutParams(-2, -2));

        row.setOnClickListener(v -> {
            if (toggle.isEnabled()) toggle.toggle();
        });
        return row;
    }

    private TextView sectionHeading(Context context, String text) {
        TextView view = label(context, text, 14, true, NativeUi.accent(context));
        view.setPaddingRelative(dp(16), dp(4), dp(16), dp(8));
        view.setAccessibilityHeading(true);
        return view;
    }

    private LinearLayout rowLayout(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private TextView pill(Context context, String text) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(12);
        view.setSingleLine(true);
        view.setMaxLines(1);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        view.setPadding(dp(8), dp(3), dp(8), dp(3));
        return view;
    }

    /** tone: 0 = neutral, 1 = green/active, 2 = amber/elevated */
    private void stylePill(TextView view, String text, int tone) {
        view.setText(text);
        Context ctx = getContext();
        int bg, fg;
        if (tone == 1) {
            bg = NativeUi.successContainer(ctx);
            fg = NativeUi.success(ctx);
        } else if (tone == 2) {
            bg = NativeUi.warningContainer(ctx);
            fg = NativeUi.warning(ctx);
        } else {
            bg = NativeUi.surface(ctx);
            fg = secondary(ctx);
        }
        view.setBackground(NativeUi.shape(ctx, bg, 12));
        view.setTextColor(fg);
    }

    private TextView label(Context context, String value, int sizeSp, boolean medium, int color) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (medium) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private LayoutParams topMargin(int topDp) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = dp(topDp);
        return lp;
    }

    private static int primary(Context context) { return NativeUi.color(context, android.R.attr.textColorPrimary); }
    private static int secondary(Context context) { return NativeUi.color(context, android.R.attr.textColorSecondary); }
    private int dp(int value) { return NativeUi.dp(getContext(), value); }
}
