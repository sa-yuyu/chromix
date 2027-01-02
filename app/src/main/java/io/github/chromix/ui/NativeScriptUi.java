package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;

import io.github.chromix.R;

import io.github.chromix.BuildConfig;
import io.github.chromix.script.ScriptDetails;
import io.github.chromix.script.ScriptEngine;
import io.github.chromix.script.ScriptIcons;
import io.github.chromix.script.ScriptRemote;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.ScriptUpdateController;
import io.github.chromix.script.UserScript;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.adblock.AdBlockSession;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.OpenSourceLicenses;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.CdpClient;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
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
    private final ScriptEngine engine;
    void notificationIntent(Intent intent) { engine.notificationIntent(intent); }
    public void attachLoader(ClassLoader loader) { pages.attachLoader(loader); }
    void externalLaunchIntent(Intent intent) { pages.externalLaunchIntent(intent); }
    void consumeExternalLaunch(Activity activity) { pages.consumeExternalLaunch(activity); }
    final AdBlockService adblock;
    Runnable syncDownloads;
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

    public NativeScriptUi(ClassLoader loader, ScriptStore store, ScriptEngine engine, AdBlockService adblock, ModuleLog log) {
        this.log = log;
        this.store = store; this.engine = engine; this.adblock = adblock;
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

    boolean activeTabIncognito(Activity activity) {
        if (activity == null) return false;
        try {
            Object tab = ChromeHost.activeTab(activity);
            return tab != null && ChromeHost.incognito(tab);
        } catch (Throwable ignored) {
            return false;
        }
    }

    Dialog dialog(Activity activity, String title, boolean panel) {
        return dialog(activity, title, panel, false);
    }

    Dialog dialog(Activity activity, String title, boolean panel, boolean incognito) {
        Context themed = incognito ? NativeUi.incognitoSettingsContext(activity) : NativeUi.settingsContext(activity);
        Dialog dialog = new Dialog(themed);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setTitle(title);
        if (incognito && dialog.getWindow() != null) {
            dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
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
        view.setText(title); view.setAllCaps(false); view.setTextSize(UiMetrics.BODY);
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
        record Link(Icon icon, int label, String url) { }
        for (Link link : java.util.List.of(new Link(Icon.HOME, R.string.homepage, home),
                new Link(Icon.SUPPORT, R.string.support, support))) {
            if (link.url().isEmpty()) continue;
            TextView view = new TextView(context); view.setText(string(context, link.label())); view.setTextSize(UiMetrics.SUPPORTING);
            view.setGravity(Gravity.CENTER_VERTICAL); view.setMinHeight(dp(context, UiMetrics.CONTROL_HEIGHT));
            view.setPaddingRelative(0, 0, dp(context, 20), 0);
            android.content.res.ColorStateList tint = NativeUi.enabledColors(NativeUi.accent(context));
            view.setTextColor(tint);
            ChromeUiIcon icon = new ChromeUiIcon(context, link.icon()); icon.setTintList(tint);
            icon.setBounds(0, 0, dp(context, 16), dp(context, 16));
            view.setCompoundDrawablesRelative(icon, null, null, null); view.setCompoundDrawablePadding(dp(context, 5));
            String shownUrl = ScriptDetails.displayUrl(link.url());
            view.setContentDescription(view.getText() + ": " + shownUrl); view.setTooltipText(shownUrl);
            NativeUi.selectable(view, 8);
            view.setOnClickListener(v -> attempt(context, () -> context.startActivity(
                    new Intent(Intent.ACTION_VIEW, Uri.parse(link.url())).setPackage(context.getPackageName()))));
            row.addView(view, new LinearLayout.LayoutParams(-2, -2));
        }
    }

    Button compactAction(LinearLayout row, Icon icon, String label, Runnable action) {
        Context context = row.getContext();
        Button button = material.button(context, false);
        button.setText(label); button.setTextSize(UiMetrics.BODY); button.setAllCaps(false);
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
        if (label.isEmpty()) {
            row.addView(button, new LinearLayout.LayoutParams(touchSize, touchSize));
        } else {
            button.setMinHeight(touchSize);
            button.setMinimumHeight(touchSize);
            row.addView(button, new LinearLayout.LayoutParams(-2, -2));
        }
        return button;
    }

    Button iconAction(LinearLayout row, Icon icon, String description, Runnable action) {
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
        return confirm(activity, title, message, positive, negative, false, accepted, null);
    }

    Dialog confirm(Activity activity, String title, String message,
            String positive, String negative, Runnable accepted, Runnable cancelled) {
        return confirm(activity, title, message, positive, negative, false, accepted, cancelled);
    }

    Dialog confirmDanger(Activity activity, String title, String message,
            String positive, String negative, Runnable accepted) {
        return confirm(activity, title, message, positive, negative, true, accepted, null);
    }

    private Dialog confirm(Activity activity, String title, String message,
            String positive, String negative, boolean danger, Runnable accepted, Runnable cancelled) {
        if (!alive(activity)) return null;
        Dialog dialog = dialog(activity, title, true, activeTabIncognito(activity));
        dialog.setCanceledOnTouchOutside(false);
        Context context = dialog.getContext();
        LinearLayout layout = NativeUi.dialogContainer(context);

        if (danger) {
            layout.addView(NativeUi.dialogHeroIcon(context, Icon.DELETE,
                    NativeUi.errorContainer(context), NativeUi.onErrorContainer(context)));
        }

        layout.addView(NativeUi.dialogTitle(context, title, danger), new LinearLayout.LayoutParams(-1, -2));

        if (message != null && !message.isEmpty()) {
            ScrollView body = NativeUi.boundedScroll(context, 0.4f);
            body.addView(NativeUi.dialogBody(context, message, danger), new ViewGroup.LayoutParams(-1, -2));
            LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(-1, -2, 1);
            bodyLp.topMargin = dp(context, 12);
            layout.addView(body, bodyLp);
        }

        LinearLayout actions = NativeUi.dialogActions(context, false);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(context, 22);
        layout.addView(actions, actLp);

        if (cancelled != null) dialog.setOnCancelListener(ignored -> cancelled.run());
        if (negative != null) {
            Button cancel = material.tonalButton(context);
            cancel.setText(negative);
            cancel.setOnClickListener(v -> {
                if (cancelled != null) dialog.cancel();
                else dialog.dismiss();
            });
            actions.addView(cancel, new LinearLayout.LayoutParams(-2, -2));
        }
        Button accept = danger ? material.dangerButton(context) : material.button(context, true);
        accept.setText(positive);
        accept.setOnClickListener(v -> { dialog.dismiss(); accepted.run(); });
        actions.addView(accept, new LinearLayout.LayoutParams(-2, -2));

        NativeUi.presentDialog(activity, dialog, layout, NativeUi.DIALOG_COMPACT);
        return dialog;
    }

    private boolean closed;

    void post(Runnable action) { main.post(() -> { if (!closed) action.run(); }); }

    void runFile(Runnable action) { transfers.runFile(action); }

    public void close() {
        closed = true;
        main.removeCallbacksAndMessages(null);
        managerPage.close();
        icons.close(); transfers.close(); network.shutdownNow();
    }

    void saveHostState(Activity activity, android.os.Bundle state) {
        managerPage.saveEditorState(activity, state);
        transfers.saveState(activity, state);
    }

    void restoreHostState(Activity activity, android.os.Bundle state) {
        managerPage.restoreEditorState(activity, state);
        transfers.restoreState(activity, state);
    }

    public void destroy(Activity activity) {
        pages.destroy(activity);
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
                case "module", "script_settings", "incognito_settings", "chrome_settings", "downloader_settings", "search_engine_settings",
                        "site_controls_settings", BottomBarSettingsPage.TOOLBAR_ROUTE, BottomBarSettingsPage.ADDRESS_ROUTE -> nativeSettings(page);
                case BottomBarSettingsPage.MENU_ORDER_ROUTE -> new BottomBarSettingsPage.MenuOrderView(this, page).root;
                case "backups" -> {
                    updateObservers.add(new WeakReference<>(page));
                    yield new BackupPage(page, material, store, this::runFile,
                            selected -> transfers.startBackupExport(page.activity, selected),
                            () -> transfers.selectFile(page.activity, BackupTransferController.IMPORT_BACKUP)).root;
                }
                case "hooks" -> new HookStatusPage(page, this).root;
                case "adblock_subscriptions" -> new AdBlockSubscriptionPage(this, page).root;
                case "adblock_rules" -> new AdBlockListPage(this, page, false).layout;
                case "adblock_sites" -> new AdBlockListPage(this, page, true).layout;
                case "module_log", "request_log", "script_log" -> {
                    ModuleLog.Scope scope = switch (page.args.getString(ChromeSettingsPages.ROUTE, "")) {
                        case "request_log" -> ModuleLog.Scope.NETWORK;
                        case "script_log" -> ModuleLog.Scope.SCRIPT;
                        default -> ModuleLog.Scope.MODULE;
                    };
                    page.args.putString("scope", scope.name());
                    final View[] holder = new View[1];
                    holder[0] = new ModuleLogPage(page, material, log,
                            filter -> transfers.exportLog(page.activity, filter),
                            () -> new DiagnosticReportDialog(this, page).show(),
                            scope == ModuleLog.Scope.NETWORK
                                    ? rule -> AdBlockSettingsPage.appendAllowRule(this, page.activity, holder[0], rule)
                                    : null).root;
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
        if (contents == null || ((Boolean) HostReflection.callMethod(contents, "isIncognito") && !store.incognitoScripts())) return null;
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

    static String incognitoSummary(java.util.function.IntFunction<String> labeler,
            boolean enabled, boolean adblock, boolean scripts, boolean downloader) {
        if (!enabled) return "";
        List<String> active = new ArrayList<>(3);
        if (adblock) active.add(labeler.apply(R.string.adblock));
        if (scripts) active.add(labeler.apply(R.string.userscripts));
        if (downloader) active.add(labeler.apply(R.string.external_downloader));
        if (active.isEmpty()) return labeler.apply(R.string.incognito_master_on_none);
        return String.join(labeler.apply(R.string.script_list_separator), active);
    }

    private void preferences(ChromeSettingsPages.Page page, NativePreferences prefs) {
        Activity activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        switch (page.args.getString(ChromeSettingsPages.ROUTE, "")) {
            case "module" -> {
                Object features = prefs.category(strings.getString(R.string.features));
                Object scripts = prefs.linkToggle(features, strings.getString(R.string.enable_scripts), "",
                        () -> pages.open(activity, "script_settings"), () -> store.allowed("global"), value -> {
                            store.policy("global", value);
                            toast(activity, strings.getString(R.string.refresh_scripts));
                            page.refresh.run();
                        });
                Object adSwitch = prefs.toggle(features, strings.getString(R.string.enable_filter), strings.getString(R.string.filter_summary),
                        () -> adblockConfig().optBoolean("enabled"), value -> {
                            saveAdblock("enabled", value);
                            page.refresh.run();
                        });
                Object incognito = prefs.linkToggle(features, strings.getString(R.string.incognito_settings), "",
                        () -> pages.open(activity, "incognito_settings"), store::incognitoEnabled, value -> {
                            store.policy(ScriptStore.INCOGNITO_ENABLED, value);
                            page.refresh.run();
                        });
                prefs.link(features, strings.getString(R.string.chrome_settings), "", "chrome_settings");
                Object data = prefs.category(strings.getString(R.string.data_management));
                prefs.link(data, strings.getString(R.string.backups), "", "backups");
                Object debug = prefs.category(strings.getString(R.string.debug));
                prefs.link(debug, strings.getString(R.string.module_log), "", "module_log");
                prefs.link(debug, strings.getString(R.string.network_log), "", "request_log");
                prefs.link(debug, strings.getString(R.string.hooks), "", "hooks");
                Object about = prefs.category(strings.getString(R.string.about));
                prefs.row(about, strings.getString(R.string.module_version), BuildConfig.VERSION_NAME,
                        () -> attempt(activity, () -> activity.startActivity(
                                new Intent(Intent.ACTION_VIEW, Uri.parse(OpenSourceLicenses.REPO_URL))
                                        .setPackage(activity.getPackageName()))));
                prefs.row(about, strings.getString(R.string.chrome_version), ChromeCompatibility.version(activity), null);
                var compatibility = prefs.compatibility(about);
                page.refresh = () -> {
                    prefs.checked(scripts, store.allowed("global"));
                    prefs.checked(adSwitch, adblockConfig().optBoolean("enabled"));
                    boolean incognitoOn = store.incognitoEnabled();
                    prefs.checked(incognito, incognitoOn);
                    prefs.summary(incognito, incognitoSummary(strings::getString, incognitoOn,
                            store.incognitoAdBlockSelected(), store.incognitoScriptsSelected(),
                            store.incognitoDownloaderSelected()));
                    compatibility.accept(ChromeCompatibility.inspect(this).status());
                };
            }
            case "incognito_settings" -> {
                Object master = prefs.toggle(prefs.screen,
                        strings.getString(R.string.incognito_enable_title),
                        "",
                        store::incognitoEnabled, value -> {
                            store.policy(ScriptStore.INCOGNITO_ENABLED, value);
                            page.refresh.run();
                        });
                Object features = prefs.category(strings.getString(R.string.features));
                Object adRow = prefs.toggle(features,
                        strings.getString(R.string.adblock),
                        strings.getString(R.string.incognito_adblock_summary),
                        store::incognitoAdBlockSelected, value -> {
                            store.policy(ScriptStore.INCOGNITO_ADBLOCK, value);
                            page.refresh.run();
                        });
                Object scriptsRow = prefs.toggle(features,
                        strings.getString(R.string.userscripts),
                        strings.getString(R.string.incognito_scripts_summary),
                        store::incognitoScriptsSelected, value -> {
                            store.policy(ScriptStore.INCOGNITO_SCRIPTS, value);
                            page.refresh.run();
                        });
                Object downloaderRow = prefs.toggle(features,
                        strings.getString(R.string.external_downloader),
                        strings.getString(R.string.incognito_downloader_summary),
                        store::incognitoDownloaderSelected, value -> {
                            store.policy(ScriptStore.INCOGNITO_DOWNLOADER, value);
                            page.refresh.run();
                        });
                page.refresh = () -> {
                    boolean enabled = store.incognitoEnabled();
                    prefs.checked(master, enabled);
                    prefs.checked(adRow, store.incognitoAdBlockSelected());
                    prefs.checked(scriptsRow, store.incognitoScriptsSelected());
                    prefs.checked(downloaderRow, store.incognitoDownloaderSelected());
                    prefs.enabled(adRow, enabled);
                    prefs.enabled(scriptsRow, enabled);
                    prefs.enabled(downloaderRow, enabled);
                };
            }
            case "chrome_settings", "downloader_settings" -> ChromeSettingsPage.build(this, page, prefs, downloaders);
            case "site_controls_settings" -> ChromeSettingsPage.buildSiteControls(store, page, prefs);
            case "search_engine_settings" -> ChromeSettingsPage.buildSearchEngineSettings(this, page, prefs);
            case BottomBarSettingsPage.TOOLBAR_ROUTE -> BottomBarSettingsPage.buildToolbarSettings(this, page, prefs);
            case BottomBarSettingsPage.ADDRESS_ROUTE -> BottomBarSettingsPage.buildAddressSettings(this, page, prefs);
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
        default boolean inMenu() { return false; }
        default void summary(String text) { }
        default void badge(String numeral, String summary) { summary(summary); }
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
            boolean ok = CdpClient.reloadTab(targetId);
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

    CompoundButton panelSwitch(LinearLayout parent, String label, boolean checked) {
        CompoundButton toggle = material.toggle(parent.getContext());
        toggle.setChecked(checked); toggle.setMinHeight(dp(parent.getContext(), 48));
        toggle.setContentDescription(label); toggle.setTooltipText(label);
        parent.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
        return toggle;
    }

    void panelSwitch(LinearLayout parent, String label, boolean checked, java.util.function.Consumer<Boolean> change) {
        panelSwitch(parent, label, checked).setOnCheckedChangeListener(
                (view, enabled) -> attempt(parent.getContext(), () -> change.accept(enabled)));
    }

    CompoundButton compactPanelSwitch(LinearLayout parent, String label, boolean checked) {
        CompoundButton toggle = material.compactToggle(parent.getContext());
        toggle.setChecked(checked); toggle.setMinHeight(dp(parent.getContext(), 48));
        toggle.setContentDescription(label); toggle.setTooltipText(label);
        parent.addView(toggle, new LinearLayout.LayoutParams(-2, -2));
        return toggle;
    }

    void compactPanelSwitch(LinearLayout parent, String label, boolean checked, java.util.function.Consumer<Boolean> change) {
        compactPanelSwitch(parent, label, checked).setOnCheckedChangeListener(
                (view, enabled) -> attempt(parent.getContext(), () -> change.accept(enabled)));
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

    boolean export(Activity activity, String text, String name, String mime) {
        return transfers.export(activity, text, name, mime);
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
