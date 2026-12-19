// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.database.sqlite.SQLiteDatabase;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.util.Collection;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import org.json.JSONArray;
import org.json.JSONObject;

/** One loopback-only run per Debug process. The PC owns responses and validates request order. */
public final class DebugSubscription {
    private static final String TITLE = "Chromix local regression";
    private record Fixture(String root, String lists, String config) {}
    private static volatile Fixture fixture;
    private final AdBlockService service;
    private final ApplicationInfo module;
    private String root;
    private volatile String state = "idle";
    private volatile String step = "init";

    public DebugSubscription(AdBlockService service, ApplicationInfo module) {
        this.service = service;
        this.module = module;
    }

    static JSONObject forCompile(JSONObject config, JSONArray lists) throws Exception {
        Fixture current = fixture;
        if (current == null || !config.optString("customRules").equals("! temporary subscription "
                + current.root.split("/")[3])) return config;
        // Only compile the isolated copy; never pass its subscriptions to the normal DB updater.
        JSONArray sources = new JSONArray(current.lists);
        for (int i = 0; i < sources.length(); i++) lists.put(sources.getJSONObject(i));
        return new JSONObject(config.toString()).put("subscriptions", new JSONObject(current.config).getJSONArray("subscriptions"));
    }

    private static Object field(Object target, String name) throws ReflectiveOperationException {
        var f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    public String check(Context context, String nonce, int port, String op) {
        String address = "http://127.0.0.1:" + port + "/" + nonce + "/";
        if (op.equals("lists_public")) {
            try {
                for (Object tab : (Collection<?>) field(service, "tabs")) {
                    var log = (AdBlockPageLog) field(tab, "pageLog");
                    if (!log.matches(address + "public/a")) continue;
                    String target = "https://raw.githubusercontent.com/sa-yuyu/chromix/main/README.md?cx=" + nonce + "-deny";
                    return "blocks:" + log.snapshot().entries().stream()
                            .filter(e -> io.github.chromix.core.ModuleLog.safeUrl(target).equals(e.address()) && e.rule().contains(nonce)).count();
                }
            } catch (ReflectiveOperationException ignored) { }
            return "absent";
        }
        if (op.equals("lists_live") && root == null && !DebugFilterRules.active()) {
            root = address;
            state = "working";
            new Thread(() -> live(context, nonce), "ChromixPublicList").start();
        }
        if (op.equals("lists_start") && root == null && !DebugFilterRules.active()) {
            root = address;
            state = "working";
            new Thread(() -> run(context, nonce), "ChromixListFixture").start();
        }
        if (!address.equals(root)) return "invalid";
        if (op.equals("lists_records")) {
            try { return records(); } catch (Exception unavailable) { return "record_error"; }
        }
        return state;
    }

    // Opt-in only. Use the built-in, untrusted EasyList in an isolated database.
    private void live(Context context, String nonce) {
        File db = new File(context.getNoBackupFilesDir(), "chromix-live-" + nonce + ".db");
        String result = "failed";
        try {
            var presets = new JSONArray();
            AdBlockPresets.addMissing(presets, "");
            JSONObject list = null;
            for (int i = 0; i < presets.length(); i++) {
                var candidate = presets.getJSONObject(i);
                if ("EasyList".equals(candidate.getString("title"))) list = candidate;
            }
            require(list != null && !list.optBoolean("trusted"));
            String source = list.getString("url");
            require(source.startsWith("https://"));
            JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true)
                    .put("subscriptions", new JSONArray().put(list)).put("customRules", "");
            var client = new OkHttpClient.Builder().dns(io.github.chromix.core.SafeNetworkDns.PUBLIC_ONLY)
                    .followRedirects(false).followSslRedirects(false).cookieJar(CookieJar.NO_COOKIES)
                    .callTimeout(20, TimeUnit.SECONDS).addInterceptor(chain -> {
                        if (!source.equals(chain.request().url().toString())) throw new IOException("unexpected endpoint");
                        return chain.proceed(chain.request());
                    }).build();
            var planner = new AdBlockListDirectives();
            long end = SystemClock.elapsedRealtime() + 35000;
            try (var store = new AdBlockLists(context, client, db.getAbsolutePath());
                 var engine = new AdBlockEngine(module, planner)) {
                step = "download";
                var batch = store.prepare(config, Set.of(source), () -> SystemClock.elapsedRealtime() < end, planner);
                var rootList = batch.lists.getJSONObject(0);
                require(source.equals(rootList.getString("id")) && rootList.getString("text").contains("EasyList"));
                step = "compile";
                engine.prepare(config, batch.lists, null);
                step = "match";
                require(match(engine, "control.js").getString("action").equals("allow"));
                var ad = new JSONObject().put("url", "https://pagead2.googlesyndication.com/pagead/js/adsbygoogle.js")
                        .put("type", "script").put("method", "GET").put("originURL", root).put("topURL", root);
                var blocked = engine.match(ad, true).get(5, TimeUnit.SECONDS);
                require("block".equals(blocked.getString("action")));
                require(source.equals(blocked.getJSONArray("origins").getJSONObject(0).getString("source")));
                store.commit(batch);
                require(store.updateDates().containsKey(source));
                result = "verified";
            }
        } catch (Exception error) {
            result = "failed_" + step + "_" + error.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        } finally {
            SQLiteDatabase.deleteDatabase(db);
            state = db.exists() ? "failed_cleanup" : result;
        }
    }

    private void run(Context context, String nonce) {
        File database = new File(context.getNoBackupFilesDir(), "chromix-lists-" + nonce + ".db");
        Fixture result = null;
        try {
            result = exercise(context, database);
        } catch (Exception failure) {
            state = "failed_" + step + "_" + failure.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
        } finally {
            SQLiteDatabase.deleteDatabase(database);
            if (database.exists()) state = "failed_cleanup";
        }
        if (result == null || state.startsWith("failed")) return;
        fixture = result;
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                DebugFilterRules.subscription(nonce);
                service.reload(false);
                state = "loaded:" + service.configVersion();
            } catch (Exception failure) { state = "failed_publish"; }
        });
    }

    private Fixture exercise(Context context, File database) throws Exception {
        String source = root + "rules/root.txt";
        JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions", new JSONArray()
                .put(new JSONObject().put("url", source).put("title", TITLE).put("enabled", true)));
        var client = new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .cookieJar(CookieJar.NO_COOKIES).callTimeout(5, TimeUnit.SECONDS)
                .addInterceptor(chain -> {
                    if (!chain.request().url().toString().startsWith(root)) throw new IOException("outside fixture");
                    return chain.proceed(chain.request());
                }).build();
        long end = SystemClock.elapsedRealtime() + 45000;
        var planner = new AdBlockListDirectives();
        String snapshot;
        java.util.Map<String, Long> dates;
        try (var store = new AdBlockLists(context, client, database.getAbsolutePath())) {
            step = "includes";
            var initial = store.prepare(config, Set.of(source), () -> SystemClock.elapsedRealtime() < end, planner);
            require(initial.lists.getJSONObject(0).getJSONArray("documents").length() == 1);
            try (var first = new AdBlockEngine(module, new AdBlockListDirectives())) {
                first.prepare(config, initial.lists, null);
                store.commit(initial);
                var match = match(first, "blocked-v1");
                require(match.getString("action").equals("block"));
                step = "origins";
                require(source.equals(match.getJSONArray("origins").getJSONObject(0).getString("source")));
            }
            step = "update";
            var updated = store.prepare(config, Set.of(source), () -> SystemClock.elapsedRealtime() < end, planner);
            try (var engine = new AdBlockEngine(module, new AdBlockListDirectives())) {
                engine.prepare(config, updated.lists, null);
                store.commit(updated);
                require(match(engine,"blocked-v1").getString("action").equals("allow"));
                require(match(engine,"blocked-v2").getString("action").equals("block"));
                dates = store.updateDates();
                snapshot = store.prepare(config, Set.of(), () -> true, planner).lists.toString();
                String[] causes = {"503", "规则文本", "循环", "Invalid relative include", "origin or directory", "8"};
                for (int i = 0; i < causes.length; i++) {
                    step = "reject_" + i;
                    try {
                        store.prepare(config, Set.of(source), () -> SystemClock.elapsedRealtime() < end, planner);
                        throw new IllegalStateException();
                    } catch (AdBlockLists.UpdateFailure rejected) {
                        require(source.equals(rejected.url) && AdBlockService.message(rejected).contains(causes[i]));
                    }
                    step = "rollback_" + i;
                    require(dates.equals(store.updateDates()));
                    require(snapshot.equals(store.prepare(config, Set.of(), () -> true, planner).lists.toString()));
                    require(match(engine,"blocked-v2").getString("action").equals("block"));
                }
                step = "core";
                for (String name : new String[]{"exception", "allowed"})
                    require(match(engine,name).getString("action").equals("allow"));
                var exceptConfig = new JSONObject(config.toString()).put("disabledSites", new JSONArray().put("127.0.0.1"));
                try (var except = new AdBlockEngine(module, new AdBlockListDirectives())) {
                    except.prepare(exceptConfig, updated.lists, null);
                    require(match(except,"blocked-v2").getString("reason").equals("site-exception"));
                }
            }
        }
        step = "offline";
        try (var store = new AdBlockLists(context, client, database.getAbsolutePath())) {
            String restored = store.prepare(config, Set.of(), () -> true, planner).lists.toString();
            require(snapshot.equals(restored) && dates.equals(store.updateDates()));
            return new Fixture(root, restored, config.toString());
        } finally { client.connectionPool().evictAll(); }
    }

    private JSONObject match(AdBlockEngine engine, String path) throws Exception {
        return engine.match(new JSONObject().put("url",root+path).put("originURL",root+"page").put("topURL",root+"page")
                .put("type","xmlhttprequest").put("method","GET"), true).get(5,TimeUnit.SECONDS);
    }

    private static void require(boolean valid) { if (!valid) throw new IllegalStateException(); }

    private String records() throws Exception {
        for (Object tab : (Collection<?>) field(service, "tabs")) {
            var log = (AdBlockPageLog) field(tab, "pageLog");
            if (!log.matches(root + "page")) continue;
            var snapshot = log.snapshot();
            long count = ((AdBlockCounts.Tab) field(tab,"counts")).blocked();
            int top = 0, same = 0, cross = 0, rules = 0, titles = 0, children = 0;
            for (var entry : snapshot.entries()) {
                String url = entry.address();
                if (!entry.type().equals("xmlhttprequest")) continue;
                if (url.equals(root + "blocked-v2")) top++;
                if (url.equals(root + "frame-blocked")) same++;
                if (url.equals(root.replace("127.0.0.1", "localhost") + "frame-blocked")) cross++;
                if (entry.rule().equals("|" + url + "$xhr") || entry.rule().equals("|" + url + "$xmlhttprequest")) rules++;
                if (entry.sourceTitle().equals(TITLE)) titles++;
                if (!entry.details().contains("子列表") || entry.details().contains(root + "rules/child.txt")) children++;
            }
            return count + ":" + snapshot.total() + ":" + snapshot.entries().size() + ":" + top + ":" + same + ":"
                    + cross + ":" + rules + ":" + titles + ":" + children;
        }
        return "absent";
    }
}
