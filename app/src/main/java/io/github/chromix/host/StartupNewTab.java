package io.github.chromix.host;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** One cold-launch hook: either ask for the NTP or skip restoring this window's regular tabs. */
public final class StartupNewTab extends HookInstaller.Callback {
    static final String ID = "startup_new_tab";
    record Target(Method entry, Field selector, Method privateSelected, Field orchestrator, Field lastActiveUrl) {}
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

    public static void install(Activity activity, boolean enabled, boolean keep) {
        if (!enabled) {
            HookStatus.disabled(ID);
            return;
        }
        if (!eligible(activity)) return;
        try {
            Target target = ChromeHostResolver.startupTarget(activity, keep);
            if (target == null) {
                HookInstaller.log("STARTUP_NEW_TAB skipped: no verified binding");
                String key = keep ? "startup_ntp" : "startup_load_state";
                if (ChromeHostResolver.ready() && !ChromeHostResolver.has(key))
                    HookStatus.failed(ID, new NoSuchMethodException(key));
                return;
            }
            if (target.selector().getDeclaringClass() != activity.getClass()) return;
            StartupNewTab callback = new StartupNewTab(activity, target);
            callback.hook = HookInstaller.method(target.entry(), callback);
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

    private boolean regularWindow(HookInstaller.Call call) throws ReflectiveOperationException {
        Activity activity = owner.get();
        if (activity == null || Looper.myLooper() != Looper.getMainLooper()) return false;
        Object expected = target.orchestrator() == null ? activity : target.orchestrator().get(activity);
        if (call.thisObject != expected || expected == null) return false;
        owner.clear();
        main.removeCallbacks(expire);
        main.post(expire);
        if (!eligible(activity)) return false;
        Object selector = target.selector().get(activity);
        return selector != null && Boolean.FALSE.equals(target.privateSelected().invoke(selector));
    }

    @Override protected void beforeCall(HookInstaller.Call call) throws Throwable {
        if (target.orchestrator() == null || !regularWindow(call)) return;
        // loadState(ignoreIncognitoFiles, ignoreRegularFiles, onStandardActiveIndexRead)
        call.args[1] = true;
    }

    @Override protected void afterCall(HookInstaller.Call call) throws Throwable {
        if (target.orchestrator() != null || !regularWindow(call) || call.hasThrowable()) return;
        if (Boolean.FALSE.equals(call.getResult())) call.setResult(true);
        // A missing active index leaves the URL null and Chrome restores a background tab instead.
        // Seed only the missing value before loadState; its callback still wins for any saved URL.
        Field url = target.lastActiveUrl();
        if (url != null && url.get(call.thisObject) == null) url.set(call.thisObject, "");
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
