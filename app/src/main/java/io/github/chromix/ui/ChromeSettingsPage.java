package io.github.chromix.ui;

import io.github.chromix.R;
import io.github.chromix.host.ChromeNetworkPolicy;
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
                () -> store.optedIn(ScriptStore.STARTUP_NEW_TAB),
                value -> {
                    store.policy(ScriptStore.STARTUP_NEW_TAB, value);
                    page.refresh.run();
                });
        Object homepage = prefs.row(startup, strings.getString(R.string.startup_homepage),
                homepageSummary(activity, store), () -> editHomepage(ui, page));
        prefs.choiceVisible(homepage, store.optedIn(ScriptStore.STARTUP_NEW_TAB));
        Object keepStartupTabs = prefs.toggle(startup, strings.getString(R.string.keep_startup_tabs),
                strings.getString(R.string.keep_startup_tabs_summary),
                () -> store.optedIn(ScriptStore.KEEP_STARTUP_TABS),
                value -> store.policy(ScriptStore.KEEP_STARTUP_TABS, value));
        prefs.choiceVisible(keepStartupTabs, store.optedIn(ScriptStore.STARTUP_NEW_TAB));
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
        if (ui.omniboxHistoryAvailable) {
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
            boolean startupEnabled = store.optedIn(ScriptStore.STARTUP_NEW_TAB);
            prefs.checked(startupNewTab, startupEnabled);
            prefs.choiceVisible(homepage, startupEnabled);
            prefs.summary(homepage, homepageSummary(activity, store));
            prefs.checked(keepStartupTabs, store.optedIn(ScriptStore.KEEP_STARTUP_TABS));
            prefs.choiceVisible(keepStartupTabs, startupEnabled);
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

    private static String homepageSummary(android.app.Activity activity, ScriptStore store) {
        String url = store.startupHomepage();
        return url.isEmpty() ? ModuleStrings.forHost(activity).getString(R.string.startup_homepage_default)
                : java.net.URI.create(url).getHost();
    }

    private static void editHomepage(NativeScriptUi ui, ChromeSettingsPages.Page page) {
        var activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        var dialog = new android.app.Dialog(activity);
        var content = NativeUi.dialogContainer(activity);
        content.addView(NativeUi.dialogTitle(activity, strings.getString(R.string.startup_homepage), false));
        var field = ui.material.outlinedField(activity, strings.getString(R.string.startup_homepage_url),
                "https://example.com", strings.getString(R.string.startup_homepage_hint), true, null, null);
        field.input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        field.input.setSingleLine(true);
        field.input.setText(ui.store.startupHomepage());
        content.addView(field.root);
        var actions = NativeUi.dialogActions(activity, false);
        var cancel = ui.material.textButton(activity);
        cancel.setText(strings.getString(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        var save = ui.material.button(activity, true);
        save.setText(strings.getString(R.string.save));
        save.setOnClickListener(v -> {
            try { ui.store.setStartupHomepage(field.input.getText().toString()); }
            catch (IllegalArgumentException invalid) {
                field.setError(strings.getString(R.string.startup_homepage_invalid));
                return;
            }
            dialog.dismiss();
            page.refresh.run();
        });
        actions.addView(cancel);
        actions.addView(save);
        content.addView(actions);
        NativeUi.presentDialog(activity, dialog, content, 480);
    }
}
