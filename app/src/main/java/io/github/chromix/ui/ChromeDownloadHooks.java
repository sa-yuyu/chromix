package io.github.chromix.ui;


import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.host.HostReflection;
import android.os.Looper;
import java.lang.reflect.Method;

/** Source-named download callback, with its owning tab verified against the installed DEX. */
final class ChromeDownloadHooks {
    static void sync(ClassLoader loader, NativeScriptUi ui, java.util.function.Consumer<Object> downloadAllowed,
                     long remaining) {
        boolean confirm = ui.store.chrome(ChromeFlag.CONFIRM_DOWNLOAD);
        NativeDevToolsBridge.setDownloadConfirmation(confirm);
        if (remaining <= 0 && !confirm && !ui.store.externalDownloaderEnabled()) {
            HookInstaller.disable("download_delegate");
        } else if (!HookStatus.isInstalled("download_delegate")) {
            try { install(loader, ui, downloadAllowed); }
            catch (Exception | LinkageError failure) { HookStatus.failed("download_delegate", failure); }
        }
    }

    private static void install(ClassLoader loader, NativeScriptUi ui, java.util.function.Consumer<Object> downloadAllowed) throws Exception {
        Class<?> delegate = Class.forName("org.chromium.components.embedder_support.delegate.WebContentsDelegateAndroid", false, loader);
        Class<?> tabDelegate = Class.forName("org.chromium.chrome.browser.tab.TabWebContentsDelegateAndroidImpl", false, loader);
        Class<?> gurl = Class.forName("org.chromium.url.GURL", false, loader);
        Method entry = HostReflection.declaredMethod(delegate, "canDownload", gurl, String.class);
        if (entry.getReturnType() != boolean.class) throw new NoSuchMethodException("Download callback result changed");
        HookInstaller.optionalMethod(entry, new HookInstaller.Callback("download_delegate") {
            @Override protected void afterCall(HookInstaller.Call hook) throws Throwable {
                if (hook.hasThrowable() || !Boolean.TRUE.equals(hook.getResult())
                        || Looper.myLooper() != Looper.getMainLooper() || !tabDelegate.isInstance(hook.thisObject)) return;
                downloadAllowed.accept(hook.thisObject);
                if (!ChromeHostResolver.ready() || (!ui.store.chrome(ChromeFlag.CONFIRM_DOWNLOAD)
                        && !ui.store.externalDownloaderEnabled())) return;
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
