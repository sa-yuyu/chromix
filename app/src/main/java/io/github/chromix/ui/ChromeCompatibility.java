// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import io.github.chromix.R;
import io.github.chromix.adblock.AdBlockHookStatus;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.ChromeMessagePort;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HookStatus.Health;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.script.ScriptStore;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** A read-only snapshot shared by the module settings and hook diagnostics. */
record ChromeCompatibility(Status status, List<HookStatus.Entry> hooks, List<AdBlockHookStatus.Entry> ads,
                           Health bridge, List<Capability> capabilities) {
    enum Status {
        FULL(R.string.compatibility_full), PARTIAL(R.string.compatibility_partial),
        NONE(R.string.compatibility_none), UNKNOWN(R.string.compatibility_unknown);

        final int label;
        Status(int label) { this.label = label; }
    }

    record Capability(int title, int summary, Health health, String bucket) {}

    static String version(Context context) {
        try {
            String name = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            if (name != null && !name.isEmpty()) return name;
        } catch (android.content.pm.PackageManager.NameNotFoundException | RuntimeException unavailable) {
            // The rest of the diagnostics are still useful without a version string.
        }
        return ModuleStrings.string(context, R.string.unknown);
    }

    static ChromeCompatibility inspect(NativeScriptUi ui) {
        HookStatus.check();
        ScriptStore store = ui.store;
        boolean scripts = store.allowed("global");
        boolean filter = ui.adblock.enabled();
        boolean ready = ChromeHostResolver.ready();
        List<HookStatus.Entry> hooks = new ArrayList<>();
        for (var entry : HookStatus.all()) {
            if (visible(entry, scripts, filter, store::chrome)) hooks.add(entry);
        }
        var ads = ui.adblock.hookStatus();
        Health nativeHealth = HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.bridgeState(), NativeDevToolsBridge.degradeReason());
        Health bridge = scripts || filter ? nativeHealth : Health.OFF;
        boolean nativeReady = nativeHealth != Health.PENDING;
        List<Capability> capabilities = new ArrayList<>();
        addNativeCapabilities(capabilities, bridge, filter, NativeDevToolsBridge.serviceStatus(),
                filter && bridge == Health.OK ? NativeDevToolsBridge.status() : "");
        if (scripts && ready) {
            capabilities.add(port(true, ChromeMessagePort.available(true)));
            if (nativeReady) capabilities.add(port(false, ChromeMessagePort.available(false)));
            if (!ChromeHostResolver.has("replace_warmup_entry"))
                capabilities.add(new Capability(R.string.hook_startup_tab_load, R.string.warm_entry_fallback, Health.DEGRADED, "core"));
        }
        if (nativeReady && (scripts || filter) && !NativeDevToolsBridge.restoreAvailable())
            capabilities.add(new Capability(R.string.hook_startup_tab_restore, R.string.native_restore_fallback, Health.DEGRADED, "core"));
        if (nativeReady && store.chrome(ChromeFlag.CONFIRM_DOWNLOAD) && !NativeDevToolsBridge.downloadInstalled())
            capabilities.add(new Capability(R.string.confirm_before_download, R.string.native_download_fallback, Health.DEGRADED, "chrome"));
        if (store.webRtcBlocked() && ChromeNetworkPolicy.webRtcState() == ChromeNetworkPolicy.State.UNAVAILABLE)
            capabilities.add(new Capability(R.string.disable_webrtc, R.string.unavailable, Health.ERROR, "chrome"));
        if (store.quicDisabled() && ChromeNetworkPolicy.quicState() == ChromeNetworkPolicy.State.UNAVAILABLE)
            capabilities.add(new Capability(R.string.disable_quic, R.string.unavailable, Health.ERROR, "chrome"));
        return new ChromeCompatibility(classify(ready, hooks, ads, bridge, capabilities), hooks, ads, bridge, capabilities);
    }

    static Capability port(boolean main, boolean available) {
        return new Capability(main ? R.string.port_main : R.string.port_child,
                available ? R.string.port_available : R.string.port_fallback, available ? Health.OK : Health.DEGRADED, "core");
    }

    static void addNativeCapabilities(List<Capability> capabilities, Health bridge, boolean filter,
                                      String service, String nativeStatus) {
        if (bridge == Health.OFF) return;
        if (bridge == Health.PENDING) {
            capabilities.add(new Capability(R.string.native_service_callback, R.string.preparing, Health.PENDING, "core"));
            if (filter) capabilities.add(new Capability(R.string.ad_page_restore, R.string.preparing, Health.PENDING, "adblock"));
            return;
        }
        // The service hook installs independently of subframe inheritance.
        boolean installed = "installed_dynamic".equals(service) || "installed_cached".equals(service);
        int summary = installed ? R.string.native_service_installed
                : "disabled".equals(service) ? R.string.native_service_restart : R.string.native_service_fallback;
        capabilities.add(new Capability(R.string.native_service_callback, summary, installed ? Health.OK : Health.DEGRADED, "core"));
        if (filter) {
            // A root may legitimately have no scriptlets. Per-session counters do not measure availability.
            boolean ready = bridge == Health.OK && (" " + nativeStatus + " ").contains(" pageRestore=ready ");
            capabilities.add(new Capability(R.string.ad_page_restore,
                    ready ? R.string.ad_page_restore_ready : R.string.ad_page_restore_fallback,
                    ready ? Health.OK : Health.DEGRADED, "adblock"));
        }
    }

    static boolean visible(HookStatus.Entry entry, boolean scripts, boolean filter,
                           Predicate<ChromeFlag> on) {
        if (!enabled(entry.id, entry.group, scripts, filter, on)) return false;
        return entry.health != Health.OFF
                || (!"startup_frame".equals(entry.id) && !"startup_first_draw".equals(entry.id));
    }

    static boolean enabled(String id, HookStatus.Group group, boolean scripts, boolean filter,
                           Predicate<ChromeFlag> on) {
        return switch (group) {
            case STARTUP -> switch (id) {
                case "webrtc_profile" -> on.test(ChromeFlag.DISABLE_WEB_RTC) || on.test(ChromeFlag.DISABLE_QUIC);
                case "startup_new_tab" -> on.test(ChromeFlag.STARTUP_NEW_TAB);
                case "startup_view" -> scripts || filter || on.test(ChromeFlag.STARTUP_NEW_TAB);
                default -> true;
            };
            case PAGE -> switch (id) {
                case "script_port", "script_visibility" -> scripts;
                default -> scripts || filter;
            };
            case NTP -> switch (id) {
                case "plus_homepage" -> on.test(ChromeFlag.PLUS_HOMEPAGE);
                case "ntp_grid", "ntp_limit" -> on.test(ChromeFlag.NTP_GRID);
                case "manual_ntp_shortcuts_only" -> on.test(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY);
                default -> false;
            };
            case OMNIBOX -> switch (id) {
                case "omnibox_site_search_native", "omnibox_site_search_flag", "omnibox_site_search_add" ->
                        on.test(ChromeFlag.CUSTOM_SEARCH_ENGINES);
                case "omnibox_engine_bar", "omnibox_engine_enter" ->
                        on.test(ChromeFlag.CUSTOM_SEARCH_ENGINES) && on.test(ChromeFlag.OMNIBOX_ENGINE_BAR);
                default -> on.test(ChromeFlag.HIDE_SEARCH_HISTORY);
            };
            case MENU -> on.test(ChromeFlag.APP_MENU_ENTRY)
                    || (on.test(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM) && on.test(ChromeFlag.BOTTOM_TOOLBAR_MENU))
                    || (on.test(ChromeFlag.BOTTOM_ADDRESS_CUSTOM) && on.test(ChromeFlag.BOTTOM_ADDRESS_MENU))
                    || ("menu_click".equals(id) && on.test(ChromeFlag.DOWNLOADER_ENABLED));
            case BOTTOM_BAR -> switch (id) {
                case "bottom_bar_activation" -> true;
                case "bottom_bar_top_hide" -> on.test(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM)
                        && (on.test(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK)
                        || on.test(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU));
                case "bottom_address_content", "bottom_address_ntp", "bottom_address_inset" -> on.test(ChromeFlag.BOTTOM_ADDRESS_CUSTOM);
                case "bottom_address_tabs", "bottom_address_swipe", "bottom_address_animation" ->
                        on.test(ChromeFlag.BOTTOM_ADDRESS_CUSTOM) && on.test(ChromeFlag.BOTTOM_ADDRESS_TABS);
                case "bottom_address_input" ->
                        on.test(ChromeFlag.BOTTOM_ADDRESS_CUSTOM) && on.test(ChromeFlag.BOTTOM_ADDRESS_INPUT);
                case "bottom_address_menu" ->
                        on.test(ChromeFlag.BOTTOM_ADDRESS_CUSTOM) && on.test(ChromeFlag.BOTTOM_ADDRESS_MENU);
                default -> on.test(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);
            };
            case PAGE_INFO -> "site_controls".equals(id) ? on.test(ChromeFlag.KEEP_SITE_CONTROLS)
                    : on.test(ChromeFlag.PAGE_INFO_ENTRY) || on.test(ChromeFlag.HIDE_SITE_ABOUT)
                            || on.test(ChromeFlag.HIDE_SITE_HISTORY);
            case DOWNLOAD -> on.test(ChromeFlag.DOWNLOADER_ENABLED) || on.test(ChromeFlag.CONFIRM_DOWNLOAD);
            case INSTALL -> scripts;
            case SYSTEM, SETTINGS -> true;
        };
    }

    static Status classify(boolean ready, List<HookStatus.Entry> hooks, List<AdBlockHookStatus.Entry> ads,
                           Health bridge, List<Capability> capabilities) {
        boolean checked = false;
        boolean partial = impaired(bridge);
        for (var hook : hooks) {
            // Navigation tracking installs independently of the DOM and page callbacks.
            boolean core = switch (hook.id) {
                case "attach", "loader", "settings_main", "settings_view",
                        "document_dom", "document_page" -> true;
                default -> false;
            };
            if (core && hook.health == Health.ERROR) return Status.NONE;
            if (core && (hook.health == Health.OK || hook.checked)) checked = true;
            partial |= impaired(hook.health);
        }
        if (!ready) return Status.UNKNOWN;
        if (partial || ads.stream().anyMatch(ad -> impaired(ad.health()))
                || capabilities.stream().anyMatch(capability -> impaired(capability.health()))) return Status.PARTIAL;
        // An installed, checked entry may wait indefinitely for a user action.
        return checked && bridge != Health.PENDING ? Status.FULL : Status.UNKNOWN;
    }

    private static boolean impaired(Health health) {
        return health == Health.DEGRADED || health == Health.ERROR;
    }
}
