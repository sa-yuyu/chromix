package io.github.chromix.ui;




import io.github.chromix.script.ScriptInstallLink;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.core.ChromixPolicy;
import android.os.Looper;
import android.util.Log;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/** Discover and validate the navigation delegate before intercepting script installation links. */
final class ChromeScriptInstallHooks {
    static void install(ClassLoader loader, NativeScriptUi ui) throws Exception {
        Method result = ChromeHostResolver.require("install_result");
        Method intercept = ChromeHostResolver.require("install_intercept");
        // Validate every dependency before intercepting Chrome navigation.
        for (String field : new String[]{"nav_primary", "nav_same_document", "nav_renderer", "nav_gesture",
                "nav_transition", "nav_url", "nav_contents", "url_valid", "url_spec"}) ChromeHostResolver.requireField(field);
        HookInstaller.method(intercept, new HookInstaller.Callback("install_link") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                try {
                    if (Looper.myLooper() != Looper.getMainLooper()) return;
                    Object nav = hook.args[0];
                    if (!ScriptInstallLink.navigation((Boolean) ChromeHostResolver.get("nav_primary", nav),
                            (Boolean) ChromeHostResolver.get("nav_same_document", nav), (Boolean) ChromeHostResolver.get("nav_renderer", nav),
                            (Boolean) ChromeHostResolver.get("nav_gesture", nav), (Boolean) hook.args[2],
                            (Boolean) hook.args[3], (Integer) ChromeHostResolver.get("nav_transition", nav))) return;
                    Object url = ChromeHostResolver.get("nav_url", nav);
                    if (!ChromeHost.urlValid(url)) return;
                    String address = ScriptInstallLink.address(ChromeHost.urlSpec(url));
                    if (address == null) return;
                    Runnable show = ui.linkInstaller(ChromeHostResolver.get("nav_contents", nav), address);
                    if (show == null) return;
                    // Complete Chromium's required callback once, synchronously. Returning void
                    // alone would leave its navigation deferred. Show UI after native cancellation.
                    try {
                        result.invoke(hook.args[5], Boolean.TRUE);
                    } catch (InvocationTargetException entered) {
                        // The callback may already have consumed the navigation. Never invoke it twice.
                        hook.setResult(null);
                        HookInstaller.error(entered.getCause());
                        return;
                    }
                    hook.setResult(null);
                    ui.post(show);
                    Log.i(ChromixPolicy.LOG_TAG, "US_INSTALL_LINK_INTERCEPTED");
                } catch (Throwable failure) {
                    HookInstaller.error(failure);
                    Log.i(ChromixPolicy.LOG_TAG, "US_INSTALL_LINK_FAILED type=" + failure.getClass().getName());
                }
            }
        });
        Log.i(ChromixPolicy.LOG_TAG, "US_INSTALL_LINK_HOOK_READY");
    }
}
