package io.github.chromix.ui;

import io.github.chromix.script.ChromeFlag;
import io.github.chromix.bridge.BrowserBridgeClient;
import io.github.chromix.bridge.BrowserBridgeExecutor;
import io.github.chromix.R;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;
import io.github.chromix.script.ScriptStore;

final class ChromeSettingsPage {
    private ChromeSettingsPage() {}

    static void build(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs,
            ExternalDownloaderController downloaders) {
        var activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        ScriptStore store = ui.store;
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
                strings.getString(R.string.manual_ntp_shortcuts_only_summary),
                () -> store.chrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY), value -> {
                    store.setChrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY, value);
                    NtpShortcutsPolicy.sync(store);
                });
        Object grid = prefs.toggle(startup, strings.getString(R.string.ntp_grid),
                strings.getString(R.string.ntp_grid_summary), () -> store.chrome(ChromeFlag.NTP_GRID),
                value -> store.setChrome(ChromeFlag.NTP_GRID, value));
        Object entries = prefs.category(strings.getString(R.string.shortcuts));
        Object pageInfoEntry = prefs.toggle(entries, strings.getString(R.string.site_controls),
                ChromePageInfoHooks.isActive()
                        ? strings.getString(R.string.site_controls_summary)
                        : strings.getString(R.string.site_controls_unavailable),
                () -> store.chrome(ChromeFlag.PAGE_INFO_ENTRY), value -> {
                    store.setChrome(ChromeFlag.PAGE_INFO_ENTRY, value);
                    page.refresh.run();
                });
        Object appMenuEntry = prefs.toggle(entries, strings.getString(R.string.menu_entry),
                strings.getString(R.string.menu_summary),
                () -> store.chrome(ChromeFlag.APP_MENU_ENTRY), value -> {
                    store.setChrome(ChromeFlag.APP_MENU_ENTRY, value);
                    page.refresh.run();
                });
        Object omnibox = prefs.category(strings.getString(R.string.omnibox));
        if (ui.omniboxHistoryAvailable) {
            prefs.toggle(omnibox, strings.getString(R.string.hide_history), strings.getString(R.string.hide_history_summary),
                    () -> store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY),
                    value -> store.setChrome(ChromeFlag.HIDE_SEARCH_HISTORY, value));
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
        Object browserBridge = prefs.toggle(network, strings.getString(R.string.browser_bridge),
                strings.getString(R.string.browser_bridge_summary),
                () -> store.chrome(ChromeFlag.BROWSER_BRIDGE), value -> {
                    store.setChrome(ChromeFlag.BROWSER_BRIDGE, value);
                    if (value) BrowserBridgeClient.start(activity, new BrowserBridgeExecutor()); else BrowserBridgeClient.stop();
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
            prefs.checked(pageInfoEntry, store.chrome(ChromeFlag.PAGE_INFO_ENTRY));
            prefs.checked(appMenuEntry, store.chrome(ChromeFlag.APP_MENU_ENTRY));
            choice.refresh();
            boolean webRtcBlocked = store.webRtcBlocked();
            prefs.checked(webRtc, webRtcBlocked);
            prefs.summary(webRtc, strings.getString(ChromeNetworkPolicy.summaryResource(true, webRtcBlocked)));
            boolean quicDisabled = store.quicDisabled();
            prefs.checked(quic, quicDisabled);
            prefs.summary(quic, strings.getString(ChromeNetworkPolicy.summaryResource(false, quicDisabled)));
            prefs.checked(browserBridge, store.chrome(ChromeFlag.BROWSER_BRIDGE));
        };
    }

}
