package io.github.chromix.host;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import io.github.chromix.ui.HomepagePlaceholder;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;

/** Browser-created noopener windows skip TabImpl.loadUrl. Keep Chrome's own pending request. */
final class CreatedWindowNavigation {
    private static final int NEW_FOREGROUND_TAB = 3;
    private final StartupScriptNavigation.Delegate delegate;
    private final Handler main;
    private final Method load;
    private final Constructor<?> params;
    private Window candidate;

    CreatedWindowNavigation(StartupScriptNavigation.Delegate delegate, Handler main, Method load, Constructor<?> params) {
        this.delegate = delegate;
        this.main = main;
        this.load = load;
        this.params = params;
    }

    void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> type = Class.forName("org.chromium.chrome.browser.tab.TabWebContentsDelegateAndroidImpl", false, loader);
        Class<?> contents = Class.forName("org.chromium.content_public.browser.WebContents", false, loader);
        Method add = type.getDeclaredMethod("addNewContents", contents, contents,
                Class.forName("org.chromium.url.GURL", false, loader), int.class,
                Class.forName("org.chromium.chrome.browser.util.WindowFeatures", false, loader), boolean.class,
                Class.forName("org.chromium.chrome.browser.util.PictureInPictureWindowOptions", false, loader));
        Method decision = type.getDeclaredMethod("shouldResumeRequestsForCreatedWindow");
        if (add.getReturnType() != boolean.class || decision.getReturnType() != boolean.class) return;
        HookInstaller.method(decision, new HookInstaller.Callback("created_window_resume") {
            @Override protected void afterCall(HookInstaller.Call call) {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Window window = candidate;
                candidate = null;
                if (window == null || window.owner != call.thisObject || !Boolean.TRUE.equals(call.getResult())) return;
                if (!main.post(window)) return;
                call.setResult(false);
                // A traversal may draw the new tab before the posted warmup runs.
                // Arm the existing tab-scoped guard now, after Chrome accepts the window.
                try {
                    HomepagePlaceholder.watch(ChromeHost.activity(window.wc), window.tab,
                            StartupScriptNavigation.WAIT_MS);
                } catch (Exception | LinkageError unavailable) {
                    // Optional UI must never undo the deferral or prevent the native resume.
                    HookInstaller.log("CREATED_WINDOW_PLACEHOLDER " + unavailable.getClass().getSimpleName());
                }
            }
        });
        HookInstaller.method(add, new HookInstaller.Callback("created_window") {
            @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                candidate = null;
                if (!Boolean.TRUE.equals(call.getResult()) || !ChromeHostResolver.ready()
                        || (int) call.args[3] != NEW_FOREGROUND_TAB || !(boolean) call.args[5]) return;
                Object wc = call.args[1];
                if (wc == null || ChromeHost.destroyed(wc) || ChromeHost.incognito(wc)) return;
                String address = ChromeHost.urlSpec(call.args[2]);
                if (!delegate.isWebUrl(address) || !delegate.hasEarlyScript(address) || delegate.earlyReady(wc)) return;
                Method resume = ChromeHostResolver.require("resume_created_contents");
                if (!resume.getDeclaringClass().isInstance(wc)) return;
                Object tab = ScriptBrowser.findTab(wc);
                Window window = new Window(call.thisObject, tab, wc, address, resume);
                // Only noopener asks AFTER addNewContents, synchronously on the same delegate.
                if (main.post(() -> { if (candidate == window) candidate = null; })) candidate = window;
            }
        });
    }

    private final class Window implements Runnable {
        final Object owner, tab, wc;
        final String address;
        final Method resume;
        final long deadline = SystemClock.uptimeMillis() + StartupScriptNavigation.WAIT_MS;
        boolean started;

        Window(Object owner, Object tab, Object wc, String address, Method resume) {
            this.owner = owner;
            this.tab = tab;
            this.wc = wc;
            this.address = address;
            this.resume = resume;
        }

        @Override public void run() {
            try {
                if (ChromeHost.destroyed(wc)) return;
                if (HostReflection.callMethod(tab, "getWebContents") == wc && SystemClock.uptimeMillis() < deadline) {
                    if (!started) {
                        started = true;
                        load.invoke(tab, params.newInstance("javascript:void(0)", 0));
                        delegate.prepareNavigation(wc, ChromeHost.tabId(tab), deadline, true, delegate.needsFilter(address), address);
                    }
                    if (!delegate.earlyReady(wc) && main.postDelayed(this, 10)) return;
                }
            } catch (Exception | LinkageError failure) {
                HookInstaller.log("CREATED_WINDOW_PREPARE " + failure.getClass().getSimpleName());
            }
            try {
                if (!ChromeHost.destroyed(wc)) resume.invoke(wc);
            } catch (Exception | LinkageError failure) {
                HookInstaller.log("CREATED_WINDOW_RESUME " + failure.getClass().getSimpleName());
            }
        }
    }
}
