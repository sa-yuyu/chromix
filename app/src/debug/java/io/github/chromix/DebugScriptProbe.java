package io.github.chromix;

import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.adblock.DebugSubscription;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.script.ScriptEngine;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** DUMP-only local fixtures. Never export a URL, menu list, routing handle or log text. */
final class DebugScriptProbe extends BroadcastReceiver {
    private static final String ACTION = "io.github.chromix.DEBUG_SCRIPT_PROBE";
    private final DebugRecoveryProbe recovery;
    private final DebugSubscription subscription;
    private final io.github.chromix.adblock.DebugFrames frames;
    private final ScriptEngine engine;
    private final Map<Object, ScriptEngine> owners;
    private final ModuleLog log;
    private final DebugSystemProbe system = new DebugSystemProbe();

    private DebugScriptProbe(ScriptEngine engine, Map<Object, ScriptEngine> owners, ModuleLog log,
                             AdBlockService adblock, ApplicationInfo module) {
        this.engine = engine;
        recovery = new DebugRecoveryProbe(engine, adblock);
        subscription = new DebugSubscription(adblock, module);
        frames = new io.github.chromix.adblock.DebugFrames(adblock);
        this.owners = owners;
        this.log = log;
    }

    @android.annotation.SuppressLint("UnspecifiedRegisterReceiverFlag")
    static void install(Context app, ScriptEngine engine, Map<Object, ScriptEngine> owners, ModuleLog log,
                        AdBlockService adblock, ApplicationInfo module) {
        var probe = new DebugScriptProbe(engine, owners, log, adblock, module);
        var filter = new IntentFilter(ACTION);
        if (Build.VERSION.SDK_INT >= 33) {
            app.registerReceiver(probe, filter, android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED);
        } else {
            app.registerReceiver(probe, filter, android.Manifest.permission.DUMP, null);
        }
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (!ACTION.equals(intent.getAction()) || !isOrderedBroadcast()) return;
        try {
            handle(context, intent);
        } catch (RuntimeException ignored) {
            // Leave the ordered broadcast unsuccessful if Chrome has already retired the tab.
        }
    }

    private void handle(Context context, Intent intent) {
        String key = intent.getStringExtra("run");
        String role = intent.getStringExtra("role");
        int port = intent.getIntExtra("port", 0);
        if (key != null && key.matches("[a-f0-9]{32}") && port > 0 && port <= 65535
                && "revoke_fixture".equals(role)) {
            try {
                var field = ScriptEngine.class.getDeclaredField("store");
                field.setAccessible(true);
                var store = (io.github.chromix.script.ScriptStore) field.get(engine);
                String mark = "// @include http://127.0.0.1:" + port + "/" + key + "/revoke\n// @description revoke-target\n";
                var matches = store.all().stream().filter(e -> e.enabled && e.id.matches("chromix-cold-[0-9a-f]{32}")
                        && e.script.source.startsWith("// ==UserScript==\n// @name " + e.id + "\n" + mark)).collect(java.util.stream.Collectors.toList());
                if (matches.size() != 1) return;
                String id = matches.get(0).id;
                store.enable(id, false);
                if (!store.find(id).enabled) setResult(Activity.RESULT_OK, "disabled", null);
            } catch (ReflectiveOperationException ignored) { }
            return;
        }
        if (key != null && key.matches("[a-f0-9]{32}") && port > 0 && port <= 65535
                && "popup_state".equals(role)) {
            String url = "http://127.0.0.1:" + port + "/" + key + "/child/first";
            setResult(Activity.RESULT_OK, recovery.popupState(url), null);
            return;
        }
        if (key != null && key.matches("[a-f0-9]{32}") && port > 0 && port <= 65535
                && ("shared_drop".equals(role) || "shared_state".equals(role))) {
            setResult(Activity.RESULT_OK, frames.shared(key, port, "shared_drop".equals(role)), null);
            return;
        }
        if (key != null && key.matches("[a-f0-9]{32}") && port > 0 && port <= 65535
                && "frame_state".equals(role)) {
            setResult(Activity.RESULT_OK, frames.read(key, port), null);
            return;
        }
        if (key != null && key.matches("[a-f0-9]{32}") && port > 0 && port <= 65535
                && role != null && role.matches("lists_(start|state|records|live|public)")) {
            setResult(Activity.RESULT_OK, subscription.check(context, key, port, role), null);
            return;
        }
        if (key != null && key.matches("[a-f0-9]{32}") && port > 0 && port <= 65535
                && role != null && role.matches("recovery_(state|script|filter|both)_[1-9][0-9]?")) {
            String[] parts = role.split("_");
            String url = "http://127.0.0.1:" + port + "/" + key + "/" + parts[2] + "/scriptlet-frame?case=top";
            setResult(Activity.RESULT_OK, recovery.check(url, parts[1]), null);
            return;
        }
        if (key == null || !key.matches("[a-f0-9]{32}") || port < 1 || port > 65535
                || role == null || !role.matches("main|same|cross|nested|logs|notice_state|notice_click|clip_begin|clip_text|clip_html|clip_restore")) return;
        String url = "http://127.0.0.1:" + port + "/" + key + "/probe";
        ScriptEngine.Session found = null;
        for (var owner : owners.entrySet()) {
            if (owner.getValue() != engine) continue;
            Object contents = owner.getKey();
            ScriptEngine.Session candidate = engine.session(contents);
            if (candidate == null || !url.equals(candidate.initialUrl)) continue;
            try {
                if (found != null || ChromeHost.incognito(contents)
                        || !url.equals(ChromeHost.frameUrl(ChromeHost.mainFrame(contents)))) return;
            } catch (Exception stale) { return; }
            found = candidate;
        }
        if (found == null) { setResult(Activity.RESULT_OK, "pending", null); return; }
        if (role.startsWith("notice_") || role.startsWith("clip_")) {
            setResult(Activity.RESULT_OK, system.check(context, key, role), null);
            return;
        }
        if (role.equals("logs")) { setResult(Activity.RESULT_OK, logCounts(key), null); return; }
        ScriptEngine.Session session = found;
        PendingResult pending = goAsync();
        AtomicBoolean done = new AtomicBoolean();
        Consumer<String> finish = result -> {
            if (!done.compareAndSet(false, true)) return;
            pending.setResult(Activity.RESULT_OK, result, null);
            pending.finish();
        };
        new Handler(Looper.getMainLooper()).postDelayed(() -> finish.accept("timeout"), 3000);
        try {
            engine.snapshot(session, snapshot -> {
                if (done.get()) return;
                try {
                    dispatch(session, snapshot, key, role, finish);
                } catch (RuntimeException failure) {
                    finish.accept("failed");
                }
            });
        } catch (RuntimeException failure) {
            finish.accept("failed");
        }
    }

    private void dispatch(ScriptEngine.Session session, JSONObject snapshot, String key, String role,
                          Consumer<String> finish) {
        JSONArray scripts = snapshot == null ? null : snapshot.optJSONArray("scripts");
        String id = null, route = null;
        for (int i = 0; scripts != null && i < scripts.length(); i++) {
            JSONObject script = scripts.optJSONObject(i);
            JSONArray menus = script == null ? null : script.optJSONArray("menus");
            for (int j = 0; menus != null && j < menus.length(); j++) {
                JSONObject menu = menus.optJSONObject(j);
                if (menu == null || !("cx-" + key).equals(menu.optString("id"))
                        || !("cx-" + role + "-" + key).equals(menu.optString("title").split(" · ", 2)[0])) continue;
                if (id != null) { finish.accept("ambiguous"); return; }
                id = script.optString("id");
                route = menu.optString("frame");
                if (role.equals("main")) {
                    if (!"cx-action".equals(menu.optString("hint")) || menu.optBoolean("autoClose", true)) {
                        finish.accept("metadata"); return;
                    }
                    route = "";
                } else if (route.isEmpty()) { finish.accept("missing_route"); return; }
            }
        }
        if (id == null) { finish.accept("pending"); return; }
        engine.command(session, id, "cx-" + key, route, ok -> finish.accept(ok ? "sent" : "rejected"));
    }

    private String logCounts(String key) {
        String marker = "cx-" + key;
        String large = marker + "-large " + "x".repeat(10000), suffix = "… [truncated]";
        String expected = large.substring(0, 8192 - suffix.length()) + suffix;
        int plain = 0, json = 0, truncated = 0, other = 0;
        for (ModuleLog.Entry entry : log.recent(ModuleLog.Source.SCRIPT)) {
            if (!entry.context().equals("GM_log")) continue;
            String text = entry.details();
            int split = text.indexOf("\n\n");
            if (split >= 0) text = text.substring(split + 2);
            if (!text.contains(marker)) continue;
            if (text.equals(marker + "-plain")) plain++;
            else if (text.equals("{\"probe\":\"" + marker + "-中文😀\"}")) json++;
            else if (text.equals(expected)) truncated++;
            else other++;
        }
        return plain + ":" + json + ":" + truncated + ":" + other;
    }
}
