package io.github.chromix.host;

import android.app.Activity;
import android.os.Looper;
import io.github.chromix.script.ScriptStore;
import io.github.chromix.ui.ChromeUiHooks;
import io.github.chromix.ui.HomepagePlaceholder;
import io.github.libxposed.api.XposedInterface.HookHandle;
import java.util.ArrayList;
import java.util.List;

/** Change only the NTP requested synchronously by a regular-window plus button. */
public final class PlusHomepage {
    private static final String ID = "plus_homepage";
    private static final List<HookHandle> hooks = new ArrayList<>();
    private static Activity click;
    private static String pendingHomepage;

    private PlusHomepage() {}

    // Called on the main thread, inside Chrome's synchronous tab creation only.
    static void onNavigationDeferred(Object tab, String address, long waitMs) {
        if (pendingHomepage == null || !pendingHomepage.equals(address)) return;
        pendingHomepage = null;
        try {
            HomepagePlaceholder.watch(ChromeUiHooks.lastResumedActivity(), tab, waitMs);
        } catch (RuntimeException | LinkageError error) {
            // A missing toolbar must never bypass first-request filtering.
            HookStatus.error(ID, error);
        }
    }

    public static void sync(ScriptStore store) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new android.os.Handler(Looper.getMainLooper()).post(() -> sync(store));
            return;
        }
        if (!ChromeHostResolver.ready()) return;
        if (!store.optedIn(ScriptStore.PLUS_HOMEPAGE)) {
            remove();
            HookStatus.disabled(ID);
            return;
        }
        if (!hooks.isEmpty()) return;
        try {
            for (String key : List.of("startup_selector", "startup_private", "homepage_manager", "homepage_url", "url_spec"))
                if (!ChromeHostResolver.has(key)) throw new NoSuchMethodException(key);
            hooks.add(HookInstaller.method(ChromeHostResolver.require("plus_ntp_url"), new NtpUrl()));
            for (String key : List.of("plus_toolbar", "plus_address_bar", "plus_group_dialog", "plus_group_strip")) {
                if (ChromeHostResolver.has(key)) hooks.add(HookInstaller.method(ChromeHostResolver.require(key), new Click()));
            }
            if (hooks.size() == 1) throw new NoSuchMethodException("plus buttons");
        } catch (Throwable error) {
            remove();
            HookStatus.failed(ID, error);
        }
    }

    private static void remove() {
        HomepagePlaceholder.cancel();
        click = null;
        pendingHomepage = null;
        for (HookHandle handle : hooks) {
            try { handle.unhook(); } catch (Throwable error) { HookStatus.error(ID, error); }
        }
        hooks.clear();
    }

    private static final class Click extends HookInstaller.Callback {
        Click() { super(ID); }

        @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            Activity activity = ChromeUiHooks.lastResumedActivity();
            if (activity == null || !"com.android.chrome".equals(activity.getPackageName())) return;
            var selector = ChromeHostResolver.requireField("startup_selector");
            if (selector.getDeclaringClass() != activity.getClass()) return;
            Object model = selector.get(activity);
            if (model == null || !Boolean.FALSE.equals(ChromeHostResolver.require("startup_private").invoke(model))) return;
            Activity previousClick = click;
            String previousPage = pendingHomepage;
            call.cleanup = () -> {
                click = previousClick;
                pendingHomepage = previousPage;
            };
            click = activity;
            pendingHomepage = null;
        }
    }

    private static final class NtpUrl extends HookInstaller.Callback {
        NtpUrl() { super(ID); }

        @Override protected void afterCall(HookInstaller.Call call) {
            if (Looper.myLooper() != Looper.getMainLooper() || click == null || call.hasThrowable()
                    || !"chrome-native://newtab/".equals(call.args[0])) return;
            Activity activity = click;
            click = null; // HomepageManager may resolve its own NTP through this same method.
            if (!"chrome-native://newtab/".equals(call.getResult()) && !"chrome://newtab/".equals(call.getResult())) return;
            String page = ChromeHostResolver.homepage(activity);
            if (!page.isEmpty()) {
                pendingHomepage = page;
                call.setResult(page);
            }
        }
    }
}
