package io.github.chromix.host;

import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.script.ChromeFlag;
import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.view.View;
import io.github.chromix.script.ScriptStore;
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
    private static Activity pendingOwner;

    private PlusHomepage() {}

    // Called on the main thread, inside Chrome's synchronous tab creation only.
    static void onNavigationDeferred(Object tab, String address, long waitMs) {
        if (pendingHomepage == null || !pendingHomepage.equals(address)) return;
        pendingHomepage = null;
        try {
            if (pendingOwner != null) HomepagePlaceholder.watch(pendingOwner, tab, waitMs);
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
        if (!store.chrome(ChromeFlag.PLUS_HOMEPAGE)) {
            remove();
            HookStatus.disabled(ID);
            return;
        }
        if (!hooks.isEmpty()) return;
        try {
            for (String key : List.of("startup_selector", "startup_private", "homepage_manager", "homepage_url", "url_spec"))
                if (!ChromeHostResolver.has(key)) throw new NoSuchMethodException(key);
            var methods = new java.util.LinkedHashMap<java.lang.reflect.Method, HookInstaller.Callback>();
            methods.put(ChromeHostResolver.require("plus_ntp_url"), new NtpUrl());
            for (String key : List.of("plus_toolbar", "plus_address_bar", "plus_group_dialog", "plus_group_strip")) {
                if (ChromeHostResolver.has(key)) methods.put(ChromeHostResolver.require(key), new Click());
            }
            if (methods.size() == 1) throw new NoSuchMethodException("plus buttons");
            hooks.addAll(HookInstaller.group(methods));
        } catch (Throwable error) {
            remove();
            HookStatus.failed(ID, error);
        }
    }

    private static void remove() {
        HomepagePlaceholder.cancel();
        click = null;
        pendingOwner = null;
        pendingHomepage = null;
        for (HookHandle handle : hooks) {
            try { handle.unhook(); } catch (Throwable error) { HookStatus.error(ID, error); }
        }
        hooks.clear();
    }

    private static Activity owner(View view) {
        Context context = view.getContext();
        for (int depth = 0; depth < 16 && context instanceof ContextWrapper wrapper; depth++) {
            if (context instanceof Activity activity) return activity;
            context = wrapper.getBaseContext();
        }
        return null;
    }

    private static final class Click extends HookInstaller.Callback {
        @Override protected boolean alternativeEntry() { return true; }
        Click() { super(ID); }

        @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
            if (Looper.myLooper() != Looper.getMainLooper()) return;
            Activity activity = call.args.length == 1 && call.args[0] instanceof View view ? owner(view) : null;
            if (activity == null || activity.isFinishing() || activity.isDestroyed()
                    || !ChromixPolicy.isBrowser(activity.getPackageName())) return;
            var selector = ChromeHostResolver.requireField("startup_selector");
            if (!selector.getDeclaringClass().isInstance(activity)) return;
            Object model = selector.get(activity);
            if (model == null || !Boolean.FALSE.equals(ChromeHostResolver.require("startup_private").invoke(model))) return;
            Activity previousClick = click;
            Activity previousOwner = pendingOwner;
            String previousPage = pendingHomepage;
            call.cleanup = () -> {
                click = previousClick;
                pendingOwner = previousOwner;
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
                pendingOwner = activity;
                call.setResult(page);
            }
        }
    }
}
