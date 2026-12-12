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
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.StartupScriptNavigation;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
    private HookHandle restoreHook;
    private Runnable pendingRestore;
    private Object restoreOwner;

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
        try {
            ClassLoader loader = activity.createContextForSplit("chrome").getClassLoader();
            Class<?> type = Class.forName("org.chromium.chrome.browser.tab.TabImpl", false, loader);
            Method load = type.getDeclaredMethod("loadIfNeeded", boolean.class);
            Method getUrl = type.getMethod("getUrl");
            String marker = "https://example.invalid/";
            Field spec = StartupScriptNavigation.markedString(
                    getUrl.getReturnType().getConstructor(String.class).newInstance(marker), marker);
            restoreHook = HookInstaller.method(load, new HookInstaller.Callback("startup_tab_load") {
                private HookInstaller.Call armed;
                private String address;
                private boolean early, filter;

                @Override protected void beforeCall(HookInstaller.Call call) throws Throwable {
                    if (armed != null || !active || contents != null || Looper.myLooper() != Looper.getMainLooper()
                            || SystemClock.elapsedRealtime() >= deadline) return;
                    Object tab = call.thisObject;
                    if ((boolean) HostReflection.callMethod(tab, "isHidden")
                            || (boolean) HostReflection.callMethod(tab, "isIncognito")) return;
                    address = (String) spec.get(getUrl.invoke(tab));
                    if (UserScript.webUri(address) == null || ScriptTestServer.reserved(address)) return;
                    early = hasEarlyScript.test(address);
                    filter = ads.needsColdReload(address);
                    if ((early || filter) && NativeDevToolsBridge.beginRestore()) armed = call;
                    else retireHook();
                }

                @Override protected void afterCall(HookInstaller.Call call) {
                    if (armed != call) return;
                    boolean held = NativeDevToolsBridge.restoreHeld(call.hasThrowable());
                    retireHook();
                    if (!held || call.hasThrowable()) return;
                    Object tab = call.thisObject;
                    Object initial;
                    try { initial = HostReflection.callMethod(tab, "getWebContents"); }
                    catch (RuntimeException | LinkageError unavailable) { initial = null; }
                    Object owner = initial;
                    boolean forceSize = (boolean) call.args[0];
                    long start = SystemClock.uptimeMillis();
                    long end = start + Math.min(1800L, deadline - SystemClock.elapsedRealtime());
                    restoreOwner = owner;
                    pendingRestore = new Runnable() {
                        boolean warmed;

                        @Override public void run() {
                            if (pendingRestore != this) return;
                            boolean ready = false;
                            try {
                                Object wc = HostReflection.callMethod(tab, "getWebContents");
                                if (wc == null || (owner != null && wc != owner)
                                        || !address.equals(spec.get(getUrl.invoke(tab)))
                                        || (boolean) HostReflection.callMethod(tab, "isHidden")) {
                                    releaseRestore();
                                    return;
                                }
                                if (owner != null && active && SystemClock.uptimeMillis() < end) {
                                    if (ChromeHostResolver.ready()) {
                                        if (ChromeHost.destroyed(wc)) { releaseRestore(); return; }
                                        if (!warmed) {
                                            if (!NativeDevToolsBridge.restoreHeld(false)) throw new IllegalStateException();
                                            ChromeHostResolver.call("contents_warm_renderer", wc, "void 0");
                                            warmed = true;
                                            if (early) scripts.prepareNavigation(wc, ChromeHost.tabId(tab), end);
                                            if (filter) ads.observe(wc);
                                        }
                                        ready = (!early || scripts.earlyReady(wc)) && (!filter || ads.readySession(wc) != null);
                                    }
                                    if (!ready) return;
                                }
                            } catch (Exception | LinkageError error) {
                                HookInstaller.log("STARTUP_RESTORE_FAILED type=" + error.getClass().getSimpleName());
                            }
                            releaseRestore();
                            try {
                                load.invoke(tab, forceSize);
                                if (ready) finish();
                                HookInstaller.log("STARTUP_RESTORE ready=" + ready + " waitMs=" + (SystemClock.uptimeMillis() - start));
                            } catch (Exception error) { HookInstaller.log("STARTUP_RESTORE_REPLAY_FAILED type=" + error.getClass().getSimpleName()); }
                        }
                    };
                    main.postAtTime(pendingRestore, end);
                    if (!active || owner == null || ChromeHostResolver.ready()) main.post(pendingRestore);
                }
            });
        } catch (Exception | LinkageError error) {
            HookInstaller.log("STARTUP_RESTORE_UNAVAILABLE type=" + error.getClass().getSimpleName());
        }
    }

    void onHostReady() {
        if (pendingRestore != null) main.post(pendingRestore);
    }

    private void releaseRestore() {
        main.removeCallbacks(pendingRestore);
        pendingRestore = null;
        restoreOwner = null;
        NativeDevToolsBridge.restoreHeld(true);
    }

    private void retireHook() {
        HookHandle hook = restoreHook;
        restoreHook = null;
        if (hook != null) try { hook.unhook(); } catch (Throwable ignored) { }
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
        if (pendingRestore != null && restoreOwner == owner) main.post(pendingRestore);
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
        retireHook();
        active = false;
        if (pendingRestore != null) main.post(pendingRestore);
        main.removeCallbacks(check);
        main.removeCallbacks(timeout);
        contents = null;
        downloadDelegates.clear();
        page = null;
        preparing = prepared = null;
        window.clear();
    }
}
