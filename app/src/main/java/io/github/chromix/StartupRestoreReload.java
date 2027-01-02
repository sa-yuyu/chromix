package io.github.chromix;

import io.github.chromix.core.RemoteUrls;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.adblock.AdBlockSession;
import io.github.chromix.core.CdpClient;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.NavigationReadiness;
import io.github.chromix.host.StartupScriptNavigation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import io.github.chromix.script.ScriptEngine;
import java.lang.ref.WeakReference;
import org.json.JSONObject;

/** Gate visible tab restores. Only the launcher's first document is eligible for a fallback reload. */
final class StartupRestoreReload {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long deadline = Process.getStartElapsedRealtime() + 4000;

    private final ScriptEngine scripts;
    private final AdBlockService ads;
    private final java.util.function.BooleanSupplier incognitoScripts;
    private final java.util.function.BooleanSupplier incognitoFilter;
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

    private Runnable pendingRestore;
    private Runnable forgetProxy;
    private Object restoreOwner, restoreTab;

    StartupRestoreReload(ScriptEngine scripts, AdBlockService ads) {
        this(scripts, ads, () -> false, () -> false);
    }

    StartupRestoreReload(ScriptEngine scripts, AdBlockService ads,
                         java.util.function.BooleanSupplier incognitoScripts,
                         java.util.function.BooleanSupplier incognitoFilter) {
        this.scripts = scripts;
        this.ads = ads;
        this.incognitoScripts = incognitoScripts != null ? incognitoScripts : () -> false;
        this.incognitoFilter = incognitoFilter != null ? incognitoFilter : () -> false;
    }

    long remainingMillis() { return Math.max(0, deadline - SystemClock.elapsedRealtime()); }

    void start(Activity activity) {
        long remaining = remainingMillis();
        if (remaining <= 0) return;
        window = new WeakReference<>(activity);
        active = true;
        main.postDelayed(timeout, remaining);
        try {
            install(activity.createContextForSplit("chrome").getClassLoader());
        } catch (Exception | LinkageError error) {
            HookInstaller.log("STARTUP_RESTORE_UNAVAILABLE type=" + error.getClass().getSimpleName());
        }
    }

    synchronized boolean disableWhenIdle() {
        if (pendingRestore != null) return false;
        HookInstaller.disable("startup_tab_restore");
        return true;
    }

    synchronized void install(ClassLoader loader) {
        if (HookStatus.isInstalled("startup_tab_restore")) return;
        try {
            Class<?> type = Class.forName("org.chromium.chrome.browser.tab.TabImpl", false, loader);
            Method load = HostReflection.declaredMethod(type, "loadIfNeeded", boolean.class);
            Method getUrl = HostReflection.publicMethod(type, "getUrl");
            String marker = "https://example.invalid/";
            Field spec = StartupScriptNavigation.markedString(
                    HostReflection.constructor(getUrl.getReturnType(), true, String.class).newInstance(marker), marker);
            HookInstaller.optionalMethod(load, new HookInstaller.Callback("startup_tab_restore") {
                private HookInstaller.Call armed;
                private String address;
                private long armedAt;
                private boolean needsEarly, needsFilter, wasFrozen;
                private Object replayingTab;

                @Override protected void beforeCall(HookInstaller.Call call) throws Throwable {
                    Object tab = call.thisObject;
                    if (Looper.myLooper() != Looper.getMainLooper() || tab == replayingTab || armed != null
                            || (boolean) HostReflection.callMethod(tab, "isHidden")) return;
                    // Native restore has one slot on the UI thread. A hidden tab can retry on selection.
                    if (pendingRestore != null) {
                        if (tab == restoreTab || !(boolean) HostReflection.callMethod(restoreTab, "isHidden")) return;
                        releaseRestore();
                    }
                    if (!NativeDevToolsBridge.restoreAvailable()) return;
                    boolean incognito = (boolean) HostReflection.callMethod(tab, "isIncognito");
                    if (incognito && !incognitoScripts.getAsBoolean() && !incognitoFilter.getAsBoolean()) return;
                    String target = (String) spec.get(getUrl.invoke(tab));
                    if (RemoteUrls.webUri(target) == null) return;
                    needsEarly = (!incognito || incognitoScripts.getAsBoolean()) && scripts.needsEarlyRegistration(target);
                    needsFilter = (!incognito || incognitoFilter.getAsBoolean()) && ads.needsColdReload(target);
                    if (!needsEarly && !needsFilter) return;
                    Object wc = HostReflection.callMethod(tab, "getWebContents");
                    if (wc != null && restoreReady(wc, needsEarly, needsFilter)) return;
                    armedAt = SystemClock.uptimeMillis();
                    if (NativeDevToolsBridge.beginRestore()) {
                        wasFrozen = wc == null;
                        address = target;
                        armed = call;
                    }
                }

                @Override protected void afterCall(HookInstaller.Call call) {
                    if (armed != call) return;
                    armed = null;
                    String expectedUrl = address;
                    boolean early = needsEarly, filter = needsFilter;
                    address = null;
                    boolean held = NativeDevToolsBridge.restoreHeld(call.hasThrowable());
                    if (!held || call.hasThrowable()) return;
                    Object tab = call.thisObject;
                    Object initial;
                    try { initial = HostReflection.callMethod(tab, "getWebContents"); }
                    catch (RuntimeException | LinkageError unavailable) { initial = null; }
                    Object owner = initial;
                    boolean forceSize = (boolean) call.args[0];
                    long start = armedAt;
                    boolean launch = active && contents == null && SystemClock.elapsedRealtime() < deadline;
                    // finish() clears the startup observer independently of a pending native restore.
                    WeakReference<Activity> launchWindow = launch ? new WeakReference<>(window.get()) : null;
                    // The NTP can list frozen tabs before a user resumes one inside the launch window.
                    // markThawedTab already skips rebinding if no client has listed targets yet.
                    boolean thawed = wasFrozen && owner != null;
                    long end = start + 1800L;
                    restoreTab = tab;
                    restoreOwner = owner;
                    pendingRestore = new Runnable() {
                        boolean warmed;

                        @Override public void run() {
                            if (pendingRestore != this) return;
                            boolean ready = false;
                            try {
                                Object wc = HostReflection.callMethod(tab, "getWebContents");
                                if (wc == null || (owner != null && wc != owner)
                                        || !expectedUrl.equals(spec.get(getUrl.invoke(tab)))
                                        || (boolean) HostReflection.callMethod(tab, "isHidden")) {
                                    releaseRestore();
                                    return;
                                }
                                if (ChromeHostResolver.ready() && ChromeHost.destroyed(wc)) { releaseRestore(); return; }
                                if (launch) {
                                    Activity host = launchWindow.get();
                                    if (host == null || host.isFinishing() || host.isDestroyed()) { releaseRestore(); return; }
                                } else if (warmed && !stillSelected(tab, () -> ChromeHost.activeTab(ChromeHost.activity(wc)))) {
                                    releaseRestore();
                                    return;
                                }
                                if (owner != null && SystemClock.uptimeMillis() < end) {
                                    if (ChromeHostResolver.ready()) {
                                        if (!warmed) {
                                            if (thawed) forgetProxy = CdpClient.markThawedTab(ChromeHost.tabId(tab));
                                            ChromeHostResolver.call("contents_warm_renderer", wc, "void 0");
                                            warmed = true;
                                            if (early) scripts.prepareNavigation(wc, ChromeHost.tabId(tab), end);
                                            if (filter) ads.observe(wc);
                                        }
                                        ready = restoreReady(wc, early, filter);
                                    }
                                    if (!ready) return;
                                }
                            } catch (Exception | LinkageError error) {
                                HookInstaller.log("STARTUP_RESTORE_FAILED type=" + error.getClass().getSimpleName());
                            }
                            if (pendingRestore != this) return;
                            if (!releaseRestore()) return;
                            Object previous = replayingTab;
                            replayingTab = tab;
                            try {
                                load.invoke(tab, forceSize);
                                if (ready && launch) finish();
                                HookInstaller.log((launch ? "STARTUP_RESTORE" : "TAB_RESTORE") + " ready=" + ready
                                        + " waitMs=" + (SystemClock.uptimeMillis() - start));
                            } catch (Exception error) { HookInstaller.log("STARTUP_RESTORE_REPLAY_FAILED type=" + error.getClass().getSimpleName()); }
                            finally { replayingTab = previous; }
                        }
                    };
                    if (!main.postAtTime(pendingRestore, end)) { releaseRestore(); return; }
                    if (owner == null || ChromeHostResolver.ready()) main.post(pendingRestore);
                }
            });
        } catch (Exception | LinkageError error) {
            HookInstaller.log("STARTUP_RESTORE_UNAVAILABLE type=" + error.getClass().getSimpleName());
        }
    }

    private boolean restoreReady(Object wc, boolean early, boolean filter) {
        return NavigationReadiness.check(early, () -> scripts.earlyReady(wc),
                filter, () -> ads.readySession(wc) != null) == NavigationReadiness.READY;
    }

    void onHostReady() {
        if (pendingRestore != null) main.post(pendingRestore);
    }

    // Losing the host invalidates the replay. A failed warm-up alone can still fall back to Chrome.
    static boolean stillSelected(Object tab, java.util.concurrent.Callable<Object> activeTab) {
        try { return activeTab.call() == tab; }
        catch (Exception | LinkageError unavailable) { return false; }
    }

    private boolean releaseRestore() {
        boolean held = NativeDevToolsBridge.restoreHeld(true);
        main.removeCallbacks(pendingRestore);
        pendingRestore = null;
        restoreOwner = null;
        restoreTab = null;
        Runnable forget = forgetProxy;
        forgetProxy = null;
        if (forget != null) {
            try { forget.run(); }
            catch (RuntimeException | LinkageError failure) { HookInstaller.error(failure); }
        }
        return held;
    }

    void pageChanged(Object owner, Object nextPage) {
        if (active && contents == owner && page != nextPage) finish();
    }

    void downloadAllowed(Object delegate) {
        // The first download can precede both the DOM callback and DEX discovery.
        if (active) downloadDelegates.add(delegate);
    }

    void document(Object owner, Object identity, Object frame, String address) throws Exception {
        if (!active || contents != null) return;
        boolean incognito = ChromeHost.incognito(owner);
        if (incognito && !incognitoScripts.getAsBoolean() && !incognitoFilter.getAsBoolean()) return;
        Activity activity = ChromeHost.activity(owner);
        Activity launcher = window.get();
        if (launcher == null || activity == null || launcher.getTaskId() != activity.getTaskId()) return;
        Object tab = ChromeHost.activeTab(activity);
        if (tab != null && HostReflection.callMethod(tab, "getWebContents") != owner) return;
        Object source = io.github.chromix.host.ScriptBrowser.findTab(owner);
        // Only a missed top-level injection can justify reloading the restored document.
        boolean scriptsRequired = (!incognito || incognitoScripts.getAsBoolean()) && scripts.hasEarlyMainScript(address);
        boolean adsRequired = (!incognito || incognitoFilter.getAsBoolean()) && ads.needsColdReload(address);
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
                session.prepareReload(url).whenComplete((ok, failure) -> main.post(() -> {
                    if (!active || preparing != session) return;
                    if (failure != null || !Boolean.TRUE.equals(ok)) { finish(); return; }
                    prepared = session;
                    check();
                }));
            }
            if (tab == null || !activity.hasWindowFocus()
                    || NavigationReadiness.check(needScripts, () -> scripts.earlyReady(contents),
                            needAds, () -> session != null && prepared == session) != NavigationReadiness.READY) {
                main.postDelayed(check, 50);
                return;
            }
            CdpClient client = scripts.reloadClient(contents);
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
