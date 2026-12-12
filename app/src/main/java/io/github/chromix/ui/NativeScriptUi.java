package io.github.chromix.ui;

import io.github.chromix.core.DiagnosticMessages;
import static io.github.chromix.ui.ModuleStrings.string;

import io.github.chromix.R;






import io.github.chromix.BuildConfig;
import io.github.chromix.script.ScriptDetails;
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
        catch (Exception failure) { throw new IllegalStateException(string(activity, R.string.could_not_read_the_active_tab), failure); }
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

    String updatedDate(Context context, long millis) {
        return millis == 0 ? string(context, R.string.no_records) : java.text.DateFormat.getDateTimeInstance(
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
        for (String[] link : new String[][]{{string(context, R.string.homepage), home}, {string(context, R.string.support), support}}) {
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
                    new Intent(Intent.ACTION_VIEW, Uri.parse(link[1])).setPackage(context.getPackageName()))));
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

        NativeUi.presentDialog(activity, dialog, layout, 380);
        return dialog;
    }

    private boolean closed;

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
                default -> throw new IllegalArgumentException(string(page.activity, R.string.unknown_settings_page));
            };
        } catch (Exception failure) {
            LinearLayout layout = column(page.activity);
            text(layout, string(page.activity, R.string.could_not_open_page) + failure.getMessage(), 16);
            button(layout, string(page.activity, R.string.back), page::finish);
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
        return foregroundContents(activity, null, contents);
    }

    boolean foregroundContents(Activity activity, Object sourceTab, Object contents) {
        if (!alive(activity)) return false;
        Object tab = activeTab(activity);
        return tab != null && (sourceTab == null || sourceTab == tab)
                && !(Boolean) HostReflection.callMethod(tab, "isIncognito")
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
        var strings = ModuleStrings.forHost(activity);
        switch (page.args.getString(ChromeSettingsPages.ROUTE, "")) {
            case "module" -> {
                Object features = prefs.category(strings.getString(R.string.features));
                Object scripts = prefs.linkToggle(features, strings.getString(R.string.enable_scripts), strings.getString(R.string.permissions_summary),
                        () -> pages.open(activity, "script_settings"), () -> store.allowed("global"), value -> {
                            store.policy("global", value);
                            toast(activity, strings.getString(R.string.refresh_scripts));
                            page.refresh.run();
                        });
                Object adSwitch = prefs.toggle(features, strings.getString(R.string.enable_filter), strings.getString(R.string.filter_summary),
                        () -> adblockConfig().optBoolean("enabled"), value -> saveAdblock("enabled", value));
                prefs.link(features, strings.getString(R.string.chrome_settings), strings.getString(R.string.chrome_summary), "chrome_settings");
                page.refresh = () -> {
                    prefs.summary(scripts, strings.getString(store.allowed("global") ? R.string.scripts_enabled_summary : R.string.scripts_disabled_summary));
                    prefs.checked(adSwitch, adblockConfig().optBoolean("enabled"));
                };
                Object data = prefs.category(strings.getString(R.string.data_management));
                prefs.link(data, strings.getString(R.string.backups), strings.getString(R.string.backup_summary), "backups");
                Object debug = prefs.category(strings.getString(R.string.debug));
                prefs.link(debug, strings.getString(R.string.module_log), strings.getString(R.string.log_summary), "module_log");
                prefs.link(debug, strings.getString(R.string.hooks), strings.getString(R.string.hook_summary), "hooks");
                if (BuildConfig.DEBUG) {
                    prefs.link(debug, strings.getString(R.string.tests), strings.getString(R.string.test_summary), "tests");
                }
                Object about = prefs.category(strings.getString(R.string.about));
                prefs.row(about, strings.getString(R.string.version), BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
                        () -> attempt(activity, () -> activity.startActivity(
                                new Intent(Intent.ACTION_VIEW, Uri.parse(OpenSourceLicenses.REPO_URL))
                                        .setPackage(activity.getPackageName()))));
                prefs.row(about, strings.getString(R.string.tested_chrome), ChromixPolicy.TESTED_VERSION, null);
            }
            case "chrome_settings", "downloader_settings" -> {
                Object entries = prefs.category(strings.getString(R.string.shortcuts));
                Object pageInfoEntry = prefs.toggle(entries, strings.getString(R.string.site_controls),
                        ChromePageInfoHooks.isActive()
                                ? strings.getString(R.string.site_controls_summary)
                                : strings.getString(R.string.site_controls_unavailable),
                        () -> store.allowed(ScriptStore.PAGE_INFO_ENTRY), value -> {
                            store.policy(ScriptStore.PAGE_INFO_ENTRY, value);
                            page.refresh.run();
                        });
                Object appMenuEntry = prefs.toggle(entries, strings.getString(R.string.menu_entry),
                        strings.getString(R.string.menu_summary),
                        () -> store.allowed(ScriptStore.APP_MENU_ENTRY), value -> {
                            store.policy(ScriptStore.APP_MENU_ENTRY, value);
                            page.refresh.run();
                        });
                Object omnibox = prefs.category(strings.getString(R.string.omnibox));
                if (omniboxHistoryAvailable) {
                    prefs.toggle(omnibox, strings.getString(R.string.hide_history), strings.getString(R.string.hide_history_summary),
                            () -> store.optedIn(ScriptStore.HIDE_SEARCH_HISTORY),
                            value -> store.policy(ScriptStore.HIDE_SEARCH_HISTORY, value));
                } else {
                    prefs.row(omnibox, strings.getString(R.string.hide_history), strings.getString(R.string.unavailable), null);
                }
                Object downloads = prefs.category(strings.getString(R.string.downloads));
                ExternalDownloaderController.Choice choice = downloaders.new Choice(page, prefs, downloads);
                Object network = prefs.category(strings.getString(R.string.network));
                Object webRtc = prefs.toggle(network, strings.getString(R.string.disable_webrtc), "",
                        store::webRtcBlocked, value -> {
                            store.setWebRtcBlocked(value);
                            ChromeNetworkPolicy.sync(store);
                            if (value && ChromeNetworkPolicy.webRtcState() != ChromeNetworkPolicy.State.UNAVAILABLE) {
                                toast(activity, strings.getString(R.string.policy_notice));
                            }
                            page.refresh.run();
                        });
                Object quic = prefs.toggle(network, strings.getString(R.string.disable_quic), "",
                        store::quicDisabled, value -> {
                            store.setQuicDisabled(value);
                            ChromeNetworkPolicy.sync(store);
                            if (value && ChromeNetworkPolicy.quicState() != ChromeNetworkPolicy.State.UNAVAILABLE) {
                                toast(activity, strings.getString(R.string.policy_notice));
                            }
                            page.refresh.run();
                        });
                page.refresh = () -> {
                    prefs.checked(pageInfoEntry, store.allowed(ScriptStore.PAGE_INFO_ENTRY));
                    prefs.checked(appMenuEntry, store.allowed(ScriptStore.APP_MENU_ENTRY));
                    choice.refresh();
                    boolean webRtcBlocked = store.webRtcBlocked();
                    prefs.checked(webRtc, webRtcBlocked);
                    prefs.summary(webRtc, strings.getString(ChromeNetworkPolicy.summaryResource(true, webRtcBlocked)));
                    boolean quicDisabled = store.quicDisabled();
                    prefs.checked(quic, quicDisabled);
                    prefs.summary(quic, strings.getString(ChromeNetworkPolicy.summaryResource(false, quicDisabled)));
                };
            }
            case "tests" -> {
                if (!BuildConfig.DEBUG) {
                    prefs.row(prefs.screen, strings.getString(R.string.test_debug_only), strings.getString(R.string.test_release), null);
                    return;
                }
                prefs.link(prefs.screen, strings.getString(R.string.userscripts), strings.getString(R.string.script_test_summary), "selftest");
                prefs.link(prefs.screen, strings.getString(R.string.adblock), strings.getString(R.string.filter_test_summary), "adblock_selftest");
            }
            case "adblock_selftest" -> AdBlockSettingsPage.selfTestPreferences(this, page, prefs, selfTest);
            case "selftest" -> {
                if (!BuildConfig.DEBUG) {
                    prefs.row(prefs.screen, strings.getString(R.string.test_debug_only), strings.getString(R.string.test_release), null);
                    return;
                }
                Object status = prefs.row(prefs.screen, string(activity, R.string.test_status), selfTest.summary(ModuleStrings.forHost(activity)), null);
                Object heavy = prefs.toggle(prefs.screen, string(activity, R.string.include_large_data_tests),
                        string(activity, R.string.adds_a_32_mib_download_and_large_storage),
                        selfTest::includeHeavy, selfTest::includeHeavy);
                Object savePicker = prefs.toggle(prefs.screen, string(activity, R.string.test_save_location_picker),
                        string(activity, R.string.save_a_file_and_then_cancel_when_prompted),
                        selfTest::includeSavePicker, selfTest::includeSavePicker);
                Object system = prefs.toggle(prefs.screen, string(activity, R.string.include_system_interactions),
                        string(activity, R.string.temporarily_changes_and_restores_the_clipboard_allow_chrome),
                        selfTest::includeSystem, selfTest::includeSystem);
                prefs.row(prefs.screen, string(activity, R.string.run_all_tests), string(activity, R.string.opens_a_dedicated_tab_keep_it_in_the),
                        () -> {
                            if (adblock.selfTest.busy()) throw new IllegalStateException(string(activity, R.string.wait_for_ad_blocking_tests_to_finish));
                            selfTest.start(activity);
                        });
                prefs.row(prefs.screen, string(activity, R.string.run_a_group), string(activity, R.string.test_injection_cross_origin_frames_storage_and_networking), () -> {
                    if (adblock.selfTest.busy()) throw new IllegalStateException(string(activity, R.string.wait_for_ad_blocking_tests_to_finish));
                    ScriptSelfTest.Group[] groups = ScriptSelfTest.Group.values();
                    String[] labels = new String[groups.length];
                    for (int i = 0; i < groups.length; i++) labels[i] = string(activity, groups[i].title);
                    showGroupPicker(activity, string(activity, R.string.choose_a_userscript_test_group), labels, idx -> selfTest.start(activity, groups[idx]));
                });
                prefs.row(prefs.screen, string(activity, R.string.retry_failed_tests), string(activity, R.string.run_the_groups_with_failed_tests_and_keep), () -> {
                    if (adblock.selfTest.busy()) throw new IllegalStateException(string(activity, R.string.wait_for_ad_blocking_tests_to_finish));
                    if (!selfTest.retryFailed(activity)) toast(activity, string(activity, R.string.no_failed_tests));
                });
                prefs.row(prefs.screen, string(activity, R.string.stop_tests), string(activity, R.string.keep_completed_results), selfTest::cancel);
                prefs.row(prefs.screen, string(activity, R.string.copy_full_report), string(activity, R.string.module_and_chrome_versions_native_bridge_timings_and), () -> {
                    copySelfTestReport(activity, string(activity, R.string.userscript_tests), selfTest.report(ModuleStrings.forHost(activity), false));
                });
                prefs.row(prefs.screen, string(activity, R.string.copy_failures_and_diagnostics), string(activity, R.string.environment_summary_failed_tests_and_js_exception_snapshots), () -> {
                    copySelfTestReport(activity, string(activity, R.string.userscript_diagnostics), selfTest.report(ModuleStrings.forHost(activity), true));
                });
                Object category = prefs.category(string(activity, R.string.test_results));
                Object failedSummary = prefs.row(category, string(activity, R.string.failed_tests), string(activity, R.string.no_failures), null);
                Map<String, Object> rows = new java.util.LinkedHashMap<>();
                for (Map.Entry<String, String> entry : ScriptSelfTest.CASES.entrySet()) {
                    rows.put(entry.getKey(), prefs.row(category, string(activity, ScriptSelfTest.CASE_TITLES.get(entry.getKey())), "", null));
                }
                prefs.row(prefs.screen, string(activity, R.string.about_these_tests), string(activity, R.string.tests_use_temporary_data_test_scripts_are_excluded)
                        + string(activity, R.string.results_last_until_the_next_run_or_chrome), null);
                page.refresh = () -> {
                    if (!alive(activity)) return;
                    prefs.summary(status, selfTest.summary(ModuleStrings.forHost(activity)));
                    prefs.checked(heavy, selfTest.includeHeavy());
                    prefs.checked(savePicker, selfTest.includeSavePicker());
                    prefs.checked(system, selfTest.includeSystem());
                    java.util.List<String> failedNames = new java.util.ArrayList<>();
                    for (Map.Entry<String, Object> entry : rows.entrySet()) {
                        ScriptSelfTest.Result result = selfTest.result(entry.getKey());
                        if ("failed".equals(result.status)) failedNames.add(string(activity, ScriptSelfTest.CASE_TITLES.get(entry.getKey())));
                        prefs.summary(entry.getValue(), result.labelWithDuration(ModuleStrings.forHost(activity)) + (result.detail.isEmpty() ? "" : " · " + DiagnosticMessages.display(ModuleStrings.forHost(activity), result.detail)));
                    }
                    prefs.summary(failedSummary, failedNames.isEmpty() ? string(activity, R.string.no_failures)
                            : string(activity, R.string.total) + failedNames.size() + string(activity, R.string.failed) + String.join("、", failedNames));
                };
                selfTest.observe(page.refresh); page.refresh.run();
            }
            case "script_settings" -> {
                Object permissions = prefs.category(strings.getString(R.string.script_permissions));
                Object httpOnly = prefs.toggle(permissions, strings.getString(R.string.allow_httponly),
                        strings.getString(R.string.httponly_summary),
                        () -> store.optedIn(ScriptStore.COOKIE_HTTP_ONLY),
                        value -> store.policy(ScriptStore.COOKIE_HTTP_ONLY, value));
                page.refresh = () -> prefs.checked(httpOnly, store.optedIn(ScriptStore.COOKIE_HTTP_ONLY));
            }
            default -> throw new IllegalArgumentException(string(activity, R.string.unknown_settings_page));
        }
    }

    void copySelfTestReport(Activity activity, String label, String report) {
        android.content.ClipboardManager clipboard = (android.content.ClipboardManager)
                activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) throw new IllegalStateException(string(activity, R.string.clipboard_unavailable));
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText(label, report));
        toast(activity, string(activity, R.string.test_report_copied));
    }

    void showGroupPicker(Activity activity, String title, String[] labels, java.util.function.IntConsumer onPick) {
        Dialog dialog = dialog(activity, title, false);
        Context ctx = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(ctx);
        layout.addView(NativeUi.dialogTitle(ctx, title, false), new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = NativeUi.boundedScroll(ctx, .62f);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2, 1);
        scrollLp.topMargin = dp(ctx, 14);
        layout.addView(scroll, scrollLp);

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
            if (i > 0) itemLp.topMargin = dp(ctx, 3);
            list.addView(item, itemLp);
        }

        LinearLayout actions = actions(layout);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        ((LinearLayout.LayoutParams) actions.getLayoutParams()).topMargin = dp(ctx, 16);
        Button cancel = material.tonalButton(ctx);
        cancel.setText(string(activity, R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        NativeUi.presentDialog(activity, dialog, layout, 420);
    }

    boolean openDownloaderDownloads(Activity activity) { return downloaders.openDownloaderDownloads(activity); }

    boolean externalDownload(Object sourceTab, Object contents, String url, String method) {
        return downloaders.externalDownload(sourceTab, contents, url, method, engine.downloadUserAgent(contents));
    }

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
            toast(activity, string(activity, R.string.reload_this_page_manually));
            return;
        }
        network.submit(() -> {
            boolean ok = ScriptDevTools.reloadTab(targetId);
            if (!ok) post(() -> toast(activity, string(activity, R.string.automatic_reload_unavailable_reload_the_page_manually)));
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

    String version(Context context, UserScript script) { return script.version.isEmpty() ? string(context, R.string.unspecified_label) : script.version; }

    void fileError(Activity activity, String title, String message) {
        confirm(activity, title, message, string(activity, R.string.ok_label_text), null, () -> {});
    }

    void attempt(Context context, Runnable action) {
        try { action.run(); } catch (Throwable failure) { toast(context, string(context, R.string.action_failed_label) + failure.getMessage()); }
    }
    void toast(Context context, String value) { Toast.makeText(context, value == null ? string(context, R.string.action_failed) : value, Toast.LENGTH_LONG).show(); }

}
