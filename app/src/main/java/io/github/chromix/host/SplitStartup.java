// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.app.Activity;
import android.app.Application;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import java.util.function.Consumer;

import io.github.libxposed.api.XposedInterface.HookHandle;

/** Main-thread startup only. Hooking ClassLoader can recurse inside the framework's JNI dispatch. */
public final class SplitStartup implements Application.ActivityLifecycleCallbacks {
    private final Application app;
    private final String name;
    private final Consumer<Class<?>> install;
    private HookHandle createHook;
    private int attempts;
    private boolean finished;

    private SplitStartup(Application app, String name, Consumer<Class<?>> install) {
        this.app = app;
        this.name = name;
        this.install = install;
    }

    public static void resolve(Application app, String name, Consumer<Class<?>> install) {
        Class<?> type = lookup(name, app.getClassLoader());
        if (type != null) {
            HookStatus.removed("loader");
            install.accept(type);
            return;
        }
        new SplitStartup(app, name, install).watch();
    }

    private static Class<?> lookup(String name, ClassLoader loader) {
        try { return HostReflection.findClassIfExists(name, loader); }
        catch (RuntimeException | LinkageError failure) {
            HookInstaller.log("SPLIT_LOOKUP " + failure.getClass().getSimpleName());
            return null;
        }
    }

    private void watch() {
        app.registerActivityLifecycleCallbacks(this);
        try {
            // Hook the effective override, not super.onCreate() inside Chrome's split preloader.
            createHook = HookInstaller.method(HostReflection.publicMethod(app.getClass(), "onCreate"),
                    new HookInstaller.Callback("loader") {
                        @Override protected void afterCall(HookInstaller.Call call) {
                            if (call.thisObject != app || finished) return;
                            removeCreateHook();
                            if (!call.hasThrowable()) resolveAfterCreate();
                        }
                    });
        } catch (Throwable failure) {
            HookStatus.failed("loader", failure); // Activity fallback remains registered.
        }
    }

    private void removeCreateHook() {
        HookHandle handle = createHook;
        createHook = null;
        if (handle != null) {
            try { handle.unhook(); }
            catch (Throwable failure) { HookStatus.error("loader", failure); }
        }
    }

    private void resolveAfterCreate() {
        Class<?> type = lookup(name, app.getClassLoader());
        if (type != null) finish(type, "application");
    }

    private void retry(Activity activity) {
        if (finished || activity.getApplication() != app) return;
        Class<?> type = null;
        try {
            ClassLoader loader = activity.getClassLoader();
            type = lookup(name, loader);
            if (type == null) {
                ClassLoader split = activity.createContextForSplit("chrome").getClassLoader();
                if (split != loader) type = lookup(name, split);
            }
        } catch (PackageManager.NameNotFoundException | RuntimeException | LinkageError failure) {
            HookInstaller.log("SPLIT_LOOKUP " + failure.getClass().getSimpleName());
        }
        if (type != null || ++attempts >= 2) finish(type, "activity");
    }

    private void finish(Class<?> type, String stage) {
        finished = true;
        removeCreateHook();
        app.unregisterActivityLifecycleCallbacks(this);
        if (type == null) {
            ClassNotFoundException failure = new ClassNotFoundException(name);
            HookStatus.failed("loader", failure);
            HookStatus.unavailable(HookStatus.Group.PAGE, failure, false);
            return;
        }
        HookStatus.removed("loader");
        HookInstaller.log("SPLIT_READY stage=" + stage);
        try { install.accept(type); }
        catch (Throwable failure) { HookStatus.unavailable(HookStatus.Group.PAGE, failure, false); }
    }

    @Override public void onActivityPreCreated(Activity activity, Bundle state) { retry(activity); }
    @Override public void onActivityCreated(Activity activity, Bundle state) {
        if (Build.VERSION.SDK_INT < 29) retry(activity);
    }
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityResumed(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
