package io.github.chromix;

import io.github.chromix.script.ChromeFlag;
import io.github.chromix.core.RemoteUrls;
import io.github.chromix.ui.ChromeUiHooks;
import io.github.chromix.ui.ModuleStrings;
import io.github.chromix.ui.NativeScriptUi;
import io.github.chromix.script.ScriptEngine;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HookCache;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.ChromeNetworkPolicy;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.SplitStartup;
import io.github.chromix.host.BottomBarStartup;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.StartupScriptNavigation;
import io.github.chromix.host.StartupNewTab;
import io.github.chromix.host.ChromeCommandLineFeatures;
import io.github.chromix.host.NtpGrid;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ModuleLogStore;
import android.app.Application;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Looper;
import android.os.Process;
import android.util.Log;

import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedInterface.HookHandle;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class ChromixModule extends XposedModule {
    private static final String TAG = ChromixPolicy.LOG_TAG;
    private static final String OBSERVER =
            "org.chromium.content.browser.webcontents.WebContentsObserverProxy";
    // Public RenderFrameHost::LifecycleState, not the internal C++ lifecycle enum.
    private static final int ACTIVE = 1;
    // content::Visibility in content/public/browser/visibility.h.
    private static final int VISIBLE = 2;
    private final AtomicBoolean hookAttempted = new AtomicBoolean();
    private final AtomicInteger events = new AtomicInteger();
    private final java.util.Map<Object, ScriptEngine> engines = new WeakHashMap<>();
    private ScriptStore store;
    private final ModuleLog moduleLog = new ModuleLog();
    private ScriptEngine userscripts;
    private AdBlockService adblock;
    private Application application;
    private NativeScriptUi ui;
    private StartupScriptNavigation startupNavigation;
    private StartupRestoreReload startupReload;
    private record PendingDocument(java.lang.ref.WeakReference<Object> page, int process, int routing) { }
    // Only the latest completed document for a live observer may be replayed after DEX discovery.
    private final WeakHashMap<Object, PendingDocument> pendingDocuments = new WeakHashMap<>();

    private boolean targetProcess;
    private final AtomicBoolean packageReady = new AtomicBoolean();
    private final AtomicBoolean attached = new AtomicBoolean();
    private volatile HookHandle attachHook;

    @Override public void onModuleLoaded(ModuleLoadedParam param) {
        targetProcess = ChromixPolicy.isBrowser(param.getProcessName());
        if (!targetProcess) return;
        HookInstaller.initialize(this);
        HookStatus.runtime(getFrameworkName(), getFrameworkVersion(), getApiVersion(),
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE, param.getProcessName(), Process.myPid());
        log("MODULE_LOAD pid=" + Process.myPid() + " api=" + getApiVersion()
                + " module=" + BuildConfig.VERSION_NAME + " code=" + BuildConfig.VERSION_CODE);
    }

    @Override public void onPackageReady(PackageReadyParam param) {
        if (!targetProcess || !param.isFirstPackage() || !ChromixPolicy.isBrowser(param.getPackageName())
                || !packageReady.compareAndSet(false, true)) return;
        attachHook = HookInstaller.find(Application.class, "attach", Context.class,
                new HookInstaller.Callback("attach") {
                    @Override protected void beforeCall(HookInstaller.Call hook) {
                        Context context = (Context) hook.args[0];
                        if (!ChromixPolicy.isBrowser(context.getPackageName())) return;
                        ChromeHostResolver.prepareFirstDraw(context);
                        store = new ScriptStore(context);
                        SearchEnginePolicy.applyPendingWebDataReset(context, store);
                        ChromeCommandLineFeatures.prepare(context, store);
                    }

                    @Override protected void afterCall(HookInstaller.Call hook) {
                        if (hook.hasThrowable()) return;
                        boolean claimed = false;
                        try {
                            Context context = (Context) hook.args[0];
                            if (!ChromixPolicy.isBrowser(context.getPackageName())
                                    || !attached.compareAndSet(false, true)) return;
                            claimed = true;
                            HookHandle handle = attachHook;
                            attachHook = null;
                            if (handle != null) {
                                try { handle.unhook(); } catch (Throwable ignored) { }
                            }
                            initializeHost((Application) hook.thisObject);
                        } catch (Throwable failure) {
                            error("ATTACH", failure);
                        } finally {
                            if (claimed) HookStatus.removed("attach");
                        }
                    }
                });
    }

    private int chromeMajor;
    private String nativeCachePath;

    private void initializeHost(Application app) throws Exception {
        long starting = android.os.SystemClock.elapsedRealtime();
        moduleLog.mark(-1, "HOST-START", "");
        application = app;
        moduleLog.attach(new ModuleLogStore(app), failure -> error("MODULE_LOG_STORE", failure));
        NativeDevToolsBridge.attachLog(moduleLog);
        chromeMajor = logVersion(app);
        nativeCachePath = HookCache.nativePath(app);
        if (store == null) store = new ScriptStore(app);
        userscripts = new ScriptEngine(app, store, moduleLog);
        userscripts.prepareStartupScripts();
        var moduleInfo = getModuleApplicationInfo();
        ModuleStrings.initialize(moduleInfo);
        NativeDevToolsBridge.watchServiceAtStartup(this::pageFeaturesEnabled);
        NativeDevToolsBridge.prepareAndActivate(moduleInfo, app.getPackageName(), chromeMajor, nativeCachePath);
        adblock = new AdBlockService(app, store, moduleLog, moduleInfo);
        startupReload = new StartupRestoreReload(userscripts, adblock, store::incognitoScripts, store::incognitoAdBlock);
        startupNavigation = new StartupScriptNavigation(new StartupScriptNavigation.Delegate() {
            @Override public boolean isWebUrl(String url) { return RemoteUrls.webUri(url) != null; }
            @Override public boolean hasEarlyScript(String url) { return userscripts.needsEarlyRegistration(url); }
            @Override public boolean earlyReady(Object contents) { return userscripts.earlyReady(contents); }
            @Override public boolean needsFilter(String url) { return adblock.needsColdReload(url); }
            @Override public boolean filterReady(Object contents) { return adblock.readySession(contents) != null; }
            @Override public boolean canWaitForFilter(Object contents, String url, boolean observed) {
                return adblock.canWaitForFilter(contents, url, observed);
            }
            @Override public void launcherStart(android.app.Activity activity) {
                if (pageFeaturesEnabled()) startupReload.start(activity);
            }
            @Override public boolean startupNewTabEnabled() { return store.chrome(ChromeFlag.STARTUP_NEW_TAB); }
            @Override public boolean incognitoScriptsEnabled() { return store.incognitoScripts(); }
            @Override public boolean incognitoFilterEnabled() { return store.incognitoAdBlock(); }
            @Override public void coldLauncherStart(android.app.Activity activity) {
                try {
                    boolean enabled = store.chrome(ChromeFlag.STARTUP_NEW_TAB);
                    StartupNewTab.install(activity, enabled, enabled && store.chrome(ChromeFlag.KEEP_STARTUP_TABS));
                } catch (Exception | LinkageError failure) { error("STARTUP_NEW_TAB", failure); }
            }
            @Override public String popupScript(Object opener, String url) {
                var session = adblock.readySession(opener);
                return session == null ? null : session.popupScript(url);
            }
            @Override public void prepareNavigation(Object contents, int tabId, long deadline, boolean early, boolean filter, String url) {
                if (early) userscripts.prepareNavigation(contents, tabId, deadline);
                if (filter) adblock.observe(contents, tabId, url);
            }
        });
        java.util.function.Consumer<Object> channelReady = contents -> {
            startupNavigation.onReady(contents);
            startupReload.onReady(contents);
        };
        userscripts.setStartupListener(channelReady);
        NativeDevToolsBridge.setPreparedListener(startupNavigation::onBridgePrepared);
        adblock.setSessionReadyListener(channelReady);
        try { startupNavigation.watchLaunch(app); }
        catch (RuntimeException failure) { error("STARTUP_INTENT", failure); }
        // Register lifecycle/intent callbacks immediately so external module-settings launch works
        // even if Chrome split loading or DEX discovery fails.
        try {
            ui = new NativeScriptUi(null, store, userscripts, adblock, moduleLog);
            application.registerActivityLifecycleCallbacks(ChromeUiHooks.installLifecycle(ui, userscripts, adblock));
        } catch (Throwable failure) {
            HookStatus.unavailable(HookStatus.Group.SYSTEM, failure, false);
            error("UI_LIFECYCLE", failure);
        }
        if (BuildConfig.DEBUG) {
            new DebugSettingsReceiver(app, adblock, store);
            try { DebugScriptProbe.install(app, userscripts, engines, moduleLog, adblock, moduleInfo); }
            catch (RuntimeException failure) { error("DEBUG_SCRIPT_PROBE", failure); }
        }
        SplitStartup.resolve(app, OBSERVER, this::install);
        moduleLog.trace(ModuleLog.Source.MODULE, ModuleLog.Level.INFO, "HOST-INIT", 0, -1,
                "模块初始化", "", "elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - starting));
    }

    private static int logVersion(Context context) {
        // Version information is diagnostic and scopes verified major-version dynamic native locators.
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            log("VERSION version=" + info.versionName + " code=" + info.getLongVersionCode() + " gate=disabled");
            return NativeDevToolsBridge.parseChromeMajor(info.versionName);
        } catch (Exception failure) {
            log("VERSION unavailable gate=disabled");
            return 0;
        }
    }

    private boolean pageFeaturesEnabled() {
        try { return store.allowed("global") || store.adBlockConfig().enabled; }
        catch (Exception failure) {
            error("CDP_STARTUP_CONFIG", failure);
            return true; // Leave per-page policy checks in control on a transient read failure.
        }
    }

    private void syncPageHooks(Class<?> type, android.os.Handler main) {
        // The split loader may arrive after the initial native library lookup.
        NativeDevToolsBridge.prepareAndActivate(
                getModuleApplicationInfo(), application.getPackageName(), chromeMajor, nativeCachePath);
        if (!pageFeaturesEnabled()) {
            boolean navigationIdle = startupNavigation.disableWhenIdle();
            boolean restoreIdle = startupReload.disableWhenIdle();
            if (!navigationIdle || !restoreIdle) {
                main.postDelayed(() -> syncPageHooks(type, main), 2000);
            }
        } else {
            try {
                startupReload.install(type.getClassLoader());
                startupNavigation.install(type.getClassLoader());
            } catch (Exception | LinkageError unavailable) {
                error("STARTUP_NAVIGATION", unavailable);
            }
        }
        if (!store.allowed("global")) {
            HookInstaller.disable("script_visibility");
            return;
        }
        if (HookStatus.isInstalled("script_visibility")) return;
        // Optional fast path. The periodic refresh remains available on incompatible hosts.
        try {
            var visible = HostReflection.findMethodExact(type, "onVisibilityChanged", int.class);
            HookInstaller.optionalMethod(visible, new HookInstaller.Callback("script_visibility") {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || (Integer) hook.args[0] != VISIBLE
                            || Looper.myLooper() != Looper.getMainLooper()) return;
                    if (!store.allowed("global")) return;
                    Object contents = owner(hook.thisObject);
                    if (contents != null) userscripts.onContentsVisible(contents);
                }
            });
        } catch (RuntimeException | LinkageError unavailable) {
            HookStatus.failed("script_visibility", unavailable);
            error("SCRIPT_VISIBILITY", unavailable);
        }
    }

    private synchronized void install(Class<?> type) {
        if (!hookAttempted.compareAndSet(false, true)) return;
        List<HookHandle> added = new ArrayList<>();
        List<String> addedIds = new ArrayList<>();
        ClassLoader loader = type.getClassLoader();
        resolvedStep("BOTTOM_BAR_STARTUP", () -> BottomBarStartup.install(application, loader));
        android.os.Handler main = new android.os.Handler(Looper.getMainLooper());
        store.onPageFeaturesChanged(() -> main.post(() -> syncPageHooks(type, main)));
        syncPageHooks(type, main);
        try {
            Class<?> page = Class.forName("org.chromium.content_public.browser.Page", false, loader);
            Method dom = HostReflection.declaredMethod(type, "documentLoadedInPrimaryMainFrame",
                    page, int.class, int.class, int.class);
            added.add(HookInstaller.method(dom, new HookInstaller.Callback("document_dom") {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable()) return;
                    int count = events.incrementAndGet();
                    if (count <= 10) log("DOM_CALLBACK count=" + count + " lifecycle=" + hook.args[3]);
                    if (((Integer) hook.args[3]) != ACTIVE) return;
                    if (Looper.myLooper() != Looper.getMainLooper()) {
                        log("SKIP_NOT_UI_THREAD");
                        return;
                    }
                    try {
                        inject(hook.thisObject, hook.args[0], (Integer) hook.args[1],
                                (Integer) hook.args[2]);
                    } catch (Throwable failure) {
                        error("INJECT", failure);
                    }
                }
            }));
            addedIds.add("document_dom");
            added.add(HookInstaller.method(HostReflection.declaredMethod(type, "primaryPageChanged", page), new HookInstaller.Callback("document_page") {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return;
                    try {
                        pendingDocuments.remove(hook.thisObject);
                        Object contents = owner(hook.thisObject);
                        if (contents != null) {
                            startupReload.pageChanged(contents, hook.args[0]);
                            ChromeNetworkPolicy.syncIfPending(store);
                            SearchEnginePolicy.finalizePendingResetIfNeeded();
                            ScriptEngine engine = engine(contents);
                            if (engine != null) engine.primaryPage(contents, hook.args[0]);
                        }
                    } catch (Throwable failure) { error("US_PAGE_CHANGED", failure); }
                }
            }));
            addedIds.add("document_page");
            log("HOOKS_READY loader=" + loader);
        } catch (Throwable failure) {
            for (HookHandle hook : added) {
                try { hook.unhook(); }
                catch (Throwable rollback) { error("HOOK_ROLLBACK", rollback); }
            }
            for (String id : addedIds) HookStatus.rolledBack(id, failure);
            HookStatus.unavailable(HookStatus.Group.PAGE, failure, false);
            error("HOOK_INSTALL", failure);
        }
        // Navigation tracking must not roll back the DOM and page callbacks if its signature changes.
        try {
            Class<?> navigation = Class.forName("org.chromium.content_public.browser.NavigationHandle", false, loader);
            HookInstaller.sharedMethod(HostReflection.declaredMethod(type, "didFinishNavigationInPrimaryMainFrame", navigation), new HookInstaller.Callback("document_navigation") {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return;
                    try {
                        Object contents = owner(hook.thisObject);
                        if (contents != null) {
                            ScriptEngine engine = engine(contents);
                            if (engine != null) engine.navigation(contents, hook.args[0]);
                        }
                    } catch (Throwable failure) { error("US_NAVIGATION", failure); }
                }
            });
        } catch (Exception | LinkageError failure) {
            HookStatus.failed("document_navigation", failure);
            error("NAVIGATION_HOOK", failure);
        }
        // System callbacks were registered in initializeHost; attach the split ClassLoader now.
        try {
            if (ui == null) {
                ui = new NativeScriptUi(loader, store, userscripts, adblock, moduleLog);
                application.registerActivityLifecycleCallbacks(ChromeUiHooks.installLifecycle(ui, userscripts, adblock));
            } else {
                ui.attachLoader(loader);
            }
            ChromeUiHooks.bindOptions(loader, ui, startupReload::downloadAllowed, startupReload::remainingMillis);
        } catch (Throwable failure) {
            HookStatus.unavailable(HookStatus.Group.SYSTEM, failure, false);
            error("UI_LIFECYCLE", failure);
        }
        ChromeHostResolver.prepare(application, loader, () -> {
            resolvedStep("BOTTOM_BAR_READY", BottomBarStartup::onHostReady);
            resolvedStep("STARTUP_READY", startupReload::onHostReady);
            resolvedStep("PLUS_HOMEPAGE", () -> PlusHomepage.sync(store));
            resolvedStep("NTP_GRID", () -> NtpGrid.install(loader));
            resolvedStep("SEARCH_ENGINES", () -> {
                SearchEnginePolicy.install(store, loader);
                SearchEnginePolicy.finalizePendingResetIfNeeded();
            });
            resolvedStep("NTP_SHORTCUTS", () -> NtpShortcutsPolicy.sync(store));
            resolvedStep("NETWORK_POLICY", () -> ChromeNetworkPolicy.installAndSync(loader, store, moduleLog));
            android.app.Activity resumed = ChromeUiHooks.lastResumedActivity();
            if (resumed != null) {
                resolvedStep("ADBLOCK_OBSERVE", () -> adblock.observeActivity(resumed));
                resolvedStep("SCRIPT_OBSERVE", () -> userscripts.observeActivity(resumed));
            }
            installUi(loader);
            ChromeHostResolver.resumeStartupInitialization();
            ChromeUiHooks.releaseStartupDraw();
            var pending = new java.util.HashMap<>(pendingDocuments);
            pendingDocuments.clear();
            for (var entry : pending.entrySet()) {
                PendingDocument document = entry.getValue();
                Object page = document.page().get();
                if (page != null) try { inject(entry.getKey(), page, document.process(), document.routing()); }
                catch (Throwable failure) { error("RESOLVED_DOCUMENT", failure); }
            }
            log("HOST_BINDINGS_READY module=" + BuildConfig.VERSION_NAME);
        });
    }

    private void resolvedStep(String step, Runnable task) {
        try { task.run(); } catch (Throwable failure) { error(step, failure); }
    }

    private void installUi(ClassLoader loader) {
        try {
            // Optional UI mappings must not undo compatible document hooks (or vice versa).
            if (ui == null) throw new IllegalStateException("UI initialization unavailable");
            ChromeUiHooks.install(loader, ui);
        } catch (Throwable failure) {
            for (HookStatus.Group group : ChromeUiHooks.GROUPS) HookStatus.unavailable(group, failure, false);
            error("UI_INSTALL", failure);
        }
    }

    private Object owner(Object observer) { return ChromeHostResolver.ready() ? ChromeHost.observerOwner(observer) : null; }

    private void inject(Object observer, Object page, int processId, int routingId) throws Exception {
        if (!ChromeHostResolver.ready()) {
            pendingDocuments.put(observer, new PendingDocument(new java.lang.ref.WeakReference<>(page), processId, routingId));
            return;
        }
        Object contents = owner(observer);
        if (contents == null || ChromeHost.destroyed(contents)) return;
        Object frame = ChromeHost.mainFrame(contents);
        if (frame == null || ChromeHost.nativePointer(frame) == 0 || !ChromeHost.matchesFrame(frame, processId, routingId)) return;
        String url = ChromeHost.frameUrl(frame);
        if (RemoteUrls.webUri(url) == null) return;
        // User-installed scripts share the verified main-frame execution path.
        try {
            ScriptEngine engine = engine(contents);
            if (engine != null) engine.document(contents, page, frame, url);
        } catch (Throwable failure) {
            error("US_DOCUMENT", failure);
        }
        try { startupReload.document(contents, page, frame, url); }
        catch (Exception failure) { error("STARTUP_RELOAD_DOCUMENT", failure); }
    }

    private ScriptEngine engine(Object contents) throws Exception {
        if (!ChromeHostResolver.ready()) return null;
        if (adblock != null) adblock.observe(contents);
        engines.put(contents, userscripts);
        return userscripts;
    }

    private void error(String stage, Throwable failure) {
        // Only process-wide initialization failures belong in persistent history.
        // Page callbacks may be incognito. Never feed storage errors back into the same writer.
        switch (stage) {
            case "ATTACH", "HOOK_INSTALL", "HOOK_ROLLBACK", "UI_LIFECYCLE", "UI_INSTALL",
                    "STARTUP_READY", "NETWORK_POLICY", "NTP_GRID", "NTP_SHORTCUTS", "PLUS_HOMEPAGE",
                    "SEARCH_ENGINES" ->
                    moduleLog.failure(ModuleLog.Source.MODULE, stage, stage, "", failure);
        }
        HookInstaller.error(failure);
        log("ERROR stage=" + stage + " type=" + failure.getClass().getName());
        // Stack frames aid mapping failures without exposing URLs or page content.
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().startsWith("io.github.chromix")) log("AT " + frame);
        }
    }

    private static void log(String message) {
        Log.i(TAG, message);
        HookInstaller.log(message);
    }
}
