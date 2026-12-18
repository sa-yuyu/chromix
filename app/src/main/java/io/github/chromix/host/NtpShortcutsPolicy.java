package io.github.chromix.host;

import io.github.chromix.script.ChromeFlag;
import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.ui.ChromeUiHooks;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.WeakHashMap;

/** Main-thread only. A session owns the callbacks and original lists for one enabled interval. */
public final class NtpShortcutsPolicy {
    static final String ID = "manual_ntp_shortcuts_only";
    private static NtpShortcutsPolicy active;
    private static boolean replaying;
    private final WeakHashMap<Object, List<?>> originals = new WeakHashMap<>();
    private final NtpShortcutBadges badges = new NtpShortcutBadges();
    private final Method callback;
    private final Field source;
    private HookHandle hook;

    private NtpShortcutsPolicy(Method callback, Field source) {
        this.callback = callback;
        this.source = source;
    }

    public static void sync(ScriptStore store) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(() -> sync(store));
            return;
        }
        if (!ChromeHostResolver.ready() || replaying) return;
        if (!store.chrome(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY)) {
            disable();
        } else if (active == null) {
            try {
                enable(ChromeHostResolver.require("ntp_urls_available"),
                        ChromeHostResolver.requireField("ntp_suggestion_source"));
                resumed(ChromeUiHooks.lastResumedActivity());
            } catch (Throwable failure) {
                HookStatus.failed(ID, failure);
            }
        }
    }

    public static void resumed(Activity activity) {
        if (active != null) active.badges.observe(activity);
    }

    public static void paused(Activity activity) {
        if (active != null) active.badges.stop(activity);
    }

    static void enable(Method callback, Field source) {
        if (active != null || replaying) return;
        var session = new NtpShortcutsPolicy(callback, source);
        Thread main = Thread.currentThread();
        session.hook = HookInstaller.method(callback, new HookInstaller.Callback(ID) {
            @Override protected void beforeCall(HookInstaller.Call call) throws IllegalAccessException {
                if (Thread.currentThread() != main || active != session) return;
                call.args[1] = session.filter(call.thisObject, (List<?>) call.args[1]);
            }
        });
        active = session;
    }

    private List<?> filter(Object bridge, List<?> suggestions) throws IllegalAccessException {
        // Invalidate stale data even when a malformed update falls back to the original arguments.
        originals.remove(bridge);
        if (suggestions == null) return null;
        var original = new ArrayList<>(suggestions);
        var manual = new ArrayList<>(original.size());
        for (Object suggestion : original) {
            if (source.getInt(suggestion) == ChromeDexIndex.CUSTOM_LINKS) manual.add(suggestion);
        }
        originals.put(bridge, original);
        return manual.size() == original.size() ? suggestions : manual;
    }

    static void disable() {
        if (replaying) return;
        NtpShortcutsPolicy session = active;
        active = null; // Retire the callback even if the framework cannot detach it.
        HookStatus.disabled(ID);
        if (session == null) return;
        replaying = true;
        try {
            try { session.hook.unhook(); }
            catch (Throwable failure) { HookStatus.error(ID, failure); }
            session.badges.close();
            var snapshot = new HashMap<>(session.originals);
            session.originals.clear();
            snapshot.forEach((bridge, suggestions) -> {
                try {
                    // Chrome checks the native owner and observer after destroy(). A visible TileGroup
                    // defers updates unless isUserTriggered is true. Disabling the switch is a user action.
                    session.callback.invoke(bridge, true, suggestions);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    HookStatus.error(ID, failure);
                }
            });
        } finally {
            replaying = false;
        }
    }
}
