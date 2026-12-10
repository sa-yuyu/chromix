package io.github.chromix.host;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import io.github.libxposed.api.XposedInterface.HookHandle;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.CompletableFuture;

/** Prepare early scripts before the first external navigation or launcher tab restore. */
public final class StartupScriptNavigation {
    public interface Delegate {
        boolean isWebUrl(String url);
        boolean hasEarlyScript(String url);
        boolean earlyReady(Object contents);
        boolean needsRestoreFilter(String url);
        CompletableFuture<Boolean> prepareRestoreFilter(Object contents, int tabId, String url, long deadline);
        void prepareNavigation(Object contents, int tabId, long deadline);
    }

    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile String externalUrl;
    private final long expires = SystemClock.uptimeMillis() + 5000;
    private volatile Object pendingTab;
    private volatile boolean started;
    private boolean installed;
    private HookHandle viewHook;
    private HookHandle loadHook;
    private Runnable unregisterLaunchCallback;
    private ClassLoader observerLoader;
    private boolean launcher;
    private Runnable restoreWhenIndexed;
    private Object restoreContents;
    private Runnable restoreResume;
    private boolean waitForScripts;
    private CompletableFuture<Boolean> restoreFilter;

    public StartupScriptNavigation(Delegate delegate) {
        this.delegate = delegate;
    }

    private synchronized void retireViewHook() {
        if (unregisterLaunchCallback != null) {
            unregisterLaunchCallback.run();
            unregisterLaunchCallback = null;
            HookStatus.removed("startup_view");
        }
        HookHandle handle = viewHook;
        if (handle == null) return;
        viewHook = null;
        try { handle.unhook(); } catch (Throwable ignored) { }
        HookStatus.removed("startup_view");
    }

    private synchronized void retireLoadHook() {
        HookHandle handle = loadHook;
        if (handle == null) return;
        loadHook = null;
        try { handle.unhook(); } catch (Throwable ignored) { }
        HookStatus.removed("startup_tab_load");
    }

    private synchronized void retireAll() {
        retireViewHook();
        retireLoadHook();
    }

    public void watchLaunch(Application app) {
        main.postAtTime(() -> {
            synchronized (this) {
                externalUrl = null;
                retireViewHook();
                if (pendingTab == null) retireLoadHook();
                if (!installed) HookStatus.removed("startup_tab_load");
            }
        }, expires);
        if (Build.VERSION.SDK_INT >= 29) {
            Application.ActivityLifecycleCallbacks listener = new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityPreCreated(Activity activity, Bundle state) { onLaunch(activity); }
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
                @Override public void onActivityDestroyed(Activity a) {}
            };
            app.registerActivityLifecycleCallbacks(listener);
            unregisterLaunchCallback = () -> app.unregisterActivityLifecycleCallbacks(listener);
            return;
        }
        viewHook = HookInstaller.find(Instrumentation.class, "callActivityOnCreate", Activity.class, Bundle.class,
                new HookInstaller.Callback("startup_view") {
                    @Override protected void beforeCall(HookInstaller.Call call) {
                        onLaunch((Activity) call.args[0]);
                    }
                });
    }

    private synchronized void onLaunch(Activity activity) {
        if (started || SystemClock.uptimeMillis() >= expires) return;
        Intent intent = activity.getIntent();
        if (intent == null) return;
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            launcher = true;
            try { install(observerLoader != null ? observerLoader : activity.createContextForSplit("chrome").getClassLoader()); }
            catch (Exception | LinkageError unavailable) { HookInstaller.log("STARTUP_RESTORE " + unavailable.getClass().getSimpleName()); }
            retireViewHook();
            return;
        }
        if (!Intent.ACTION_VIEW.equals(intent.getAction())) return;
        String address = intent.getDataString();
        if (!delegate.isWebUrl(address)) return;
        try {
            if (!delegate.hasEarlyScript(address)) return;
            externalUrl = address;
            install(observerLoader != null ? observerLoader : activity.createContextForSplit("chrome").getClassLoader());
        } catch (Exception | LinkageError failure) {
            // If the split isn't ready yet, install() retries with the observer's loader.
            HookInstaller.log("STARTUP_NAVIGATION " + failure.getClass().getSimpleName());
        } finally {
            retireViewHook();
        }
    }

    public synchronized void install(ClassLoader loader) throws Exception {
        if (installed) return;
        if ((started || SystemClock.uptimeMillis() >= expires) && pendingTab == null) {
            installed = true;
            HookStatus.removed("startup_tab_load");
            return;
        }
        observerLoader = loader;
        if (!launcher && externalUrl == null) return;
        Class<?> tab = Class.forName("org.chromium.chrome.browser.tab.TabImpl", false, loader);
        String marker = "https://example.invalid/";
        Method getUrl = tab.getMethod("getUrl");
        Field visibleUrl = markedString(getUrl.getReturnType().getConstructor(String.class).newInstance(marker), marker);
        if (launcher) {
            installRestore(tab, getUrl, visibleUrl);
            installed = true;
            return;
        }
        Class<?> params = Class.forName("org.chromium.content_public.browser.LoadUrlParams", false, loader);
        Class<?> navigation = Class.forName("org.chromium.content_public.browser.NavigationHandle", false, loader);
        Method load = null;
        for (Method method : tab.getDeclaredMethods()) {
            if (method.getParameterCount() != 1 || method.getParameterTypes()[0] != params
                    || Modifier.isStatic(method.getModifiers())) continue;
            try { method.getReturnType().getDeclaredConstructor(int.class, navigation); }
            catch (NoSuchMethodException other) { continue; }
            if (load != null) throw new NoSuchMethodException("Ambiguous tab load");
            load = method;
        }
        if (load == null) throw new NoSuchMethodException("Tab load");
        Method loadUrl = load;
        loadUrl.setAccessible(true);
        // Identify the URL by the public constructor contract, without using an obfuscated name.
        Constructor<?> newLoad = params.getConstructor(String.class, int.class);
        Object sample = newLoad.newInstance(marker, 0);
        Field url = markedString(sample, marker);
        loadHook = HookInstaller.method(loadUrl, new HookInstaller.Callback("startup_tab_load") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Object tab = call.thisObject;
                if (pendingTab == tab) {
                    pendingTab = null; // A newer load supersedes the pending navigation.
                    retireAll();
                }
                if (started || externalUrl == null || SystemClock.uptimeMillis() > expires) {
                    if (pendingTab == null) retireAll();
                    return;
                }
                String address = (String) url.get(call.args[0]);
                if (!externalUrl.equals(address)) return;
                started = true;
                externalUrl = null;
                retireViewHook();
                if ((boolean) HostReflection.callMethod(tab, "isIncognito")
                        || !delegate.hasEarlyScript(address)) {
                    retireLoadHook();
                    return;
                }
                if (!"".equals(visibleUrl.get(getUrl.invoke(tab)))) {
                    retireLoadHook();
                    return;
                }
                Object contents = HostReflection.callMethod(tab, "getWebContents");
                if (contents == null || ChromeHost.incognito(contents) || delegate.earlyReady(contents)) {
                    retireLoadHook();
                    return;
                }
                Object arguments = call.args[0];
                int tabId = ChromeHost.tabId(tab);
                // Start the initial empty document's renderer without committing a history entry.
                Object warmup = newLoad.newInstance("javascript:void(0)", 0);
                long deadline = SystemClock.uptimeMillis() + 1800;
                pendingTab = tab;
                main.post(new Runnable() {
                    @Override public void run() {
                        if (pendingTab != tab) return;
                        boolean ready = false;
                        try {
                            if (ScriptBrowser.closed(tab) || HostReflection.callMethod(tab, "getWebContents") != contents) {
                                pendingTab = null;
                                retireAll();
                                return;
                            }
                            String visible = (String) visibleUrl.get(getUrl.invoke(tab));
                            if (!visible.isEmpty() && !visible.equals("about:blank")) {
                                pendingTab = null;
                                retireAll();
                                return;
                            }
                            delegate.prepareNavigation(contents, tabId, deadline);
                            ready = delegate.earlyReady(contents) && !NativeDevToolsBridge.isPreparing();
                            if (!ready && SystemClock.uptimeMillis() < deadline) {
                                main.postDelayed(this, 20);
                                return;
                            }
                        } catch (ReflectiveOperationException | RuntimeException failure) {
                            HookInstaller.log("STARTUP_PREPARE " + failure.getClass().getSimpleName());
                        }
                        pendingTab = null;
                        retireAll();
                        HookInstaller.log("STARTUP_NAVIGATION ready=" + ready);
                        try { loadUrl.invoke(tab, arguments); }
                        catch (ReflectiveOperationException failure) { HookInstaller.log("STARTUP_LOAD " + failure.getClass().getSimpleName()); }
                    }
                });
                call.args[0] = warmup;
            }
        });
        installed = true;
    }

    private void installRestore(Class<?> tabType, Method getUrl, Field spec) throws ReflectiveOperationException {
        Method load = tabType.getDeclaredMethod("loadIfNeeded", boolean.class);
        if (load.getReturnType() != boolean.class) throw new NoSuchMethodException("loadIfNeeded");
        loadHook = HookInstaller.method(load, new HookInstaller.Callback("startup_tab_load") {
            private boolean forceSize;
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Object tab = call.thisObject;
                if (pendingTab == tab) {
                    forceSize |= (boolean) call.args[0];
                    call.setResult(true);
                    return;
                }
                if (started || SystemClock.uptimeMillis() >= expires
                        || (boolean) HostReflection.callMethod(tab, "isIncognito")
                        || (boolean) HostReflection.callMethod(tab, "isHidden")
                        || !(boolean) HostReflection.callMethod(tab, "isFrozen")) return;
                if (ChromeHostResolver.ready() && !restoreBindingsAvailable()) return;
                String url = (String) spec.get(getUrl.invoke(tab));
                if (!delegate.isWebUrl(url)) return;
                waitForScripts = delegate.hasEarlyScript(url);
                boolean filter = delegate.needsRestoreFilter(url);
                if (!waitForScripts && !filter) return;
                started = true;
                pendingTab = tab;
                forceSize = (boolean) call.args[0];
                long start = SystemClock.uptimeMillis();
                long deadline = start + 1800;
                // show() may start a native history load if it sees unfrozen WebContents.
                // Let it return before Chrome creates this tab's WebContents.
                Runnable run = () -> {
                    restoreWhenIndexed = null;
                    pendingTab = null;
                    retireLoadHook();
                    HookHandle handle = null;
                    try {
                        if (ScriptBrowser.closed(tab) || (boolean) HostReflection.callMethod(tab, "isHidden")
                                || !url.equals(spec.get(getUrl.invoke(tab)))) return;
                        long indexedAt = SystemClock.uptimeMillis();
                        boolean indexed = restoreBindingsAvailable();
                        HookInstaller.log("STARTUP_RESTORE_INDEX ready=" + indexed + " waitMs=" + (indexedAt - start));
                        if (indexedAt < deadline && indexed) {
                            try { handle = deferControllerLoad(tab, getUrl, spec, url, deadline, filter); }
                            catch (RuntimeException | LinkageError failure) {
                                HookInstaller.log("STARTUP_RESTORE_HOOK " + failure.getClass().getSimpleName());
                            }
                        }
                        load.invoke(tab, forceSize);
                    } catch (ReflectiveOperationException | RuntimeException failure) {
                        HookInstaller.log("STARTUP_RESTORE_TAB " + failure.getClass().getSimpleName());
                    } finally {
                        if (handle != null) handle.unhook();
                    }
                };
                if (ChromeHostResolver.ready()) main.post(run);
                else {
                    restoreWhenIndexed = run;
                    main.postAtTime(run, deadline);
                }
                call.setResult(true);
            }
        });
    }

    private static boolean restoreBindingsAvailable() {
        return ChromeHostResolver.has("restore_controller_load") && ChromeHostResolver.has("contents_controller")
                && ChromeHostResolver.has("contents_warm_renderer");
    }

    public void onHostResolved() {
        Runnable run = restoreWhenIndexed;
        if (run != null) {
            main.removeCallbacks(run);
            main.post(run);
        }
    }

    private HookHandle deferControllerLoad(Object tab, Method getUrl, Field spec, String url, long deadline, boolean filter) {
        Method restore = ChromeHostResolver.require("restore_controller_load");
        return HookInstaller.method(restore, new HookInstaller.Callback("startup_tab_load") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Object controller = call.thisObject;
                Object contents = HostReflection.callMethod(tab, "getWebContents");
                if (contents == null || controller != ChromeHostResolver.call("contents_controller", contents)) return;
                if (restoreResume != null) {
                    call.setResult(null);
                    return;
                }
                if (ChromeHost.incognito(contents) || (!filter && delegate.earlyReady(contents))) return;
                long prepareStart = SystemClock.uptimeMillis();
                ChromeHostResolver.call("contents_warm_renderer", contents, "void 0");
                int tabId = ChromeHost.tabId(tab);
                if (waitForScripts) delegate.prepareNavigation(contents, tabId, deadline);
                if (filter) restoreFilter = delegate.prepareRestoreFilter(contents, tabId, url, deadline);
                if (restoreReady(contents)) return;
                Object initialSelection = selectedTab(contents);
                Runnable resume = () -> {
                    restoreContents = null;
                    restoreResume = null;
                    try {
                        if (ScriptBrowser.closed(tab) || (boolean) HostReflection.callMethod(tab, "isHidden")
                                || contents != HostReflection.callMethod(tab, "getWebContents")
                                || !url.equals(spec.get(getUrl.invoke(tab)))) return;
                        Object selected = selectedTab(contents);
                        if (selected != null && selected != tab && selected != initialSelection) return;
                        // Chrome rechecks whether the history entry still needs loading.
                        HookInstaller.log("STARTUP_RESTORE tab=" + tabId + " ready=" + restoreReady(contents)
                                + " waitMs=" + (SystemClock.uptimeMillis() - prepareStart));
                        restore.invoke(controller);
                    } catch (ReflectiveOperationException | RuntimeException failure) {
                        HookInstaller.log("STARTUP_RESTORE_LOAD " + failure.getClass().getSimpleName());
                    } finally {
                        if (restoreFilter != null) restoreFilter.cancel(false);
                        restoreFilter = null;
                    }
                };
                if (!main.postAtTime(resume, deadline)) return;
                restoreContents = contents;
                restoreResume = resume;
                if (restoreFilter != null) restoreFilter.thenAccept(ok -> {
                    if (ok) main.post(() -> onEarlyConnected(contents));
                });
                call.setResult(null);
            }
        });
    }

    public void onEarlyConnected(Object contents) {
        Runnable resume = restoreResume;
        if (resume == null || restoreContents != contents || !restoreReady(contents)) return;
        main.removeCallbacks(resume);
        resume.run();
    }

    private boolean restoreReady(Object contents) {
        return (!waitForScripts || delegate.earlyReady(contents))
                && (restoreFilter == null || restoreFilter.getNow(false));
    }

    private static Object selectedTab(Object contents) {
        try { return ChromeHost.activeTab(ChromeHost.activity(contents)); }
        catch (Exception unavailable) { return null; }
    }

    static Field markedString(Object sample, String marker) throws ReflectiveOperationException {
        Field match = null;
        for (Field field : sample.getClass().getDeclaredFields()) {
            if (field.getType() != String.class || Modifier.isStatic(field.getModifiers())) continue;
            field.setAccessible(true);
            if (!marker.equals(field.get(sample))) continue;
            if (match != null) throw new NoSuchFieldException("Ambiguous URL field");
            match = field;
        }
        if (match == null) throw new NoSuchFieldException("Missing URL field");
        return match;
    }
}
