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

import io.github.chromix.ui.HomepagePlaceholder;
import io.github.libxposed.api.XposedInterface.HookHandle;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.IdentityHashMap;

/** Prepare early scripts and their companion filter before a new tab's first navigation. */
public final class StartupScriptNavigation {
    public interface Delegate {
        boolean isWebUrl(String url);
        boolean hasEarlyScript(String url);
        boolean earlyReady(Object contents);
        boolean needsFilter(String url);
        boolean filterReady(Object contents);
        boolean canWaitForFilter(Object contents, String url, boolean observed);
        void launcherStart(Activity activity);
        default boolean startupNewTabEnabled() { return true; }
        default boolean incognitoScriptsEnabled() { return false; }
        default boolean incognitoFilterEnabled() { return false; }
        default void coldLauncherStart(Activity activity) {}
        default String popupScript(Object opener, String url) { return null; }
        void prepareNavigation(Object contents, int tabId, long deadline, boolean early, boolean filter, String url);
    }

    static boolean allowEarly(Delegate delegate, boolean incognito, String url) {
        return (!incognito || delegate.incognitoScriptsEnabled()) && delegate.hasEarlyScript(url);
    }

    static boolean allowFilter(Delegate delegate, boolean incognito, String url) {
        return (!incognito || delegate.incognitoFilterEnabled()) && delegate.needsFilter(url);
    }

    private final Delegate delegate;
    private final Handler main = new Handler(Looper.getMainLooper());
    static final long WAIT_MS = 1800;
    private static final long FILTER_WAIT_MS = 600;
    private static final int LAUNCH_FROM_LONGPRESS_BACKGROUND = 5;
    // Main thread only. A second navigation supersedes just its own tab's wait.
    private final IdentityHashMap<Object, PendingLoad> pending = new IdentityHashMap<>();
    private PendingLoad replaying;
    private final long expires = SystemClock.uptimeMillis() + 5000;
    private HookHandle viewHook;
    private boolean loadInstalled;
    private CreatedWindowNavigation createdWindows;
    private Runnable unregisterLaunchCallback;
    static final class ColdStart {
        private boolean sawActivity;
        private boolean settled;

        boolean begin(boolean hasSavedState, Runnable onSkipped) {
            boolean cold = !sawActivity && !hasSavedState;
            sawActivity = true;
            if (cold) settled = true;
            else retire(onSkipped);
            return cold;
        }

        void retire(Runnable onSkipped) {
            if (settled) return;
            settled = true;
            onSkipped.run();
        }
    }

    static void retireStartupNewTab(Delegate delegate) {
        if (delegate.startupNewTabEnabled()) HookStatus.removed(StartupNewTab.ID);
        else HookStatus.disabled(StartupNewTab.ID);
    }

    private final ColdStart coldStart = new ColdStart();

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
        if (handle != null) {
            viewHook = null;
            try { handle.unhook(); } catch (Throwable ignored) { }
            HookStatus.removed("startup_view");
        }
        coldStart.retire(() -> retireStartupNewTab(delegate));
    }

    public void watchLaunch(Application app) {
        main.postAtTime(this::retireViewHook, expires);
        if (Build.VERSION.SDK_INT >= 29) {
            Application.ActivityLifecycleCallbacks listener = new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityPreCreated(Activity activity, Bundle state) { onLaunch(activity, state); }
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
                        onLaunch((Activity) call.args[0], (Bundle) call.args[1]);
                    }
                });
    }

    private synchronized void onLaunch(Activity activity, Bundle state) {
        if (SystemClock.uptimeMillis() >= expires) return;
        boolean cold = coldStart.begin(state != null, () -> retireStartupNewTab(delegate));
        Intent intent = activity.getIntent();
        if (cold && (intent == null || !Intent.ACTION_MAIN.equals(intent.getAction())
                || !intent.hasCategory(Intent.CATEGORY_LAUNCHER))) delegate.coldLauncherStart(activity);
        if (intent == null) return;
        if (Intent.ACTION_MAIN.equals(intent.getAction()) && intent.hasCategory(Intent.CATEGORY_LAUNCHER)) {
            delegate.launcherStart(activity);
            retireViewHook();
            if (cold) delegate.coldLauncherStart(activity);
            return;
        }
        if (!Intent.ACTION_VIEW.equals(intent.getAction())) return;
        String address = intent.getDataString();
        if (!delegate.isWebUrl(address)) return;
        try {
            if (!delegate.hasEarlyScript(address) && !delegate.needsFilter(address)) return;
            if (!loadInstalled) install(activity.createContextForSplit("chrome").getClassLoader());
        } catch (Exception | LinkageError failure) {
            // If the split isn't ready yet, install() retries with the observer's loader.
            HookInstaller.log("STARTUP_NAVIGATION " + failure.getClass().getSimpleName());
        } finally {
            retireViewHook();
        }
    }

    public synchronized boolean disableWhenIdle() {
        // Keep the original owner until every deferred navigation has resumed or been superseded.
        if (!pending.isEmpty() || replaying != null || (createdWindows != null && createdWindows.busy())) return false;
        HookInstaller.disable("created_window");
        HookInstaller.disable("created_window_resume");
        HookInstaller.disable("startup_tab_load");
        createdWindows = null;
        loadInstalled = false;
        return true;
    }

    public synchronized void install(ClassLoader loader) throws Exception {
        if (loadInstalled) return;
        Class<?> tab = Class.forName("org.chromium.chrome.browser.tab.TabImpl", false, loader);
        String marker = "https://example.invalid/";
        Method getUrl = HostReflection.publicMethod(tab, "getUrl");
        Field visibleUrl = markedString(HostReflection.constructor(getUrl.getReturnType(), true, String.class).newInstance(marker), marker);
        Class<?> params = Class.forName("org.chromium.content_public.browser.LoadUrlParams", false, loader);
        Class<?> navigation = Class.forName("org.chromium.content_public.browser.NavigationHandle", false, loader);
        Method load = null;
        for (Method method : HostReflection.declaredMethods(tab, "")) {
            if (method.getParameterCount() != 1 || method.getParameterTypes()[0] != params
                    || Modifier.isStatic(method.getModifiers())) continue;
            try { HostReflection.constructor(method.getReturnType(), false, int.class, navigation); }
            catch (NoSuchMethodException other) { continue; }
            if (load != null) throw new NoSuchMethodException("Ambiguous tab load");
            load = method;
        }
        if (load == null) throw new NoSuchMethodException("Tab load");
        Method loadUrl = load;
        loadUrl.setAccessible(true);
        // Identify the URL by the public constructor contract, without using an obfuscated name.
        Constructor<?> newLoad = HostReflection.constructor(params, true, String.class, int.class);
        Object sample = newLoad.newInstance(marker, 0);
        Field url = markedString(sample, marker);
        HookInstaller.optionalMethod(loadUrl, new HookInstaller.Callback("startup_tab_load") {
            @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Object tab = call.thisObject;
                Object arguments = call.args[0];
                if (replaying != null && replaying.tab == tab && replaying.arguments == arguments) return;
                if (createdWindows != null) createdWindows.onLoad(tab, arguments);
                PendingLoad old = pending.remove(tab);
                if (old != null) main.removeCallbacks(old);
                if (!"".equals(visibleUrl.get(getUrl.invoke(tab)))) return;
                String address = (String) url.get(arguments);
                if (!delegate.isWebUrl(address)) return;
                boolean incognitoTab = (boolean) HostReflection.callMethod(tab, "isIncognito");
                if (incognitoTab && !delegate.incognitoScriptsEnabled() && !delegate.incognitoFilterEnabled()) return;
                Object contents = HostReflection.callMethod(tab, "getWebContents");
                if (contents == null) return;
                boolean incognito = incognitoTab || ChromeHost.incognito(contents);
                boolean early = allowEarly(delegate, incognito, address);
                boolean filter = allowFilter(delegate, incognito, address);
                if (!early && !filter) return;
                if (NavigationReadiness.check(early, () -> delegate.earlyReady(contents),
                        filter, () -> delegate.filterReady(contents)) == NavigationReadiness.READY) return;
                if (!early) {
                    int launchType = -1;
                    try { launchType = (Integer) HostReflection.callMethod(tab, "getLaunchType"); }
                    catch (RuntimeException | LinkageError ignored) { }
                    if (launchType == LAUNCH_FROM_LONGPRESS_BACKGROUND
                            || !delegate.canWaitForFilter(contents, address, false) || FILTER_WAIT_MS <= 0) {
                        delegate.prepareNavigation(contents, ChromeHost.tabId(tab), 0L, false, true, address);
                        return;
                    }
                }

                // A spare renderer can defer CDP enable until a document commits. Only create
                // a real warmup document when the replay can replace its history entry.
                Field replace = null;
                if (ChromeHostResolver.ready()) {
                    try { replace = ChromeHostResolver.requireField("replace_warmup_entry"); }
                    catch (IllegalStateException ignored) { /* Use the non-committing warmup. */ }
                }
                Object warmup = newLoad.newInstance(replace == null ? "javascript:void(0)" : "about:blank", 0);
                PendingLoad task = new PendingLoad(tab, contents, arguments, loadUrl, getUrl, visibleUrl,
                        address, early, filter, early ? WAIT_MS : FILTER_WAIT_MS, replace);
                if (early) {
                    try {
                        HomepagePlaceholder.watch(ChromeHost.activity(contents), tab, task.waitMs);
                    } catch (Exception | LinkageError ignored) {
                        // Missing host UI must not interfere with script registration or navigation.
                    }
                }
                PlusHomepage.onNavigationDeferred(tab, address, task.waitMs);
                pending.put(tab, task);
                if (!main.post(task)) {
                    pending.remove(tab);
                    return;
                }
                call.args[0] = warmup;
            }
        });
        loadInstalled = true;
        try {
            createdWindows = new CreatedWindowNavigation(delegate, main, loadUrl, newLoad, getUrl, visibleUrl);
            createdWindows.install(loader);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            HookInstaller.disable("created_window_resume");
            HookInstaller.disable("created_window");
            HookStatus.failed("created_window_resume", unavailable);
            HookStatus.failed("created_window", unavailable);
            HookInstaller.log("CREATED_WINDOW_UNAVAILABLE " + unavailable.getClass().getSimpleName());
        }
    }

    static boolean markReplacement(Field field, Object arguments) {
        if (field == null) return true;
        try {
            field.setBoolean(arguments, true);
            return true;
        } catch (IllegalAccessException | RuntimeException | LinkageError unavailable) {
            // The original load must still run even when Chrome rejects the optional flag.
            return false;
        }
    }

    public void onReady(Object contents) {
        if (createdWindows != null && contents != null) createdWindows.onReady(contents);
        if (pending.isEmpty()) return;
        for (PendingLoad task : new ArrayList<>(pending.values())) {
            if (task.contents == contents) task.run();
        }
    }

    public void onBridgePrepared() {
        if (createdWindows != null) createdWindows.onReady(null);
        for (PendingLoad task : new ArrayList<>(pending.values())) task.run();
    }

    private final class PendingLoad implements Runnable {
        final Object tab, contents, arguments;
        final Method loadUrl, getUrl;
        final Field visibleUrl, replace;
        final String address;
        final boolean early, filter;
        final long waitMs;
        final long start = SystemClock.uptimeMillis();
        boolean preparing;

        PendingLoad(Object tab, Object contents, Object arguments, Method loadUrl, Method getUrl, Field visibleUrl,
                    String address, boolean early, boolean filter, long waitMs, Field replace) {
            this.replace = replace;
            this.address = address;
            this.early = early;
            this.filter = filter;
            this.waitMs = waitMs;
            this.tab = tab;
            this.contents = contents;
            this.arguments = arguments;
            this.loadUrl = loadUrl;
            this.getUrl = getUrl;
            this.visibleUrl = visibleUrl;
        }

        @Override public void run() {
            if (pending.get(tab) != this) return;
            boolean ready = false;
            try {
                if (ScriptBrowser.closed(tab) || HostReflection.callMethod(tab, "getWebContents") != contents
                        || ChromeHost.destroyed(contents)) {
                    cancel();
                    return;
                }
                String visible = (String) visibleUrl.get(getUrl.invoke(tab));
                if (!"".equals(visible) && !"about:blank".equals(visible)) {
                    cancel();
                    return;
                }
                long deadline = start + waitMs;
                if (!preparing && SystemClock.uptimeMillis() < deadline) {
                    preparing = true;
                    main.postAtTime(this, deadline);
                    delegate.prepareNavigation(contents, ChromeHost.tabId(tab), deadline, early, filter, address);
                }
                boolean hiddenFilterOnly = !early && (boolean) HostReflection.callMethod(tab, "isHidden");
                NavigationReadiness state = NavigationReadiness.afterWarmup(delegate, contents, early, filter);
                ready = state == NavigationReadiness.READY;
                if (state.shouldWait(() -> !hiddenFilterOnly && delegate.canWaitForFilter(contents, address, preparing))
                        && SystemClock.uptimeMillis() < deadline) return;
            } catch (Exception | LinkageError failure) {
                HookInstaller.log("STARTUP_PREPARE " + failure.getClass().getSimpleName());
            }
            if (pending.get(tab) != this) return;
            cancel();
            HookInstaller.log("STARTUP_NAVIGATION ready=" + ready + " waitMs=" + (SystemClock.uptimeMillis() - start));
            PendingLoad previous = replaying;
            replaying = this;
            try {
                if (!markReplacement(replace, arguments)) HookInstaller.log("STARTUP_REPLACE_UNAVAILABLE");
                loadUrl.invoke(tab, arguments);
            }
            catch (ReflectiveOperationException | RuntimeException failure) {
                HookInstaller.log("STARTUP_LOAD " + failure.getClass().getSimpleName());
            } finally { replaying = previous; }
        }

        private void cancel() {
            if (pending.get(tab) == this) pending.remove(tab);
            main.removeCallbacks(this);
        }
    }

    public static Field markedString(Object sample, String marker) throws ReflectiveOperationException {
        Field match = null;
        for (Field field : HostReflection.stringFields(sample.getClass())) {
            if (!marker.equals(field.get(sample))) continue;
            if (match != null) throw new NoSuchFieldException("Ambiguous URL field");
            match = field;
        }
        if (match == null) throw new NoSuchFieldException("Missing URL field");
        return match;
    }
}
