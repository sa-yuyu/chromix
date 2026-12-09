package io.github.chromix.ui;






import io.github.chromix.BuildConfig;
import io.github.chromix.script.ScriptDetails;
import io.github.chromix.script.ScriptDownloadPicker;
import io.github.chromix.script.ScriptEngine;
import io.github.chromix.script.ScriptIcons;
import io.github.chromix.script.ScriptRemote;
import io.github.chromix.script.ScriptSelfTest;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.ScriptUpdateController;
import io.github.chromix.script.UserScript;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.adblock.AdBlockSession;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.OpenSourceLicenses;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.ScriptDevTools;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Module-owned Android widgets hosted in Chrome's settings navigation. */
public final class NativeScriptUi {
    final NativeUi material;
    final ChromeSettingsPages pages;
    final ScriptStore store;
    boolean omniboxHistoryAvailable;
    private final ScriptEngine engine;
    private final ScriptSelfTest selfTest;
    void notificationIntent(Intent intent) { engine.notificationIntent(intent); selfTest.notificationIntent(intent); }
    final AdBlockService adblock;
    final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService network = Executors.newFixedThreadPool(3, ReloadWorkers.named("Script-updates"));
    private final ScriptRemote remote = new ScriptRemote();
    final ScriptIcons icons = new ScriptIcons();
    final List<WeakReference<ChromeSettingsPages.Page>> updateObservers = new ArrayList<>();
    private final ScriptUpdateController updater;
    private final BackupTransferController transfers;
    private final ExternalDownloaderController downloaders;
    private final ScriptManagerPage managerPage;
    private final Map<Activity, List<WeakReference<Dialog>>> windows = new WeakHashMap<>();

    final ModuleLog log;

    public NativeScriptUi(ClassLoader loader, ScriptStore store, ScriptEngine engine, ScriptSelfTest selfTest, AdBlockService adblock, ModuleLog log) {
        this.log = log;
        this.store = store; this.engine = engine; this.selfTest = selfTest; this.adblock = adblock;
        material = new NativeUi();
        pages = new ChromeSettingsPages(loader, this);
        updater = new ScriptUpdateController(store, remote, network, log, this::post, this::notifyUpdates);
        transfers = new BackupTransferController(this, store, adblock, log);
        downloaders = new ExternalDownloaderController(this, store, network, log);
        managerPage = new ScriptManagerPage(this, store, updater, transfers, remote, network, log);
    }

    Object activeTab(Activity activity) {
        try { return ChromeHost.activeTab(activity); }
        catch (Exception failure) { throw new IllegalStateException("无法读取当前标签页", failure); }
    }

    static int dp(Context context, int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    boolean alive(Activity activity) { return !closed && !activity.isFinishing() && !activity.isDestroyed(); }
    boolean isClosed() { return closed; }

    Dialog dialog(Activity activity, String title, boolean panel) {
        Dialog dialog = new Dialog(NativeUi.settingsContext(activity));
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        windows.computeIfAbsent(activity, ignored -> new ArrayList<>()).add(new WeakReference<>(dialog));
        return dialog;
    }

    LinearLayout column(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        int space = dp(context, 16); view.setPadding(space, space, space, space);
        return view;
    }

    TextView text(ViewGroup parent, String value, int size) {
        TextView view = new TextView(parent.getContext()); view.setText(value); view.setTextSize(size);
        view.setTextColor(NativeUi.color(parent.getContext(), android.R.attr.textColorPrimary));
        view.setPadding(0, dp(parent.getContext(), 3), 0, dp(parent.getContext(), 3));
        parent.addView(view); return view;
    }

    Button button(LinearLayout parent, String title, Runnable action) {
        return button(parent, title, false, action);
    }

    Button button(LinearLayout parent, String title, boolean primary, Runnable action) {
        Button view = material.button(parent.getContext(), primary);
        view.setText(title); view.setAllCaps(false); view.setTextSize(14);
        view.setMinHeight(dp(parent.getContext(), 48));
        view.setMinimumWidth(0); view.setMinWidth(0);
        view.setOnClickListener(v -> attempt(parent.getContext(), action));
        boolean row = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(row ? 0 : -1, -2, row ? 1 : 0);
        if (row && parent.getChildCount() > 0) params.setMarginStart(dp(parent.getContext(), 8));
        parent.addView(view, params); return view;
    }

    LinearLayout actions(LinearLayout parent) {
        LinearLayout row = new LinearLayout(parent.getContext()); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2)); return row;
    }

    LinearLayout card(LinearLayout parent) {
        FrameLayout card = material.card(parent.getContext());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(parent.getContext(), 13); parent.addView(card, params);
        LinearLayout body = column(parent.getContext());
        body.setPadding(dp(parent.getContext(), 16), dp(parent.getContext(), 14),
                dp(parent.getContext(), 16), dp(parent.getContext(), 10));
        card.addView(body, new FrameLayout.LayoutParams(-1, -2)); return body;
    }

    String updatedDate(long millis) {
        return millis == 0 ? "暂无记录" : java.text.DateFormat.getDateTimeInstance(
                java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(new java.util.Date(millis));
    }

    android.widget.ImageView scriptIcon(LinearLayout parent, int size) {
        Context context = parent.getContext();
        android.widget.ImageView icon = new android.widget.ImageView(context);
        icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(context, size), dp(context, size));
        params.gravity = Gravity.TOP; params.topMargin = dp(context, 4); params.setMarginEnd(dp(context, 12));
        parent.addView(icon, params); return icon;
    }

    void scriptLinks(LinearLayout parent, ScriptStore.Entry entry) {
        String home = ScriptDetails.homepage(entry.script, entry.sourceUrl);
        String support = ScriptDetails.support(entry.script, entry.sourceUrl);
        if (home.isEmpty() && support.isEmpty()) return;
        Context context = parent.getContext();
        LinearLayout row = actions(parent);
        for (String[] link : new String[][]{{"主页", home}, {"支持", support}}) {
            if (link[1].isEmpty()) continue;
            TextView view = new TextView(context); view.setText(link[0]); view.setTextSize(13);
            view.setGravity(Gravity.CENTER_VERTICAL); view.setMinHeight(dp(context, 48));
            view.setPadding(0, 0, dp(context, 20), 0);
            android.content.res.ColorStateList tint = NativeUi.enabledColors(NativeUi.accent(context));
            view.setTextColor(tint);
            ChromeUiIcon icon = new ChromeUiIcon(context, link[0]); icon.setTintList(tint);
            icon.setBounds(0, 0, dp(context, 16), dp(context, 16));
            view.setCompoundDrawablesRelative(icon, null, null, null); view.setCompoundDrawablePadding(dp(context, 5));
            view.setContentDescription(link[0] + "：" + link[1]); view.setTooltipText(link[1]);
            android.util.TypedValue ripple = new android.util.TypedValue();
            context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            if (ripple.resourceId != 0) view.setBackground(context.getDrawable(ripple.resourceId));
            view.setOnClickListener(v -> attempt(context, () -> context.startActivity(
                    new Intent(Intent.ACTION_VIEW, Uri.parse(link[1])).setPackage(ChromixPolicy.PACKAGE))));
            row.addView(view, new LinearLayout.LayoutParams(-2, -2));
        }
    }

    Button compactAction(LinearLayout row, String icon, String label, Runnable action) {
        Context context = row.getContext();
        Button button = material.button(context, false);
        button.setText(label); button.setTextSize(14); button.setAllCaps(false);
        button.setMinWidth(0); button.setMinimumWidth(0);
        button.setMinHeight(0); button.setMinimumHeight(0);
        int padding = label.isEmpty() ? 0 : dp(context, 12);
        button.setPadding(padding, 0, padding, 0);
        // Retain a 48dp touch target while using compact, content-sized actions.
        button.setBackgroundTintList(null);
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((NativeUi.accent(context) & 0xffffff) | 0x20000000),
                null, NativeUi.shape(context, Color.WHITE, 24)));
        button.setTextColor(NativeUi.enabledColors(NativeUi.accent(context)));
        if (label.isEmpty()) NativeUi.centeredIcon(button, icon);
        else material.icon(button, icon);
        button.setOnClickListener(v -> attempt(context, action));
        int touchSize = dp(context, 48);
        row.addView(button, new LinearLayout.LayoutParams(label.isEmpty() ? touchSize : -2, touchSize));
        return button;
    }

    Button iconAction(LinearLayout row, String icon, String description, Runnable action) {
        Button button = compactAction(row, icon, "", action);
        button.setContentDescription(description); button.setTooltipText(description);
        return button;
    }

    TextView secondary(LinearLayout parent, String value) {
        TextView view = text(parent, value, 13);
        view.setTextColor(NativeUi.color(parent.getContext(), android.R.attr.textColorSecondary));
        return view;
    }

    /** Keep actions in our native content: the host/OEM AlertDialog button panel can be invisible. */
    Dialog confirm(Activity activity, String title, String message,
            String positive, String negative, Runnable accepted) {
        return confirm(activity, title, message, positive, negative, false, accepted);
    }

    Dialog confirmDanger(Activity activity, String title, String message,
            String positive, String negative, Runnable accepted) {
        return confirm(activity, title, message, positive, negative, true, accepted);
    }

    private Dialog confirm(Activity activity, String title, String message,
            String positive, String negative, boolean danger, Runnable accepted) {
        if (!alive(activity)) return null;
        Dialog dialog = dialog(activity, title, true);
        dialog.setCanceledOnTouchOutside(false);
        Context context = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(context);

        if (danger) {
            layout.addView(NativeUi.dialogHeroIcon(context, "删除",
                    NativeUi.errorContainer(context), NativeUi.onErrorContainer(context)));
        }

        layout.addView(NativeUi.dialogTitle(context, title, danger), new LinearLayout.LayoutParams(-1, -2));

        if (message != null && !message.isEmpty()) {
            ScrollView body = NativeUi.boundedScroll(context, 0.4f);
            body.addView(NativeUi.dialogBody(context, message, danger), new ViewGroup.LayoutParams(-1, -2));
            LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(-1, -2);
            bodyLp.topMargin = dp(context, 12);
            layout.addView(body, bodyLp);
        }

        LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(context, 22);
        layout.addView(actions, actLp);

        if (negative != null) {
            Button cancel = material.tonalButton(context);
            cancel.setText(negative);
            cancel.setOnClickListener(v -> dialog.dismiss());
            actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        }
        Button accept = danger ? material.dangerButton(context) : material.button(context, true);
        accept.setText(positive);
        accept.setOnClickListener(v -> { dialog.dismiss(); accepted.run(); });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        if (negative != null) lp.setMarginStart(dp(context, 8));
        actions.addView(accept, lp);

        NativeUi.presentDialog(activity, dialog, layout, 400);
        return dialog;
    }

    private boolean closed;

    public boolean busyForReload() {
        if (ScriptDownloadPicker.busy() || transfers.isBusy() || updater.isBusy() || pages.hasAttachedPage()) return true;
        for (List<WeakReference<Dialog>> list : windows.values()) {
            for (WeakReference<Dialog> ref : list) {
                Dialog dialog = ref.get();
                if (dialog != null && dialog.isShowing()) return true;
            }
        }
        return false;
    }

    void post(Runnable action) { main.post(() -> { if (!closed) action.run(); }); }

    void runFile(Runnable action) { transfers.runFile(action); }

    public void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        icons.close(); transfers.close(); network.shutdownNow();
    }

    public void destroy(Activity activity) {
        List<WeakReference<Dialog>> list = windows.remove(activity);
        if (list != null) for (WeakReference<Dialog> ref : list) {
            Dialog dialog = ref.get(); if (dialog != null && dialog.isShowing()) dialog.dismiss();
        }
        transfers.destroy(activity);
        managerPage.destroy(activity);
    }

    View page(ChromeSettingsPages.Page page) {
        try {
            return switch (page.args.getString(ChromeSettingsPages.ROUTE, "")) {
                case "scripts" -> managerPage.buildManager(page);
                case "editor" -> managerPage.buildFallbackEditor(page);
                case "detail" -> new ScriptDetailsPage(this, page).root;
                case "adblock" -> AdBlockSettingsPage.overview(this, page);
                case "module", "script_settings", "chrome_settings", "downloader_settings", "tests", "selftest", "adblock_selftest" -> nativeSettings(page);
                case "backups" -> {
                    updateObservers.add(new WeakReference<>(page));
                    yield new BackupPage(page, material, store,
                            selected -> transfers.startBackupExport(page.activity, selected),
                            () -> transfers.selectFile(page.activity, BackupTransferController.IMPORT_BACKUP)).root;
                }
                case "hooks" -> new HookStatusPage(page, material, adblock).root;
                case "mcp" -> new McpSettingsPage(page, material, engine.mcp(), () -> {
                    Bundle args = ChromeSettingsPages.args("module_log");
                    args.putInt("source", ModuleLog.Source.MCP.ordinal() + 1);
                    pages.open(page.activity, args);
                }).root;
                case "adblock_subscriptions" -> new AdBlockSubscriptionPage(this, page).root;
                case "adblock_rules" -> new AdBlockListPage(this, page, false).layout;
                case "adblock_sites" -> new AdBlockListPage(this, page, true).layout;
                case "module_log", "request_log" -> {
                    final View[] holder = new View[1];
                    holder[0] = new ModuleLogPage(page, material, log,
                            () -> transfers.exportModuleLog(page.activity),
                            rule -> AdBlockSettingsPage.appendAllowRule(this, page.activity, holder[0], rule)).root;
                    yield holder[0];
                }
                case "adblock_requests" -> {
                    final View[] holder = new View[1];
                    holder[0] = new AdBlockPageLogPage(page, material, adblock.pageLog(page.args.getInt("tab", -1)),
                            rule -> AdBlockSettingsPage.appendAllowRule(this, page.activity, holder[0], rule)).root;
                    yield holder[0];
                }
                default -> throw new IllegalArgumentException("未知设置页面");
            };
        } catch (Exception failure) {
            LinearLayout layout = column(page.activity);
            text(layout, "页面打开失败：" + failure.getMessage(), 16);
            button(layout, "返回", page::finish);
            return layout;
        }
    }

    LinearLayout pageLayout(Activity activity) {
        Context context = NativeUi.settingsContext(activity);
        LinearLayout layout = column(context);
        layout.setPadding(dp(context, 16), dp(context, 4), dp(context, 16), 0);
        layout.setBackgroundColor(NativeUi.surface(context));
        return layout;
    }

    /** Transfer horizontal content insets without changing Chrome's padding contract. */
    static View settingsFrame(Context context, View content, java.util.function.BiConsumer<Integer, Integer> insets) {
        FrameLayout root = new FrameLayout(context) {
            @Override public void setPadding(int left, int top, int right, int bottom) {
                super.setPadding(left, top, right, bottom);
                if (content != null && content.getLayoutParams() instanceof FrameLayout.LayoutParams params
                        && (params.leftMargin != -left || params.rightMargin != -right)) {
                    params.leftMargin = -left; params.rightMargin = -right;
                    content.setLayoutParams(params);
                }
                if (insets != null) insets.accept(left, right);
            }
            @Override public void setPaddingRelative(int start, int top, int end, int bottom) {
                boolean rtl = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
                setPadding(rtl ? end : start, top, rtl ? start : end, bottom);
            }
        };
        root.setClipToPadding(false);
        root.addView(content, new FrameLayout.LayoutParams(-1, -1));
        root.setPadding(dp(context, 16), 0, dp(context, 16), 0);
        return root;
    }

    void notifyUpdates() {
        updateObservers.removeIf(reference -> reference.get() == null);
        for (WeakReference<ChromeSettingsPages.Page> reference : new ArrayList<>(updateObservers)) {
            ChromeSettingsPages.Page page = reference.get();
            if (page != null && page.active && !page.leaving) page.refresh.run();
        }
    }

    /** Resolve the foreground owner before asking Chromium to cancel the navigation. */
    Runnable linkInstaller(Object contents, String address) throws Exception {
        if (contents == null || (Boolean) HostReflection.callMethod(contents, "isIncognito")) return null;
        Activity activity = ScriptBrowser.activity(contents);
        if (!foregroundContents(activity, contents)) return null;
        return () -> attempt(activity, () -> {
            if (foregroundContents(activity, contents)) managerPage.downloadOnline(activity, address);
        });
    }

    boolean foregroundContents(Activity activity, Object contents) {
        if (!alive(activity)) return false;
        Object tab = activeTab(activity);
        return tab != null && !(Boolean) HostReflection.callMethod(tab, "isIncognito")
                && HostReflection.callMethod(tab, "getWebContents") == contents;
    }

    private View nativeSettings(ChromeSettingsPages.Page page) {
        NativePreferences prefs = new NativePreferences(page, route -> pages.open(page.activity, route));
        preferences(page, prefs);
        Runnable refresh = page.refresh;
        page.refresh = () -> {
            if (!alive(page.activity) || page.leaving) return;
            refresh.run(); prefs.refreshChoices();
        };
        page.refresh.run();
        return prefs.root;
    }

    private void preferences(ChromeSettingsPages.Page page, NativePreferences prefs) {
        Activity activity = page.activity;
        switch (page.args.getString(ChromeSettingsPages.ROUTE, "")) {
            case "module" -> {
                Object features = prefs.category("功能");
                Object scripts = prefs.linkToggle(features, "启用用户脚本", "脚本设置与权限",
                        () -> pages.open(activity, "script_settings"), () -> store.allowed("global"), value -> {
                            store.policy("global", value);
                            toast(activity, "刷新页面后生效；已运行脚本需刷新停止");
                            page.refresh.run();
                        });
                Object adSwitch = prefs.toggle(features, "启用广告过滤", "普通标签页的网络过滤和元素隐藏，开启后请刷新网页",
                        () -> adblockConfig().optBoolean("enabled"), value -> saveAdblock("enabled", value));
                prefs.link(features, "Chrome 设置", "快捷入口、下载器、WebRTC、QUIC", "chrome_settings");
                page.refresh = () -> {
                    prefs.summary(scripts, (store.allowed("global") ? "已启用" : "已关闭") + " · 脚本设置与权限");
                    prefs.checked(adSwitch, adblockConfig().optBoolean("enabled"));
                };
                Object data = prefs.category("数据管理");
                prefs.link(data, "备份与恢复", "用户脚本、广告拦截和 Chrome 设置", "backups");
                Object debug = prefs.category("调试");
                prefs.link(debug, "模块日志", "异常、警告、MCP 与脚本输出", "module_log");
                prefs.link(debug, "Hook 状态", "检查入口与回调状态", "hooks");
                prefs.link(debug, "MCP", "全局接管普通标签页 · 供本地 AI 助手控制", "mcp");
                if (BuildConfig.DEBUG) {
                    prefs.link(debug, "自动测试", "用户脚本与广告拦截，查看结果与复制报告", "tests");
                }
                Object about = prefs.category("关于");
                prefs.row(about, "版本号", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                        () -> attempt(activity, () -> activity.startActivity(
                                new Intent(Intent.ACTION_VIEW, Uri.parse(OpenSourceLicenses.REPO_URL))
                                        .setPackage(ChromixPolicy.PACKAGE))));
                prefs.row(about, "已验证 Chrome", ChromixPolicy.TESTED_VERSION, null);
            }
            case "chrome_settings", "downloader_settings" -> {
                Object entries = prefs.category("快捷入口");
                Object pageInfoEntry = prefs.toggle(entries, "网站控件入口",
                        ChromePageInfoHooks.isActive()
                                ? "在地址栏左侧网站控件中显示「用户脚本」与「广告拦截」"
                                : "当前 Chrome 版本的网站控件入口暂不可用，已自动保留右上角菜单",
                        () -> store.allowed(ScriptStore.PAGE_INFO_ENTRY), value -> {
                            store.policy(ScriptStore.PAGE_INFO_ENTRY, value);
                            page.refresh.run();
                        });
                Object appMenuEntry = prefs.toggle(entries, "右上角菜单入口",
                        "保留 ⋮ 网页菜单快捷项（网站控件不可用或关闭时自动生效）",
                        () -> store.allowed(ScriptStore.APP_MENU_ENTRY), value -> {
                            store.policy(ScriptStore.APP_MENU_ENTRY, value);
                            page.refresh.run();
                        });
                Object omnibox = prefs.category("地址栏");
                if (omniboxHistoryAvailable) {
                    prefs.toggle(omnibox, "隐藏历史搜索词（实验）", "隐藏普通候选中的历史搜索词，下次输入或聚焦时生效",
                            () -> store.optedIn(ScriptStore.HIDE_SEARCH_HISTORY),
                            value -> store.policy(ScriptStore.HIDE_SEARCH_HISTORY, value));
                } else {
                    prefs.row(omnibox, "隐藏历史搜索词（实验）", "当前 Chrome 版本不可用", null);
                }
                Object network = prefs.category("网络与下载");
                ExternalDownloaderController.Choice choice = downloaders.new Choice(page, prefs, network);
                Object webRtc = prefs.toggle(network, "禁用 WebRTC", "",
                        store::webRtcBlocked, value -> {
                            store.setWebRtcBlocked(value);
                            ChromeNetworkPolicy.sync(store);
                            if (value && ChromeNetworkPolicy.webRtcState() != ChromeNetworkPolicy.State.UNAVAILABLE) {
                                toast(activity, ChromeNetworkPolicy.ENABLED_NOTICE_TOAST);
                            }
                            page.refresh.run();
                        });
                Object quic = prefs.toggle(network, "禁用 QUIC", "",
                        store::quicDisabled, value -> {
                            store.setQuicDisabled(value);
                            ChromeNetworkPolicy.sync(store);
                            if (value && ChromeNetworkPolicy.quicState() != ChromeNetworkPolicy.State.UNAVAILABLE) {
                                toast(activity, ChromeNetworkPolicy.ENABLED_NOTICE_TOAST);
                            }
                            page.refresh.run();
                        });
                page.refresh = () -> {
                    prefs.checked(pageInfoEntry, store.allowed(ScriptStore.PAGE_INFO_ENTRY));
                    prefs.checked(appMenuEntry, store.allowed(ScriptStore.APP_MENU_ENTRY));
                    choice.refresh();
                    boolean webRtcBlocked = store.webRtcBlocked();
                    prefs.checked(webRtc, webRtcBlocked);
                    prefs.summary(webRtc, ChromeNetworkPolicy.webRtcSummary(webRtcBlocked));
                    boolean quicDisabled = store.quicDisabled();
                    prefs.checked(quic, quicDisabled);
                    prefs.summary(quic, ChromeNetworkPolicy.quicSummary(quicDisabled));
                };
            }
            case "tests" -> {
                if (!BuildConfig.DEBUG) {
                    prefs.row(prefs.screen, "自动测试仅在测试版可用", "正式版已隐藏内置自动测试。", null);
                    return;
                }
                prefs.link(prefs.screen, "用户脚本", "脚本 API、运行时机与浏览器通信", "selftest");
                prefs.link(prefs.screen, "广告拦截", "订阅更新、失败回退与实际网页过滤", "adblock_selftest");
            }
            case "adblock_selftest" -> AdBlockSettingsPage.selfTestPreferences(this, page, prefs, selfTest);
            case "selftest" -> {
                if (!BuildConfig.DEBUG) {
                    prefs.row(prefs.screen, "自动测试仅在测试版可用", "正式版已隐藏内置自动测试。", null);
                    return;
                }
                Object status = prefs.row(prefs.screen, "测试状态", selfTest.summary(), null);
                Object heavy = prefs.toggle(prefs.screen, "包含大容量压测",
                        "默认关闭以加快日常回归；开启后加测 32 MiB 下载与大体积存储读写。",
                        selfTest::includeHeavy, selfTest::includeHeavy);
                Object savePicker = prefs.toggle(prefs.screen, "包含保存位置选择",
                        "默认关闭；开启后按提示先保存、再取消。手选测试文件请自行删除。",
                        selfTest::includeSavePicker, selfTest::includeSavePicker);
                Object system = prefs.toggle(prefs.screen, "包含系统交互",
                        "临时写入剪贴板，结束后恢复；需允许 Chrome 通知，并按测试页提示点击通知。",
                        selfTest::includeSystem, selfTest::includeSystem);
                prefs.row(prefs.screen, "运行全部测试", "自动打开专用标签页；请保持该页在前台。",
                        () -> {
                            if (adblock.selfTest.busy()) throw new IllegalStateException("请等待广告拦截测试结束");
                            selfTest.start(activity);
                        });
                prefs.row(prefs.screen, "按分组运行", "单独回归基础注入/Page、跨源框架、存储网络或 BFCache", () -> {
                    if (adblock.selfTest.busy()) throw new IllegalStateException("请等待广告拦截测试结束");
                    ScriptSelfTest.Group[] groups = ScriptSelfTest.Group.values();
                    String[] labels = new String[groups.length];
                    for (int i = 0; i < groups.length; i++) labels[i] = groups[i].label;
                    showGroupPicker(activity, "选择用户脚本测试分组", labels, idx -> selfTest.start(activity, groups[idx]));
                });
                prefs.row(prefs.screen, "重跑失败项", "仅重新执行包含上次失败用例的分组，保留其余结果", () -> {
                    if (adblock.selfTest.busy()) throw new IllegalStateException("请等待广告拦截测试结束");
                    if (!selfTest.retryFailed(activity)) toast(activity, "当前没有失败项");
                });
                prefs.row(prefs.screen, "停止测试", "保留本轮已完成的结果", selfTest::cancel);
                prefs.row(prefs.screen, "复制完整报告", "包含模块和 Chrome 版本、原生桥接、耗时及逐项结果", () -> {
                    copySelfTestReport(activity, "用户脚本自动测试", selfTest.report(false));
                });
                prefs.row(prefs.screen, "仅复制失败与诊断", "仅复制环境摘要、失败用例与 JS 异常快照", () -> {
                    copySelfTestReport(activity, "用户脚本失败诊断", selfTest.report(true));
                });
                Object category = prefs.category("测试结果");
                Object failedSummary = prefs.row(category, "失败项汇总", "当前无失败项", null);
                Map<String, Object> rows = new java.util.LinkedHashMap<>();
                for (Map.Entry<String, String> entry : ScriptSelfTest.CASES.entrySet()) {
                    rows.put(entry.getKey(), prefs.row(category, entry.getValue(), "", null));
                }
                prefs.row(prefs.screen, "测试说明", "内置用例使用独立临时数据，无需安装脚本，也不加入备份。"
                        + "结果保留到下一次运行或 Chrome 进程结束。通过内置用例不代表所有网站和第三方脚本均兼容。", null);
                page.refresh = () -> {
                    if (!alive(activity)) return;
                    prefs.summary(status, selfTest.summary());
                    prefs.checked(heavy, selfTest.includeHeavy());
                    prefs.checked(savePicker, selfTest.includeSavePicker());
                    prefs.checked(system, selfTest.includeSystem());
                    java.util.List<String> failedNames = new java.util.ArrayList<>();
                    for (Map.Entry<String, Object> entry : rows.entrySet()) {
                        ScriptSelfTest.Result result = selfTest.result(entry.getKey());
                        if ("failed".equals(result.status)) failedNames.add(ScriptSelfTest.CASES.get(entry.getKey()));
                        prefs.summary(entry.getValue(), result.labelWithDuration() + (result.detail.isEmpty() ? "" : " · " + result.detail));
                    }
                    prefs.summary(failedSummary, failedNames.isEmpty() ? "当前无失败项"
                            : "共 " + failedNames.size() + " 项失败：" + String.join("、", failedNames));
                };
                selfTest.observe(page.refresh); page.refresh.run();
            }
            case "script_settings" -> {
                Object permissions = prefs.category("脚本权限");
                Object httpOnly = prefs.toggle(permissions, "允许 GM_cookie 访问 HttpOnly Cookie",
                        "可选兼容功能，默认关闭；读取或创建 HttpOnly Cookie 还需在脚本详情中单独允许。",
                        () -> store.optedIn(ScriptStore.COOKIE_HTTP_ONLY),
                        value -> store.policy(ScriptStore.COOKIE_HTTP_ONLY, value));
                page.refresh = () -> prefs.checked(httpOnly, store.optedIn(ScriptStore.COOKIE_HTTP_ONLY));
            }
            default -> throw new IllegalArgumentException("未知设置页面");
        }
    }

    void copySelfTestReport(Activity activity, String label, String report) {
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) throw new IllegalStateException("剪贴板不可用");
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, report));
        toast(activity, "测试报告已复制");
    }

    void showGroupPicker(Activity activity, String title, String[] labels, java.util.function.IntConsumer onPick) {
        Dialog dialog = dialog(activity, title, false);
        Context ctx = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, title, false), new LinearLayout.LayoutParams(-1, -2));

        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(-1, -2);
        listLp.topMargin = dp(ctx, 14);
        layout.addView(list, listLp);

        int itemText = NativeUi.color(ctx, android.R.attr.textColorPrimary);
        int itemSurface = NativeUi.groupSurface(ctx);
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            TextView item = new TextView(ctx);
            item.setText(labels[i]);
            item.setTextSize(15);
            item.setTextColor(itemText);
            item.setMinHeight(dp(ctx, 48));
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(ctx, 16), dp(ctx, 12), dp(ctx, 16), dp(ctx, 12));
            item.setBackground(NativeUi.groupedItemShape(ctx, itemSurface, i, labels.length));
            item.setClipToOutline(true);
            NativeUi.selectable(item, 0);
            item.setOnClickListener(v -> {
                dialog.dismiss();
                attempt(activity, () -> onPick.accept(index));
            });
            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0) itemLp.topMargin = dp(ctx, 2);
            list.addView(item, itemLp);
        }

        LinearLayout actions = actions(layout);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) actions.getLayoutParams()).topMargin = dp(ctx, 16);
        Button cancel = material.tonalButton(ctx);
        cancel.setText("取消");
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        NativeUi.presentDialog(activity, dialog, layout, 400);
    }

    boolean openDownloaderDownloads(Activity activity) { return downloaders.openDownloaderDownloads(activity); }

    boolean externalDownload(Object contents, String url, String method) { return downloaders.externalDownload(contents, url, method); }

    JSONObject adblockConfig() {
        try { return adblock.config(); } catch (Exception failure) { throw new IllegalStateException(failure); }
    }

    private void saveAdblock(String field, Object value) {
        try { adblock.save(field, value); } catch (Exception failure) { throw new IllegalArgumentException(failure.getMessage(), failure); }
    }

    interface PanelHost {
        boolean isShowing();
        void dismiss();
        void notifyChanged(String message, Runnable reloadAction);
        default int scrollY() { return 0; }
        default void scrollTo(int y) { }
        default boolean embedded() { return false; }
    }
    record PanelSession(Runnable start, Runnable cleanup) { }

    void reloadTab(Activity activity, Object tab, Object contents, Dialog dismissOnAction) {
        reloadTab(activity, tab, contents,
                () -> { if (dismissOnAction != null && dismissOnAction.isShowing()) dismissOnAction.dismiss(); });
    }

    void reloadTab(Activity activity, Object tab, Object contents, Runnable dismissOnAction) {
        if (dismissOnAction != null) dismissOnAction.run();
        AdBlockSession active = contents == null ? null : adblock.session(contents);
        if (active != null && active.reloadPage()) return;
        int tabId;
        try { tabId = ChromeHost.tabId(tab); }
        catch (Exception ignored) { tabId = -1; }
        final int targetId = tabId;
        if (targetId < 0) {
            toast(activity, "请手动刷新当前页面");
            return;
        }
        network.submit(() -> {
            boolean ok = ScriptDevTools.reloadTab(targetId);
            if (!ok) post(() -> toast(activity, "自动刷新未就绪，请手动刷新页面"));
        });
    }

    LinearLayout detailGroup(LinearLayout parent) {
        Context context = parent.getContext();
        LinearLayout group = new LinearLayout(context); group.setOrientation(LinearLayout.VERTICAL);
        group.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 20));
        group.setClipToOutline(true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(context, 14); parent.addView(group, params);
        return group;
    }

    void openEditor(Activity activity, ScriptStore.Entry original, String source) {
        managerPage.openEditor(activity, original, source);
    }

    public void adblockPanel(Activity activity) {
        AdBlockPanels.showPanel(this, activity);
    }

    public void panel(Activity activity) {
        ScriptPagePanel.show(this, engine, activity);
    }

    PanelSession buildScriptPanelContent(Activity activity, Context context, LinearLayout container, PanelHost host) {
        return ScriptPagePanel.buildContent(this, engine, activity, context, container, host);
    }

    void editExclusion(Activity activity, String id, String previous, Runnable saved) {
        ScriptPagePanel.editExclusion(this, activity, id, previous, saved);
    }

    void exclusionRules(LinearLayout parent, String id, java.util.function.Consumer<String> edit, Runnable changed) {
        ScriptPagePanel.exclusionRules(this, parent, id, edit, changed);
    }

    void hideKeyboard(View view) {
        android.view.inputmethod.InputMethodManager keyboard = (android.view.inputmethod.InputMethodManager)
                view.getContext().getSystemService(Context.INPUT_METHOD_SERVICE);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(view.getWindowToken(), 0);
        view.clearFocus();
    }

    void panelSwitch(LinearLayout parent, String label, boolean checked, java.util.function.Consumer<Boolean> change) {
        CompoundButton toggle = material.toggle(parent.getContext());
        toggle.setChecked(checked); toggle.setMinHeight(dp(parent.getContext(), 48));
        toggle.setContentDescription(label); toggle.setTooltipText(label);
        toggle.setOnCheckedChangeListener((view, enabled) -> attempt(parent.getContext(), () -> change.accept(enabled)));
        parent.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
    }

    void selectable(View view) {
        NativeUi.selectable(view);
    }

    boolean current(Activity activity, Object tab, String url) {
        try {
            return alive(activity) && activeTab(activity) == tab
                    && url.equals(ChromeHost.urlSpec(HostReflection.callMethod(tab, "getUrl")));
        } catch (Throwable ignored) { return false; }
    }

    void export(Activity activity, String text, String name, String mime) {
        transfers.export(activity, text, name, mime);
    }

    public boolean activityResult(Activity activity, int request, int result, Intent data) {
        if (managerPage.handleEditResult(activity, request, result, data)) return true;
        return transfers.handleActivityResult(activity, request, result, data);
    }

    String version(UserScript script) { return script.version.isEmpty() ? "未声明" : script.version; }

    void fileError(Activity activity, String title, String message) {
        confirm(activity, title, message, "知道了", null, () -> {});
    }

    void attempt(Context context, Runnable action) {
        try { action.run(); } catch (Throwable failure) { toast(context, "操作失败：" + failure.getMessage()); }
    }
    void toast(Context context, String value) { Toast.makeText(context, value == null ? "操作失败" : value, Toast.LENGTH_LONG).show(); }

}
