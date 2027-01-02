// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import io.github.chromix.core.ReloadWorkers;
import io.github.libxposed.api.XposedInterface.HookHandle;

import java.lang.ref.WeakReference;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/** One resolver generation. Main thread owns the hook and all deferred notifications. */
final class StartupInitialization implements Runnable {
    static final String ID = "startup_first_draw";
    private volatile ChromeDexIndex.Member candidate;
    private boolean attempted;
    private boolean fallbackLogged;
    private final Handler main;
    private Pending pending;
    private HookHandle handle;

    StartupInitialization(Handler main) {
        this.main = main;
    }

    // No host class loading during attach. Publish only the descriptor, never the DEX.
    void prefetch(Context context) {
        ReloadWorkers.thread(() -> {
            try {
                HookCache cache = HookCache.open(context);
                if (cache.current() != null) return;
                ChromeHostResolver.markColdStartup(context);
                HostScanTiming.startup("lookup");
                candidate = ChromeDexFirstDraw.locate(cache.apks);
                HostScanTiming.startup("found");
            } catch (Exception | LinkageError unavailable) {
                HookInstaller.log("STARTUP_FIRST_DRAW_UNAVAILABLE type=" + unavailable.getClass().getName());
                HostScanTiming.startup("unavailable");
            }
        }, "Chrome-first-draw").start();
    }

    // Called from onActivityResumed, before traversal. Pick a single strategy for this launch.
    void install(Class<?> tab, long until) {
        if (attempted) return;
        var member = candidate;
        if (SystemClock.uptimeMillis() >= until) {
            attempted = true;
            if (!fallbackLogged) {
                fallbackLogged = true;
                HostScanTiming.startup("fallback");
            }
            return;
        }
        if (member == null) {
            if (!fallbackLogged) {
                fallbackLogged = true;
                HostScanTiming.startup("fallback");
            }
            return;
        }
        attempted = true;
        try {
            Method signal = (Method) ChromeHostResolver.bind(member, tab.getClassLoader());
            if (!signal.getDeclaringClass().isAssignableFrom(tab)
                    || !Activity.class.isAssignableFrom(signal.getDeclaringClass()))
                throw new NoSuchMethodException("Unexpected first draw owner");
            pending = new Pending(until, signal);
            if (!main.postAtTime(this, until)) return;
            handle = HookInstaller.method(signal, new HookInstaller.Callback(ID) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    if (Looper.myLooper() == main.getLooper() && call.thisObject.getClass() == tab
                            && pending.defer((Activity) call.thisObject)) call.setResult(null);
                }
            });
            HostScanTiming.startup("installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
            main.removeCallbacks(this);
            HookStatus.failed(ID, failure);
            HostScanTiming.startup("installFailed");
        }
    }

    void complete() {
        if (handle == null) return;
        if (Looper.myLooper() == main.getLooper() || !main.post(this)) run();
    }

    @Override public void run() {
        HookHandle installed = handle;
        if (installed == null) return;
        handle = null;
        main.removeCallbacks(this);
        try {
            installed.unhook();
            HookStatus.removed(ID);
        } catch (Throwable failure) {
            HookStatus.error(ID, failure);
        } finally {
            pending.resume();
        }
    }

    // Keep the original receiver for each signal. Chrome owns the lifecycle queue,
    // so a paused window must still receive its notification.
    static final class Pending {
        private final long deadline;
        private final Method signal;
        private final List<WeakReference<Activity>> windows = new ArrayList<>();
        private boolean finished;

        Pending(long deadline, Method signal) {
            this.deadline = deadline;
            this.signal = signal;
        }

        boolean defer(Activity activity) {
            if (finished || activity.isFinishing() || activity.isDestroyed()) return false;
            for (var ref : windows) if (ref.get() == activity) return true;
            if (SystemClock.uptimeMillis() >= deadline) return false;
            windows.add(new WeakReference<>(activity));
            HostScanTiming.startup("held");
            return true;
        }

        void resume() {
            if (finished) return;
            finished = true;
            for (var ref : windows) {
                Activity activity = ref.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) continue;
                try {
                    HostScanTiming.startup(ChromeHostResolver.ready() ? "resume" : "timeout");
                    signal.invoke(activity);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    HookStatus.error(ID, failure);
                    HostScanTiming.startup("resumeFailed");
                }
            }
            windows.clear();
        }
    }
}
