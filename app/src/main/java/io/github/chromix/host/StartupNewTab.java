package io.github.chromix.host;

import android.app.Activity;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** One-shot hooks for this window's startup page and regular tab restoration. */
public final class StartupNewTab extends HookInstaller.Callback {
    static final String ID = "startup_new_tab";
    record Target(Method entry, Field selector, Method privateSelected, Field orchestrator, Field lastActiveUrl,
                  StartupTabQueue pending) {
        boolean supports(boolean keep, String homepage) {
            return !keep || homepage.isEmpty() || pending != null;
        }
    }
    private final WeakReference<Activity> owner;
    private final Target target;
    private final boolean keep;
    private String homepage;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable expire = this::remove;
    private HookHandle hook;
    private static long generation;
    private long installation;
    private HookInstaller.Call loading;
    private Intent launcher;

    private StartupNewTab(Activity activity, Target target, boolean keep, String homepage) {
        super(ID);
        this.owner = new WeakReference<>(activity);
        this.target = target;
        this.keep = keep;
        this.homepage = homepage;
    }

    public static void install(Activity activity, boolean enabled, boolean keep) {
        if (!enabled) {
            HookStatus.disabled(ID);
            return;
        }
        if (!eligible(activity)) {
            HookStatus.removed(ID);
            return;
        }
        arm(activity, keep, "");
    }

    private static boolean arm(Activity activity, boolean keep, String homepage) {
        long attempt = ++generation;
        try {
            boolean useNtpDecision = keep && homepage.isEmpty();
            Target target = ChromeHostResolver.startupTarget(activity, useNtpDecision, keep && !homepage.isEmpty());
            if (target == null || !target.supports(keep, homepage)) {
                HookInstaller.log("STARTUP_NEW_TAB skipped: no verified binding");
                String key = useNtpDecision ? "startup_ntp" : "startup_load_state";
                if (ChromeHostResolver.ready())
                    HookStatus.failed(ID, new NoSuchMethodException(target == null ? key : "startup_store"));
                else HookStatus.removed(ID);
                return false;
            }
            if (target.selector().getDeclaringClass() != activity.getClass()) {
                HookStatus.removed(ID);
                return false;
            }
            StartupNewTab callback = new StartupNewTab(activity, target, keep, homepage);
            callback.installation = attempt;
            callback.hook = HookInstaller.method(target.entry(), callback);
            callback.main.postDelayed(callback.expire, 5000);
            return true;
        } catch (Exception | LinkageError failure) {
            HookStatus.failed(ID, failure);
            return false;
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
        if (target.orchestrator() == null) return;
        Activity activity = owner.get();
        if (activity == null || !regularWindow(call)) return;
        if (!keep) homepage = ChromeHostResolver.homepage(activity);
        // loadState(ignoreIncognitoFiles, ignoreRegularFiles, onStandardActiveIndexRead)
        if (homepage.isEmpty()) {
            if (!keep) call.args[1] = true;
            return;
        }
        Intent intent = activity.getIntent();
        if (intent.getType() != null || intent.getSelector() != null || intent.hasExtra("REUSE_URL_MATCHING_TAB_ELSE_NEW_TAB")) return;
        if (!keep) call.args[1] = true;
        loading = call;
        launcher = intent;
    }

    private void openHomepage(HookInstaller.Call call) throws IllegalAccessException {
        if (call != loading) return;
        Intent launch = launcher;
        loading = null;
        launcher = null;
        if (call.hasThrowable() || !Intent.ACTION_MAIN.equals(launch.getAction())
                || launch.getData() != null) return;
        if (keep) {
            if (target.pending() == null || Boolean.TRUE.equals(call.args[1])) return;
            if (target.pending().preferSaved(call.thisObject, homepage)) return;
        }
        // initializeState handles the captured intent immediately after loadState, before restoring tabs.
        android.net.Uri page = android.net.Uri.parse(homepage);
        if (main.postAtFrontOfQueue(() -> {
            if (Intent.ACTION_VIEW.equals(launch.getAction()) && page.equals(launch.getData()))
                launch.setAction(Intent.ACTION_MAIN).setData(null);
        })) launch.setAction(Intent.ACTION_VIEW).setData(page);
    }

    @Override protected void afterCall(HookInstaller.Call call) throws Throwable {
        if (target.orchestrator() != null) {
            openHomepage(call);
            return;
        }
        if (!regularWindow(call) || call.hasThrowable()) return;
        // Wait for Chrome's own startup decision before consulting its native-backed preferences.
        Activity activity = (Activity) call.thisObject;
        String page = ChromeHostResolver.homepage(activity);
        if (!page.isEmpty()) {
            if (arm(activity, true, page)) call.setResult(false);
            return;
        }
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
            if (installation == generation) HookStatus.removed(ID);
        } catch (Throwable failure) { if (installation == generation) HookStatus.error(ID, failure); }
        hook = null;
    }
}
