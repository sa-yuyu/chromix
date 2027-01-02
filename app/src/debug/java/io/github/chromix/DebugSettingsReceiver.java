package io.github.chromix;

import io.github.chromix.script.ChromeFlag;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.adblock.AdBlockHookStatus;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.adblock.DebugFilterRules;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.ui.HookStatusPage;
import java.util.List;
import org.json.JSONArray;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Debug-only ADB interface for the running browser process. */
final class DebugSettingsReceiver extends BroadcastReceiver {
    private static final List<String> KEYS = List.of("adblock.enabled", "userscripts.enabled",
            "chrome.appMenuEntry", "chrome.pageInfoEntry", "chrome.hideSiteAbout", "chrome.hideSiteHistory",
            "chrome.externalDownloaderEnabled", "chrome.hideSearchHistory", "chrome.customSearchEngines", "chrome.omniboxEngineBar",
            "chrome.omniboxEngineDirectSearch", "chrome.startupNewTab", "chrome.keepStartupTabs", "chrome.plusHomepage",
            "chrome.qrScan", "chrome.ntpGrid", "chrome.manualNtpShortcutsOnly", "chrome.confirmDownload",
            "chrome.disableWebRtc", "chrome.disableQuic",
            "chrome.bottomAddressCustom", "chrome.bottomAddressInput", "chrome.bottomAddressTabs", "chrome.bottomAddressMenu",
            "chrome.bottomToolbarCustom", "chrome.bottomToolbarTabs", "chrome.bottomToolbarMenu",
            "chrome.bottomToolbarHideTopBack", "chrome.bottomToolbarHideTopMenu");
    private static final String ACTION = "io.github.chromix.DEBUG_SETTINGS";
    private final String instance = UUID.randomUUID().toString();
    private final Context context;
    private final AdBlockService service;
    private final ScriptStore store;
    private final ExecutorService io = Executors.newSingleThreadExecutor(ReloadWorkers.named("Chromix-debug-settings"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private boolean busy;

    DebugSettingsReceiver(Context context, AdBlockService service, ScriptStore store) {
        this.context = context;
        this.service = service;
        this.store = store;
        IntentFilter filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(this, filter, Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED);
        } else {
            registerBeforeAndroid13(filter);
        }
    }

    // Before API 33 a cross-app runtime receiver uses the sender permission alone.
    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerBeforeAndroid13(IntentFilter filter) {
        context.registerReceiver(this, filter, Manifest.permission.DUMP, null);
    }

    @Override public void onReceive(Context sender, Intent intent) {
        if (!BuildConfig.DEBUG || !ACTION.equals(intent.getAction()) || !isOrderedBroadcast()) return;
        try {
            String op = intent.getStringExtra("op");
            String key = intent.getStringExtra("key");
            if (BuildConfig.DEBUG && "filter_fixture".equals(op)) {
                DebugFilterRules.start(key);
                service.reload(false);
                setResult(Activity.RESULT_OK, service.debugStatus().put("instance", instance)
                        .put("generation", service.configVersion()).toString(), null);
                return;
            }
            if ("list".equals(op)) {
                setResult(Activity.RESULT_OK, new JSONObject().put("instance", instance)
                        .put("keys", new JSONArray(KEYS)).toString(), null);
                return;
            }
            if ("status".equals(op) && "adblock.status".equals(key)) {
                setResult(Activity.RESULT_OK, service.debugStatus().put("instance", instance).toString(), null);
                return;
            }
            if ("status".equals(op) && "site_search.status".equals(key)) {
                Object flag = ChromeHostResolver.requireField("site_search_flag_field").get(null);
                String name = (String) ChromeHostResolver.require("site_search_flag_key").invoke(flag);
                var values = (java.util.Map<?, ?>) ChromeHostResolver.requireField("site_search_flag_cache").get(null);
                JSONObject result = new JSONObject();
                synchronized (values) {
                    result.put("cached", String.valueOf(values.get(name)));
                }
                result.put("enabled", ChromeHostResolver.require("site_search_flag_enabled").invoke(flag));
                result.put("active", SearchEnginePolicy.isActive());
                result.put("safe", String.valueOf(context.getSharedPreferences(
                        "org.chromium.chrome.browser.flags.SafeModeValues", 0).getAll().get(name)));
                result.put("normal", String.valueOf(context.getSharedPreferences(
                        context.getPackageName() + "_preferences", 0).getAll().get(name)));
                setResult(Activity.RESULT_OK, result.toString(), null);
                return;
            }
            if ("status".equals(op) && "hooks.status".equals(key)) {
                HookStatus.check();
                JSONObject reply = buildHooksStatus(
                        HookStatus.summary(),
                        NativeDevToolsBridge.bridgeState(),
                        NativeDevToolsBridge.isActive(),
                        NativeDevToolsBridge.degradeReason(),
                        NativeDevToolsBridge.status(),
                        NativeDevToolsBridge.restoreStatus(),
                        NativeDevToolsBridge.downloadStatus(),
                        ChromeNetworkPolicy.webRtcState(),
                        ChromeNetworkPolicy.webRtcApplied(),
                        ChromeNetworkPolicy.quicState(),
                        ChromeNetworkPolicy.quicApplied(),
                        ChromeNetworkPolicy.quicDisabledInSession(),
                        ChromeNetworkPolicy.runtimeStatus(),
                        HookStatus.all(),
                        service.hookStatus());
                setResult(Activity.RESULT_OK, reply.put("instance", instance).toString(), null);
                return;
            }
            boolean write = "set".equals(op);
            if (key == null || !KEYS.contains(key) || (!write && !"get".equals(op)))
                throw new IllegalArgumentException("unknown command");
            Object value = intent.getExtras().get("value");
            if (write && !(value instanceof Boolean)) throw new IllegalArgumentException("expected --ez value");
            if (busy) throw new IllegalStateException("busy");
            PendingResult pending = goAsync();
            busy = true;
            io.execute(() -> {
                try {
                    boolean enabled = storedSetting(key, write ? (Boolean) value : null);
                    main.post(() -> {
                        try {
                            JSONObject result = result(key, enabled);
                            if (write && enabled != (Boolean) value) throw new IllegalStateException("configuration changed");
                            if (write && "chrome.manualNtpShortcutsOnly".equals(key)) NtpShortcutsPolicy.sync(store);
                            if (write && "adblock.enabled".equals(key)) {
                                service.reload(false);
                                if (service.debugStatus().getBoolean("enabled") != enabled)
                                    throw new IllegalStateException("configuration changed");
                                result.put("generation", service.configVersion());
                            }
                            if ("chrome.disableWebRtc".equals(key) || "chrome.disableQuic".equals(key)) {
                                if (write) ChromeNetworkPolicy.sync(store);
                                boolean isQuic = "chrome.disableQuic".equals(key);
                                ChromeNetworkPolicy.State policyState = isQuic
                                        ? ChromeNetworkPolicy.quicState() : ChromeNetworkPolicy.webRtcState();
                                boolean applied = isQuic
                                        ? ChromeNetworkPolicy.quicApplied() : ChromeNetworkPolicy.webRtcApplied();
                                result.put("detail", isQuic
                                        ? ChromeNetworkPolicy.quicSummary(enabled) : ChromeNetworkPolicy.webRtcSummary(enabled));
                                result.put("policyState", policyState.name());
                                result.put("applied", applied);
                            }
                            pending.setResult(Activity.RESULT_OK, result.toString(), null);
                        } catch (Exception error) {
                            pending.setResult(Activity.RESULT_FIRST_USER, errorJson(error), null);
                        } finally { busy = false; pending.finish(); }
                    });
                } catch (Exception error) {
                    main.post(() -> {
                        busy = false;
                        pending.setResult(Activity.RESULT_FIRST_USER, errorJson(error), null);
                        pending.finish();
                    });
                }
            });
        } catch (Exception error) {
            setResult(Activity.RESULT_FIRST_USER, errorJson(error), null);
        }
    }

    static JSONObject buildHooksStatus(
            String summary,
            NativeDevToolsBridge.State bridgeState,
            boolean bridgeActive,
            NativeDevToolsBridge.DegradeReason degradeReason,
            String bridgeStatus,
            String restoreStatus,
            String downloadStatus,
            ChromeNetworkPolicy.State webRtcState,
            boolean webRtcApplied,
            ChromeNetworkPolicy.State quicState,
            boolean quicApplied,
            boolean quicDisabledInSession,
            String networkRuntimeStatus,
            List<HookStatus.Entry> hooks,
            List<AdBlockHookStatus.Entry> adblockHooks) throws org.json.JSONException {
        int[] counts = new int[7];
        NativeDevToolsBridge.State resolvedBridgeState =
                bridgeState != null ? bridgeState : NativeDevToolsBridge.State.UNINITIALIZED;
        NativeDevToolsBridge.DegradeReason resolvedReason =
                degradeReason != null ? degradeReason : NativeDevToolsBridge.DegradeReason.NONE;
        HookStatus.Health bridgeHealth = HookStatusPage.nativeBridgeHealth(resolvedBridgeState, resolvedReason);
        countHealth(counts, bridgeHealth);

        JSONObject nativeBridgeObj = new JSONObject()
                .put("state", resolvedBridgeState.name())
                .put("active", bridgeActive)
                .put("degradeReason", resolvedReason.name())
                .put("health", bridgeHealth.name())
                .put("status", singleLine(bridgeStatus, 240))
                .put("restoreStatus", singleLine(restoreStatus, 160))
                .put("downloadStatus", singleLine(downloadStatus, 160));

        ChromeNetworkPolicy.State resolvedWebRtcState =
                webRtcState != null ? webRtcState : ChromeNetworkPolicy.State.PREPARING;
        ChromeNetworkPolicy.State resolvedQuicState =
                quicState != null ? quicState : ChromeNetworkPolicy.State.PREPARING;
        JSONObject policyObj = new JSONObject()
                .put("webRtcState", resolvedWebRtcState.name())
                .put("webRtcApplied", webRtcApplied)
                .put("quicState", resolvedQuicState.name())
                .put("quicApplied", quicApplied)
                .put("quicDisabledInSession", quicDisabledInSession)
                .put("runtimeStatus", singleLine(networkRuntimeStatus, 240));

        JSONArray hooksArr = new JSONArray();
        if (hooks != null) {
            for (HookStatus.Entry entry : hooks) {
                if (entry == null) continue;
                HookStatus.Health h = entry.health != null ? entry.health : HookStatus.Health.PENDING;
                countHealth(counts, h);
                hooksArr.put(new JSONObject()
                        .put("id", entry.id)
                        .put("registered", entry.registered)
                        .put("triggered", entry.triggered)
                        .put("missingRequired", new JSONArray(entry.missingRequired))
                        .put("missingOptional", new JSONArray(entry.missingOptional))
                        .put("group", entry.group != null ? entry.group.name() : "")
                        .put("health", h.name())
                        .put("state", singleLine(entry.state, 160))
                        .put("error", singleLine(entry.error, 160)));
            }
        }

        JSONArray adHooksArr = new JSONArray();
        if (adblockHooks != null) {
            for (AdBlockHookStatus.Entry entry : adblockHooks) {
                if (entry == null) continue;
                HookStatus.Health h = entry.health() != null ? entry.health() : HookStatus.Health.PENDING;
                countHealth(counts, h);
                adHooksArr.put(new JSONObject()
                        .put("id", entry.id())
                        .put("health", h.name())
                        .put("summary", singleLine(entry.summary(), 240)));
            }
        }

        JSONObject countsObj = new JSONObject()
                .put("ok", counts[0])
                .put("pending", counts[1])
                .put("degraded", counts[2])
                .put("error", counts[3])
                .put("done", counts[4])
                .put("off", counts[5])
                .put("noRules", counts[6]);

        return new JSONObject()
                .put("summary", singleLine(summary, 240))
                .put("nativeBridge", nativeBridgeObj)
                .put("networkPolicy", policyObj)
                .put("counts", countsObj)
                .put("hooks", hooksArr)
                .put("adblockHooks", adHooksArr);
    }

    private static void countHealth(int[] counts, HookStatus.Health health) {
        if (health == null) {
            counts[1]++;
            return;
        }
        switch (health) {
            case OK -> counts[0]++;
            case PENDING -> counts[1]++;
            case DEGRADED -> counts[2]++;
            case ERROR -> counts[3]++;
            case DONE -> counts[4]++;
            case OFF -> counts[5]++;
            case NO_RULES -> counts[6]++;
        }
    }

    private static String singleLine(String text, int maxLen) {
        if (text == null || text.isEmpty()) return "";
        String cleaned = text.replace('\r', ' ').replace('\n', ' ').trim();
        if (cleaned.length() <= maxLen) return cleaned;
        return cleaned.substring(0, maxLen - 3) + "...";
    }

    private static String errorJson(Exception error) {
        return "{\"error\":" + JSONObject.quote(error.getMessage() == null ? "command failed" : error.getMessage()) + "}";
    }

    private JSONObject result(String key, boolean enabled) throws org.json.JSONException {
        return new JSONObject().put("instance", instance).put("key", key).put("enabled", enabled);
    }

    private boolean storedSetting(String key, Boolean value) throws Exception {
        return switch (key) {
            case "adblock.enabled" -> {
                if (value != null) store.updateAdBlockField("enabled", value, null, () -> true);
                yield service.config().getBoolean("enabled");
            }
            case "userscripts.enabled" -> {
                if (value != null) store.policy("global", value);
                yield store.allowed("global");
            }
            case "chrome.startupNewTab" -> {
                if (value != null) store.setChrome(ChromeFlag.STARTUP_NEW_TAB, value);
                yield store.chrome(ChromeFlag.STARTUP_NEW_TAB);
            }
            case "chrome.plusHomepage" -> {
                if (value != null) {
                    store.setChrome(ChromeFlag.PLUS_HOMEPAGE, value);
                    PlusHomepage.sync(store);
                }
                yield store.chrome(ChromeFlag.PLUS_HOMEPAGE);
            }
            case "chrome.qrScan" -> {
                if (value != null) store.setChrome(ChromeFlag.QR_SCAN, value);
                yield store.chrome(ChromeFlag.QR_SCAN);
            }
            case "chrome.ntpGrid" -> {
                if (value != null) store.setChrome(ChromeFlag.NTP_GRID, value);
                yield store.chrome(ChromeFlag.NTP_GRID);
            }
            case "chrome.manualNtpShortcutsOnly" -> {
                if (value != null) store.setChrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY, value);
                yield store.chrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY);
            }
            case "chrome.keepStartupTabs" -> {
                if (value != null) store.setChrome(ChromeFlag.KEEP_STARTUP_TABS, value);
                yield store.chrome(ChromeFlag.KEEP_STARTUP_TABS);
            }
            case "chrome.externalDownloaderEnabled" -> {
                if (value != null) store.setChrome(ChromeFlag.DOWNLOADER_ENABLED, value);
                yield store.chrome(ChromeFlag.DOWNLOADER_ENABLED);
            }
            case "chrome.appMenuEntry" -> {
                if (value != null) store.setChrome(ChromeFlag.APP_MENU_ENTRY, value);
                yield store.chrome(ChromeFlag.APP_MENU_ENTRY);
            }
            case "chrome.pageInfoEntry" -> {
                if (value != null) store.setChrome(ChromeFlag.PAGE_INFO_ENTRY, value);
                yield store.chrome(ChromeFlag.PAGE_INFO_ENTRY);
            }
            case "chrome.hideSiteAbout" -> {
                if (value != null) store.setChrome(ChromeFlag.HIDE_SITE_ABOUT, value);
                yield store.chrome(ChromeFlag.HIDE_SITE_ABOUT);
            }
            case "chrome.hideSiteHistory" -> {
                if (value != null) store.setChrome(ChromeFlag.HIDE_SITE_HISTORY, value);
                yield store.chrome(ChromeFlag.HIDE_SITE_HISTORY);
            }
            case "chrome.hideSearchHistory" -> {
                if (value != null) store.setChrome(ChromeFlag.HIDE_SEARCH_HISTORY, value);
                yield store.chrome(ChromeFlag.HIDE_SEARCH_HISTORY);
            }
            case "chrome.customSearchEngines" -> {
                if (value != null) store.setChrome(ChromeFlag.CUSTOM_SEARCH_ENGINES, value);
                yield store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES);
            }
            case "chrome.omniboxEngineBar" -> {
                if (value != null) store.setChrome(ChromeFlag.OMNIBOX_ENGINE_BAR, value);
                yield store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR);
            }
            case "chrome.omniboxEngineDirectSearch" -> {
                if (value != null) store.setChrome(ChromeFlag.OMNIBOX_ENGINE_DIRECT_SEARCH, value);
                yield store.chrome(ChromeFlag.OMNIBOX_ENGINE_DIRECT_SEARCH);
            }
            case "chrome.confirmDownload" -> {
                if (value != null) store.setChrome(ChromeFlag.CONFIRM_DOWNLOAD, value);
                yield store.chrome(ChromeFlag.CONFIRM_DOWNLOAD);
            }
            case "chrome.disableWebRtc" -> {
                if (value != null) store.setWebRtcBlocked(value);
                yield store.webRtcBlocked();
            }
            case "chrome.disableQuic" -> {
                if (value != null) store.setQuicDisabled(value);
                yield store.quicDisabled();
            }
            case "chrome.bottomToolbarTabs" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_TABS, value);
                yield store.chrome(ChromeFlag.BOTTOM_TOOLBAR_TABS);
            }
            case "chrome.bottomToolbarMenu" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_MENU, value);
                yield store.chrome(ChromeFlag.BOTTOM_TOOLBAR_MENU);
            }
            case "chrome.bottomAddressInput" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_ADDRESS_INPUT, value);
                yield store.chrome(ChromeFlag.BOTTOM_ADDRESS_INPUT);
            }
            case "chrome.bottomAddressTabs" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_ADDRESS_TABS, value);
                yield store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS);
            }
            case "chrome.bottomAddressMenu" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_ADDRESS_MENU, value);
                yield store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU);
            }
            case "chrome.bottomAddressCustom" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM, value);
                yield store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM);
            }
            case "chrome.bottomToolbarCustom" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM, value);
                yield store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);
            }
            case "chrome.bottomToolbarHideTopBack" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK, value);
                yield store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK);
            }
            case "chrome.bottomToolbarHideTopMenu" -> {
                if (value != null) store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU, value);
                yield store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU);
            }
            default -> throw new IllegalArgumentException("unknown setting");
        };
    }
}
