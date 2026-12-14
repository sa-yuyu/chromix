package io.github.chromix.host;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Let Chrome create or reuse its own NTP before it restores the previous tabs. */
public final class StartupNewTab extends HookInstaller.Callback {
    static final String ID = "startup_new_tab";
    record Target(Method decision, Field selector, Method privateSelected) {}
    private final WeakReference<Activity> owner;
    private final Target target;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable expire = this::remove;
    private HookHandle hook;

    private StartupNewTab(Activity activity, Target target) {
        super(ID);
        this.owner = new WeakReference<>(activity);
        this.target = target;
    }

    public static void install(Activity activity, boolean enabled) {
        if (!enabled) {
            HookStatus.disabled(ID);
            return;
        }
        if (!eligible(activity)) return;
        try {
            Target target = ChromeHostResolver.startupTarget(activity);
            if (target == null) {
                HookInstaller.log("STARTUP_NEW_TAB skipped: no verified binding");
                if (ChromeHostResolver.ready() && !ChromeHostResolver.has("startup_ntp"))
                    HookStatus.failed(ID, new NoSuchMethodException("startup_ntp"));
                return;
            }
            if (target.decision().getDeclaringClass() != activity.getClass()) return;
            StartupNewTab callback = new StartupNewTab(activity, target);
            callback.hook = HookInstaller.method(target.decision(), callback);
            callback.main.postDelayed(callback.expire, 5000);
        } catch (Exception | LinkageError failure) {
            HookStatus.failed(ID, failure);
        }
    }

    private static boolean eligible(Activity activity) {
        Intent intent = activity.getIntent();
        return "com.android.chrome".equals(activity.getPackageName())
                && "org.chromium.chrome.browser.ChromeTabbedActivity".equals(activity.getClass().getName())
                && intent != null && Intent.ACTION_MAIN.equals(intent.getAction())
                && intent.hasCategory(Intent.CATEGORY_LAUNCHER) && intent.getData() == null
                && (intent.getFlags() & Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0
                && !activity.isFinishing() && !activity.isDestroyed();
    }

    @Override protected void afterCall(HookInstaller.Call call) throws Throwable {
        Activity activity = owner.get();
        if (activity == null || call.thisObject != activity || Looper.myLooper() != Looper.getMainLooper()) return;
        owner.clear();
        main.removeCallbacks(expire);
        main.post(expire);
        if (call.hasThrowable() || !Boolean.FALSE.equals(call.getResult()) || !eligible(activity)) return;
        Object selector = target.selector().get(activity);
        if (selector != null && Boolean.FALSE.equals(target.privateSelected().invoke(selector))) {
            call.setResult(true);
        }
    }

    private void remove() {
        owner.clear();
        if (hook == null) return;
        try {
            hook.unhook();
            HookStatus.removed(ID);
        } catch (Throwable failure) { HookStatus.error(ID, failure); }
        hook = null;
    }
}
