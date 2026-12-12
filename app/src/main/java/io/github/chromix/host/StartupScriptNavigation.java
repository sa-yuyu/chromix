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

/** Prepare early scripts before the first external navigation. */
public final class StartupScriptNavigation {
    public interface Delegate {
        boolean isWebUrl(String url);
        boolean hasEarlyScript(String url);
        boolean earlyReady(Object contents);
        void launcherStart(Activity activity);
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
            delegate.launcherStart(activity);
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
        if (externalUrl == null) return;
        Class<?> tab = Class.forName("org.chromium.chrome.browser.tab.TabImpl", false, loader);
        String marker = "https://example.invalid/";
        Method getUrl = tab.getMethod("getUrl");
        Field visibleUrl = markedString(getUrl.getReturnType().getConstructor(String.class).newInstance(marker), marker);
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

    public static Field markedString(Object sample, String marker) throws ReflectiveOperationException {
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
