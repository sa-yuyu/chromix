package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.widget.Button;
import android.widget.LinearLayout;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.R;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.script.ScriptStore;

final class ChromeSettingsPage {
    private ChromeSettingsPage() {}

    static void build(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs,
            ExternalDownloaderController downloaders) {
        var activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        ScriptStore store = ui.store;
        SearchEnginePolicy.finalizePendingResetIfNeeded();
        Object startup = prefs.category(strings.getString(R.string.startup_group));
        Object startupNewTab = prefs.toggle(startup, strings.getString(R.string.startup_new_tab),
                strings.getString(R.string.startup_new_tab_summary),
                () -> store.chrome(ChromeFlag.STARTUP_NEW_TAB),
                value -> {
                    store.setChrome(ChromeFlag.STARTUP_NEW_TAB, value);
                    page.refresh.run();
                });
        Object keepStartupTabs = prefs.toggle(startup, strings.getString(R.string.keep_startup_tabs),
                strings.getString(R.string.keep_startup_tabs_summary),
                () -> store.chrome(ChromeFlag.KEEP_STARTUP_TABS),
                value -> store.setChrome(ChromeFlag.KEEP_STARTUP_TABS, value));
        prefs.choiceVisible(keepStartupTabs, store.chrome(ChromeFlag.STARTUP_NEW_TAB));
        Object plusHomepage = prefs.toggle(startup, strings.getString(R.string.plus_homepage),
                strings.getString(R.string.plus_homepage_summary),
                () -> store.chrome(ChromeFlag.PLUS_HOMEPAGE), value -> {
                    store.setChrome(ChromeFlag.PLUS_HOMEPAGE, value);
                    PlusHomepage.sync(store);
                });
        Object manualShortcuts = prefs.toggle(startup, strings.getString(R.string.manual_ntp_shortcuts_only),
                "",
                () -> store.chrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY), value -> {
                    store.setChrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY, value);
                    NtpShortcutsPolicy.sync(store);
                });
        Object grid = prefs.toggle(startup, strings.getString(R.string.ntp_grid),
                strings.getString(R.string.restart_chrome_to_apply), () -> store.chrome(ChromeFlag.NTP_GRID),
                value -> store.setChrome(ChromeFlag.NTP_GRID, value));
        Object entries = prefs.category(strings.getString(R.string.shortcuts));
        Object qrScan = prefs.toggle(entries, strings.getString(R.string.qr_replace),
                strings.getString(R.string.qr_summary), () -> store.chrome(ChromeFlag.QR_SCAN),
                value -> store.setChrome(ChromeFlag.QR_SCAN, value));
        prefs.linkWithArrow(entries, strings.getString(R.string.site_controls), "site_controls_settings");
        boolean siteControlsAvailable = ChromePageInfoHooks.isActive();
        Object appMenuEntry = prefs.toggle(entries, strings.getString(R.string.menu_entry),
                siteControlsAvailable ? strings.getString(R.string.menu_summary) : "",
                () -> store.chrome(ChromeFlag.APP_MENU_ENTRY), value -> {
                    store.setChrome(ChromeFlag.APP_MENU_ENTRY, value);
                    page.refresh.run();
                });
        Object bottomToolbar = BottomBarSettingsPage.entry(ui, page, prefs, entries, false);
        Object bottomAddress = BottomBarSettingsPage.entry(ui, page, prefs, entries, true);
        Object omnibox = prefs.category(strings.getString(R.string.omnibox));
        if (ui.omniboxHistoryAvailable) {
            prefs.toggle(omnibox, strings.getString(R.string.hide_history), strings.getString(R.string.hide_history_summary),
                    () -> store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY),
                    value -> store.setChrome(ChromeFlag.HIDE_SEARCH_HISTORY, value));
        } else {
            prefs.row(omnibox, strings.getString(R.string.hide_history), strings.getString(R.string.unavailable), null);
        }
        Object customEngines = prefs.linkToggle(omnibox,
                strings.getString(R.string.custom_search_engines),
                "",
                () -> ui.pages.open(activity, "search_engine_settings"),
                () -> store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES),
                value -> {
                    store.setChrome(ChromeFlag.CUSTOM_SEARCH_ENGINES, value);
                    ChromeSearchEngineHooks.refreshActiveStatusIcons();
                    page.refresh.run();
                });
        Object downloads = prefs.category(strings.getString(R.string.downloads));
        ExternalDownloaderController.Choice choice = downloaders.new Choice(page, prefs, downloads);
        Object network = prefs.category(strings.getString(R.string.network));
        Object webRtc = prefs.toggle(network, strings.getString(R.string.disable_webrtc), "",
                store::webRtcBlocked, value -> {
                    store.setWebRtcBlocked(value);
                    ChromeNetworkPolicy.sync(store);
                    if (value && ChromeNetworkPolicy.webRtcState() != ChromeNetworkPolicy.State.UNAVAILABLE) {
                        ui.toast(activity, strings.getString(R.string.policy_notice));
                    }
                    page.refresh.run();
                });
        Object quic = prefs.toggle(network, strings.getString(R.string.disable_quic), "",
                store::quicDisabled, value -> {
                    store.setQuicDisabled(value);
                    ChromeNetworkPolicy.sync(store);
                    if (value && ChromeNetworkPolicy.quicState() != ChromeNetworkPolicy.State.UNAVAILABLE) {
                        ui.toast(activity, strings.getString(R.string.policy_notice));
                    }
                    page.refresh.run();
                });
        page.refresh = () -> {
            boolean startupEnabled = store.chrome(ChromeFlag.STARTUP_NEW_TAB);
            prefs.checked(startupNewTab, startupEnabled);
            prefs.checked(keepStartupTabs, store.chrome(ChromeFlag.KEEP_STARTUP_TABS));
            prefs.checked(plusHomepage, store.chrome(ChromeFlag.PLUS_HOMEPAGE));
            prefs.checked(grid, store.chrome(ChromeFlag.NTP_GRID));
            prefs.checked(manualShortcuts, store.chrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY));
            prefs.choiceVisible(keepStartupTabs, startupEnabled);
            prefs.checked(qrScan, store.chrome(ChromeFlag.QR_SCAN));
            prefs.checked(appMenuEntry, store.chrome(ChromeFlag.APP_MENU_ENTRY));
            boolean bottomOn = store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);
            boolean addressOn = store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM);
            prefs.summary(bottomToolbar, BottomBarSettingsPage.toolbarSummary(activity, bottomOn));
            prefs.checked(bottomToolbar, bottomOn);
            prefs.checked(bottomAddress, addressOn);
            boolean customOn = store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES);
            prefs.checked(customEngines, customOn);
            prefs.summary(customEngines, customSearchEnginesSummary(strings::getString,
                    customOn, SearchEnginePolicy.isActive()));
            choice.refresh();
            boolean webRtcBlocked = store.webRtcBlocked();
            prefs.checked(webRtc, webRtcBlocked);
            prefs.summary(webRtc, strings.getString(ChromeNetworkPolicy.summaryResource(true, webRtcBlocked)));
            boolean quicDisabled = store.quicDisabled();
            prefs.checked(quic, quicDisabled);
            prefs.summary(quic, strings.getString(ChromeNetworkPolicy.summaryResource(false, quicDisabled)));
        };
    }

    static String customSearchEnginesSummary(java.util.function.IntFunction<String> labeler,
            boolean enabled, boolean active) {
        return enabled && !active ? labeler.apply(R.string.restart_chrome_to_apply) : "";
    }

    static void buildSiteControls(ScriptStore store, ChromeSettingsPages.Page page, NativePreferences prefs) {
        var strings = ModuleStrings.forHost(page.activity);
        Object display = prefs.category(strings.getString(R.string.site_controls_display));
        prefs.toggle(display, strings.getString(R.string.keep_site_controls),
                strings.getString(R.string.restart_chrome_to_apply),
                () -> store.chrome(ChromeFlag.KEEP_SITE_CONTROLS),
                value -> store.setChrome(ChromeFlag.KEEP_SITE_CONTROLS, value));
        prefs.toggle(display, strings.getString(R.string.site_controls_entry),
                ChromePageInfoHooks.isActive() ? "" : strings.getString(R.string.site_controls_unavailable),
                () -> store.chrome(ChromeFlag.PAGE_INFO_ENTRY),
                value -> store.setChrome(ChromeFlag.PAGE_INFO_ENTRY, value));
        Object hidden = prefs.category(strings.getString(R.string.site_controls_hidden));
        prefs.toggle(hidden, strings.getString(R.string.site_controls_about), "",
                () -> store.chrome(ChromeFlag.HIDE_SITE_ABOUT),
                value -> store.setChrome(ChromeFlag.HIDE_SITE_ABOUT, value));
        prefs.toggle(hidden, strings.getString(R.string.site_controls_history), "",
                () -> store.chrome(ChromeFlag.HIDE_SITE_HISTORY),
                value -> store.setChrome(ChromeFlag.HIDE_SITE_HISTORY, value));
    }

    static void buildSearchEngineSettings(NativeScriptUi ui, ChromeSettingsPages.Page page,
            NativePreferences prefs) {
        var activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        ScriptStore store = ui.store;
        SearchEnginePolicy.finalizePendingResetIfNeeded();
        Object customEngines = prefs.toggle(prefs.screen,
                strings.getString(R.string.custom_search_engines),
                strings.getString(R.string.restart_chrome_to_apply),
                () -> store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES),
                value -> {
                    store.setChrome(ChromeFlag.CUSTOM_SEARCH_ENGINES, value);
                    ChromeSearchEngineHooks.refreshActiveStatusIcons();
                    page.refresh.run();
                });
        Object features = prefs.category(strings.getString(R.string.features));
        Object manageEngines = prefs.row(features, strings.getString(R.string.manage_search_engines), "",
                () -> {
                    if (!store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES) || !SearchEnginePolicy.isActive()) return;
                    if (!SearchEnginePolicy.openSettings(activity)) {
                        ui.toast(activity, strings.getString(R.string.unavailable));
                    }
                });
        Object resetEngines = prefs.row(features, strings.getString(R.string.reset_default_search_engine), "",
                () -> {
                    if (!store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES) || !SearchEnginePolicy.isActive()) return;
                    confirmResetDefaultSearchEngine(ui, activity, page.refresh);
                });
        Object engineBar = prefs.toggle(features, strings.getString(R.string.omnibox_engine_bar),
                "",
                () -> store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR),
                value -> {
                    store.setChrome(ChromeFlag.OMNIBOX_ENGINE_BAR, value);
                    if (value && SearchEnginePolicy.isActive() && !ChromeSearchEngineHooks.isInstalled()) {
                        ChromeSearchEngineHooks.install(ui);
                    }
                    ChromeSearchEngineHooks.refreshActiveStatusIcons();
                    page.refresh.run();
                });
        Object engineDirect = prefs.toggle(features, strings.getString(R.string.omnibox_engine_direct_search),
                "",
                () -> store.chrome(ChromeFlag.OMNIBOX_ENGINE_DIRECT_SEARCH),
                value -> store.setChrome(ChromeFlag.OMNIBOX_ENGINE_DIRECT_SEARCH, value));
        page.refresh = () -> {
            boolean customOn = store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES);
            boolean active = SearchEnginePolicy.isActive();
            boolean barOn = store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR);
            boolean canManage = customOn && active && SearchEnginePolicy.canOpenSettings();
            boolean canReset = customOn && active && SearchEnginePolicy.canResetDefault();
            prefs.checked(customEngines, customOn);
            prefs.enabled(manageEngines, canManage);
            prefs.enabled(resetEngines, canReset);
            prefs.summary(resetEngines, store.pendingSearchEngineReset()
                    ? strings.getString(R.string.reset_default_search_engine_pending_summary) : "");
            prefs.checked(engineBar, barOn);
            prefs.enabled(engineBar, customOn);
            prefs.checked(engineDirect, store.chrome(ChromeFlag.OMNIBOX_ENGINE_DIRECT_SEARCH));
            prefs.enabled(engineDirect, customOn && barOn);
        };
    }

    private static void confirmResetDefaultSearchEngine(NativeScriptUi ui, Activity activity, Runnable refresh) {
        var strings = ModuleStrings.forHost(activity);
        Dialog dialog = ui.dialog(activity, strings.getString(R.string.reset_default_search_engine), false);
        Context ctx = dialog.getContext();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx, strings.getString(R.string.reset_default_search_engine), false),
                new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(-1, -2);
        bodyLp.topMargin = NativeUi.dp(ctx, 12);
        box.addView(NativeUi.dialogBody(ctx, strings.getString(R.string.reset_default_search_engine_confirm), false),
                bodyLp);
        LinearLayout actions = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = NativeUi.dp(ctx, 20);
        Button cancel = ui.material.tonalButton(ctx);
        cancel.setText(strings.getString(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        Button confirm = ui.material.dangerButton(ctx);
        confirm.setText(strings.getString(R.string.reset_default_search_engine_action));
        confirm.setOnClickListener(v -> {
            dialog.dismiss();
            SearchEnginePolicy.resetDefaultSearchEnginesWhenLoaded(ui.store, result -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (result.managed()) {
                    ui.toast(activity, strings.getString(R.string.search_engine_managed_hint));
                } else if (result.unavailable() || result.defaultName().isEmpty()) {
                    ui.toast(activity, strings.getString(R.string.reset_default_search_engine_failed));
                } else if (result.removed() > 0) {
                    ui.toast(activity, strings.getString(R.string.reset_default_search_engine_done_cleared,
                            result.defaultName(), result.removed()));
                    ChromeSearchEngineHooks.refreshActiveStatusIcons();
                    if (refresh != null) refresh.run();
                } else {
                    ui.toast(activity, strings.getString(R.string.reset_default_search_engine_done,
                            result.defaultName()));
                    ChromeSearchEngineHooks.refreshActiveStatusIcons();
                    if (refresh != null) refresh.run();
                }
            });
        });
        actions.addView(cancel);
        actions.addView(confirm);
        box.addView(actions, actionsLp);
        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_COMPACT);
    }

}
