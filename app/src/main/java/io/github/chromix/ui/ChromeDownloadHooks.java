package io.github.chromix.ui;


import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HostReflection;
import android.os.Looper;
import java.lang.reflect.Method;

/** Source-named download callback, with its owning tab verified against the installed DEX. */
final class ChromeDownloadHooks {
    private static final ThreadLocal<java.util.ArrayDeque<Object>> MENU_CALLS = new ThreadLocal<>();
    private static volatile boolean homeHooked;

    static void enterMenuScope(Object owner, Object fromMenu) {
        if (!homeHooked || !Boolean.TRUE.equals(fromMenu)) return;
        var calls = MENU_CALLS.get();
        if (calls == null) { calls = new java.util.ArrayDeque<>(); MENU_CALLS.set(calls); }
        calls.push(owner);
    }

    static void exitMenuScope(Object fromMenu) {
        if (!Boolean.TRUE.equals(fromMenu)) return;
        var calls = MENU_CALLS.get();
        if (calls == null || calls.isEmpty()) return;
        calls.pop();
        if (calls.isEmpty()) MENU_CALLS.remove();
    }

    static void installMenu(NativeScriptUi ui) {
        ChromeHostResolver.require("menu_click");
        Method home = ChromeHostResolver.require("download_home");
        HookInstaller.method(home, new HookInstaller.Callback("download_home") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                var calls = MENU_CALLS.get();
                if (calls == null || calls.isEmpty() || calls.peek() != hook.args[0]
                        || Looper.myLooper() != Looper.getMainLooper()
                        || !(hook.args[0] instanceof android.app.Activity activity)) return;
                if (ui.openDownloaderDownloads(activity)) hook.setResult(true);
            }
        });
        homeHooked = true;
    }

    static void install(ClassLoader loader, NativeScriptUi ui, java.util.function.Consumer<Object> downloadAllowed) throws Exception {
        Class<?> delegate = Class.forName("org.chromium.components.embedder_support.delegate.WebContentsDelegateAndroid", false, loader);
        Class<?> tabDelegate = Class.forName("org.chromium.chrome.browser.tab.TabWebContentsDelegateAndroidImpl", false, loader);
        Class<?> gurl = Class.forName("org.chromium.url.GURL", false, loader);
        Method entry = HostReflection.declaredMethod(delegate, "canDownload", gurl, String.class);
        if (entry.getReturnType() != boolean.class) throw new NoSuchMethodException("Download callback result changed");
        HookInstaller.method(entry, new HookInstaller.Callback("download_delegate") {
            @Override protected void afterCall(HookInstaller.Call hook) throws Throwable {
                if (hook.hasThrowable() || !Boolean.TRUE.equals(hook.getResult())
                        || Looper.myLooper() != Looper.getMainLooper() || !tabDelegate.isInstance(hook.thisObject)) return;
                downloadAllowed.accept(hook.thisObject);
                if (!ChromeHostResolver.ready()) return;
                Object sourceTab = ChromeHostResolver.get("download_tab", hook.thisObject);
                if (sourceTab == null) return;
                Object url = hook.args[0];
                String address = ChromeHost.urlSpec(url);
                Object contents = HostReflection.callMethod(sourceTab, "getWebContents");
                // A visible confirmation sheet also owns the request until download or cancellation.
                if (ui.externalDownload(sourceTab, contents, address, (String) hook.args[1])) hook.setResult(false);
            }
        });
    }
}
