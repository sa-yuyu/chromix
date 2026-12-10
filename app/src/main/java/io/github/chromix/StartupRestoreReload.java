package io.github.chromix;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.adblock.AdBlockSession;
import io.github.chromix.core.ScriptDevTools;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HostReflection;
import io.github.chromix.script.ScriptEngine;
import io.github.chromix.script.ScriptTestServer;
import io.github.chromix.script.UserScript;
import java.lang.ref.WeakReference;
import java.util.function.Predicate;
import org.json.JSONObject;

/** One opportunity to repair the launcher's first restored main document. All state is UI-thread owned. */
final class StartupRestoreReload {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long deadline = Process.getStartElapsedRealtime() + 4000;
    private final ScriptEngine scripts;
    private final AdBlockService ads;
    private final Predicate<String> hasEarlyScript;
    private WeakReference<Activity> window = new WeakReference<>(null);
    private Object contents, page;
    private int tabId;
    private String url;
    private boolean active, restored, needScripts, needAds, readingLoader;
    private long navigationElapsedMs;
    private String loaderId;
    private final java.util.Set<Object> downloadDelegates =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    private AdBlockSession preparing, prepared;
    private final Runnable check = this::check;
    private final Runnable timeout = this::finish;

    StartupRestoreReload(ScriptEngine scripts, AdBlockService ads, Predicate<String> hasEarlyScript) {
        this.scripts = scripts;
        this.ads = ads;
        this.hasEarlyScript = hasEarlyScript;
    }

    void start(Activity activity) {
        long remaining = deadline - SystemClock.elapsedRealtime();
        if (remaining <= 0) return;
        window = new WeakReference<>(activity);
        active = true;
        main.postDelayed(timeout, remaining);
    }

    void pageChanged(Object owner, Object nextPage) {
        if (active && contents == owner && page != nextPage) finish();
    }

    void downloadAllowed(Object delegate) {
        // The first download can precede both the DOM callback and DEX discovery.
        if (active) downloadDelegates.add(delegate);
    }

    void document(Object owner, Object identity, Object frame, String address) throws Exception {
        if (!active || contents != null || ScriptTestServer.reserved(address) || ChromeHost.incognito(owner)) return;
        Activity activity = ChromeHost.activity(owner);
        Activity launcher = window.get();
        if (launcher == null || activity == null || launcher.getTaskId() != activity.getTaskId()) return;
        Object tab = ChromeHost.activeTab(activity);
        if (tab != null && HostReflection.callMethod(tab, "getWebContents") != owner) return;
        Object source = io.github.chromix.host.ScriptBrowser.findTab(owner);
        boolean scriptsRequired = hasEarlyScript.test(address);
        boolean adsRequired = ads.needsColdReload(address);
        if (!scriptsRequired && !adsRequired) { finish(); return; }
        contents = owner;
        page = identity;
        window = new WeakReference<>(activity);
        tabId = ChromeHost.tabId(source);
        url = address;
        needScripts = scriptsRequired;
        needAds = adsRequired;
        if (needScripts) scripts.prepareNavigation(owner, tabId,
                SystemClock.uptimeMillis() + Math.max(0, deadline - SystemClock.elapsedRealtime()));
        if (needAds) ads.observe(owner);
        scripts.restoredNavigationStart(frame, value -> {
            if (!active || contents != owner || page != identity) return;
            if (!(value instanceof Number start)) { finish(); return; }
            navigationElapsedMs = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - start.longValue());
            restored = true;
            check();
        });
    }

    void onReady(Object owner) {
        if (active && contents == owner && restored) check();
    }

    private void check() {
        main.removeCallbacks(check);
        if (!active || !restored) return;
        try {
            Activity activity = window.get();
            if (SystemClock.elapsedRealtime() >= deadline || activity == null || activity.isDestroyed()
                    || activity.isFinishing() || ChromeHost.destroyed(contents)) { finish(); return; }
            Object tab = ChromeHost.activeTab(activity);
            if (tab != null && (ChromeHost.tabId(tab) != tabId
                    || HostReflection.callMethod(tab, "getWebContents") != contents)) { finish(); return; }
            Object frame = ChromeHost.mainFrame(contents);
            if (frame == null || !url.equals(ChromeHost.frameUrl(frame))) { finish(); return; }
            if (tab != null) {
                for (Object delegate : downloadDelegates) {
                    if (ChromeHostResolver.get("download_tab", delegate) == tab) {
                        HookInstaller.log("STARTUP_RELOAD_SKIPPED reason=download tab=" + tabId);
                        finish();
                        return;
                    }
                }
            }
            AdBlockSession session = ads.readySession(contents);
            if (needAds && session != null && preparing != session) {
                preparing = session;
                session.prepareReload(UserScript.site(url)).whenComplete((ok, failure) -> main.post(() -> {
                    if (!active || preparing != session) return;
                    if (failure != null || !Boolean.TRUE.equals(ok)) { finish(); return; }
                    prepared = session;
                    check();
                }));
            }
            if (tab == null || !activity.hasWindowFocus() || (needScripts && !scripts.earlyReady(contents))
                    || (needAds && (session == null || prepared != session))) {
                main.postDelayed(check, 50);
                return;
            }
            ScriptDevTools client = scripts.reloadClient(contents);
            if ((client == null || client.isClosed()) && session != null) client = session.reloadClient();
            if (client == null || client.isClosed()
                    || ((!needScripts || !scripts.missedEarlyScript(page, url))
                    && (!needAds || session.filteringAt(navigationElapsedMs)))) { finish(); return; }
            if (loaderId == null) {
                if (readingLoader) return;
                readingLoader = true;
                client.commandAsync("Page.getFrameTree", new JSONObject(), 1500, false).whenComplete((tree, failure) ->
                        main.post(() -> {
                            if (!active) return;
                            JSONObject nodes = tree == null ? null : tree.optJSONObject("frameTree");
                            JSONObject root = nodes == null ? null : nodes.optJSONObject("frame");
                            if (root == null || root.optString("loaderId").isEmpty()) { finish(); return; }
                            loaderId = root.optString("loaderId");
                            check();
                        }));
                return;
            }
            finish();
            HookInstaller.log("STARTUP_RELOAD tab=" + tabId + " waitMs="
                    + (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()));
            client.commandAsync("Page.reload", new JSONObject().put("loaderId", loaderId), 5000, false).whenComplete((reply, failure) ->
                    HookInstaller.log("STARTUP_RELOAD_ACK tab=" + tabId + " ok=" + (failure == null)));
        } catch (Exception unavailable) { finish(); }
    }

    private void finish() {
        active = false;
        main.removeCallbacks(check);
        main.removeCallbacks(timeout);
        contents = null;
        downloadDelegates.clear();
        page = null;
        preparing = prepared = null;
        window.clear();
    }
}
