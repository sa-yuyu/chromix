package io.github.chromix.host;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import io.github.libxposed.api.XposedInterface.HookHandle;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/** Defer one incoming VIEW load while its new tab becomes available for registration. */
public final class StartupScriptNavigation {
    public interface Delegate {
        boolean isWebUrl(String url);
        boolean hasDocumentStartScript(String url);
        boolean earlyReady(Object contents);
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

    public StartupScriptNavigation(Delegate delegate) {
        this.delegate = delegate;
    }

    private synchronized void retireViewHook() {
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

    public void watchLaunch() {
        main.postAtTime(() -> {
            synchronized (this) {
                externalUrl = null;
                retireViewHook();
                if (pendingTab == null) retireLoadHook();
            }
        }, expires);
        viewHook = HookInstaller.find(Instrumentation.class, "callActivityOnCreate", Activity.class, Bundle.class,
                new HookInstaller.Callback("startup_view") {
                    @Override protected void beforeCall(HookInstaller.Call call) {
                        if (started || SystemClock.uptimeMillis() >= expires) {
                            retireViewHook();
                            return;
                        }
                        Activity activity = (Activity) call.args[0];
                        Intent intent = activity.getIntent();
                        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                                && delegate.isWebUrl(intent.getDataString())) {
                            externalUrl = intent.getDataString();
                            try { install(activity.createContextForSplit("chrome").getClassLoader()); }
                            catch (Exception | LinkageError ignored) { /* Retry when the WebContents observer loads. */ }
                            retireViewHook();
                        }
                    }
                });
    }

    public synchronized void install(ClassLoader loader) throws Exception {
        if (installed) return;
        if ((started || SystemClock.uptimeMillis() >= expires) && pendingTab == null) {
            installed = true;
            HookStatus.removed("startup_tab_load");
            return;
        }
        Class<?> tab = Class.forName("org.chromium.chrome.browser.tab.TabImpl", false, loader);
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
        String marker = "https://example.invalid/";
        Constructor<?> newLoad = params.getConstructor(String.class, int.class);
        Object sample = newLoad.newInstance(marker, 0);
        Field url = markedString(sample, marker);
        Method getUrl = tab.getMethod("getUrl");
        Field visibleUrl = markedString(getUrl.getReturnType().getConstructor(String.class).newInstance(marker), marker);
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
                        || !delegate.hasDocumentStartScript(address)) {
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
