package io.github.chromix;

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
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.script.ScriptStore;
import java.util.List;
import org.json.JSONArray;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Debug-only ADB interface for the running browser process. */
final class DebugSettingsReceiver extends BroadcastReceiver {
    private static final List<String> KEYS = List.of("adblock.enabled", "userscripts.enabled",
            "chrome.hideSearchHistory", "chrome.confirmDownload", "chrome.disableWebRtc", "chrome.disableQuic");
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
        if (!ACTION.equals(intent.getAction()) || !isOrderedBroadcast()) return;
        try {
            String op = intent.getStringExtra("op");
            String key = intent.getStringExtra("key");
            if ("list".equals(op)) {
                setResult(Activity.RESULT_OK, new JSONObject().put("instance", instance)
                        .put("keys", new JSONArray(KEYS)).toString(), null);
                return;
            }
            if ("status".equals(op) && "adblock.status".equals(key)) {
                setResult(Activity.RESULT_OK, service.debugStatus().put("instance", instance).toString(), null);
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
                            if (write && "adblock.enabled".equals(key)) {
                                service.reload(false);
                                if (service.debugStatus().getBoolean("enabled") != enabled)
                                    throw new IllegalStateException("configuration changed");
                                result.put("generation", service.configVersion());
                            }
                            if ("chrome.disableWebRtc".equals(key) || "chrome.disableQuic".equals(key)) {
                                if (write) ChromeNetworkPolicy.sync(store);
                                result.put("detail", "chrome.disableQuic".equals(key)
                                        ? ChromeNetworkPolicy.quicSummary(enabled) : ChromeNetworkPolicy.webRtcSummary(enabled));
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
            case "chrome.hideSearchHistory" -> {
                if (value != null) store.policy(ScriptStore.HIDE_SEARCH_HISTORY, value);
                yield store.optedIn(ScriptStore.HIDE_SEARCH_HISTORY);
            }
            case "chrome.confirmDownload" -> {
                if (value != null) store.policy(ScriptStore.CONFIRM_DOWNLOAD, value);
                yield store.optedIn(ScriptStore.CONFIRM_DOWNLOAD);
            }
            case "chrome.disableWebRtc" -> {
                if (value != null) store.setWebRtcBlocked(value);
                yield store.webRtcBlocked();
            }
            case "chrome.disableQuic" -> {
                if (value != null) store.setQuicDisabled(value);
                yield store.quicDisabled();
            }
            default -> throw new IllegalArgumentException("unknown setting");
        };
    }
}
