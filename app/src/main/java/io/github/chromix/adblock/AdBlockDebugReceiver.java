package io.github.chromix.adblock;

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
import io.github.chromix.script.ScriptStore;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Debug-only ADB interface for the running browser process. */
final class AdBlockDebugReceiver extends BroadcastReceiver {
    private static final String ACTION = "io.github.chromix.DEBUG_SETTINGS";
    private final String instance = UUID.randomUUID().toString();
    private final Context context;
    private final AdBlockService service;
    private final ScriptStore store;
    private final ExecutorService io = Executors.newSingleThreadExecutor(ReloadWorkers.named("Adblock-debug-settings"));
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    private boolean busy;

    AdBlockDebugReceiver(Context context, AdBlockService service, ScriptStore store) {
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
            if (closed) throw new IllegalStateException("retired");
            String op = intent.getStringExtra("op");
            String key = intent.getStringExtra("key");
            if ("status".equals(op) && "adblock.status".equals(key)) {
                setResult(Activity.RESULT_OK, service.debugStatus().put("instance", instance).toString(), null);
                return;
            }
            boolean write = "set".equals(op);
            if (!"adblock.enabled".equals(key) || (!write && !"get".equals(op)))
                throw new IllegalArgumentException("unknown command");
            Object value = intent.getExtras().get("value");
            if (write && !(value instanceof Boolean)) throw new IllegalArgumentException("expected --ez value");
            if (busy) throw new IllegalStateException("busy");
            PendingResult pending = goAsync();
            busy = true;
            io.execute(() -> {
                try {
                    if (write) store.updateAdBlockField("enabled", value, null, () -> !closed);
                    boolean enabled = service.config().getBoolean("enabled");
                    main.post(() -> {
                        try {
                            if (closed) throw new IllegalStateException("retired");
                            if (write) service.reload(false);
                            JSONObject result = new JSONObject().put("instance", instance).put("enabled", enabled);
                            if (write) {
                                if (enabled != (Boolean) value || service.debugStatus().getBoolean("enabled") != enabled)
                                    throw new IllegalStateException("configuration changed");
                                result.put("generation", service.configVersion());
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

    void close() {
        closed = true;
        context.unregisterReceiver(this);
        io.shutdown();
    }
}
