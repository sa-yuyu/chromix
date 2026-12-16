package io.github.chromix.host;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import io.github.chromix.ui.HomepagePlaceholder;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;

/** Browser-created noopener windows skip TabImpl.loadUrl. Keep Chrome's own pending request. */
final class CreatedWindowNavigation {
    private static final int NEW_FOREGROUND_TAB = 3;
    private static final long RECHECK_MS = 50;
    private final StartupScriptNavigation.Delegate delegate;
    private final Handler main;
    private final Method load;
    private final Constructor<?> params;
    private final Method getUrl;
    private final Field visibleUrl;
    private final IdentityHashMap<Object, Window> pending = new IdentityHashMap<>();
    private Window candidate;
    private Object resumeOwner;

    CreatedWindowNavigation(StartupScriptNavigation.Delegate delegate, Handler main, Method load,
            Constructor<?> params, Method getUrl, Field visibleUrl) {
        this.delegate = delegate;
        this.main = main;
        this.load = load;
        this.params = params;
        this.getUrl = getUrl;
        this.visibleUrl = visibleUrl;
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
                if (window == null || window.owner != call.thisObject) {
                    // ShowCreatedWindow asks before addNewContents for an opener. Pair only within
                    // this main-loop turn; the noopener path calls these in the opposite order.
                    Object owner = call.thisObject;
                    resumeOwner = owner;
                    if (!main.post(() -> { if (resumeOwner == owner) resumeOwner = null; })) resumeOwner = null;
                    return;
                }
                if (!Boolean.TRUE.equals(call.getResult())) return;
                if (!main.post(window)) return;
                Window old = pending.put(window.tab, window);
                if (old != null) main.removeCallbacks(old);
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
            @Override protected void beforeCall(HookInstaller.Call call) {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Object owner = resumeOwner;
                resumeOwner = null;
                if (owner != null && owner == call.thisObject) ScriptBrowser.rememberOpener(call.args[1]);
            }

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

    // TabImpl.loadUrl is also the entry point for the user's replacement navigation.
    // Only our own exact warmup request may pass without retiring a pending resume.
    void onLoad(Object tab, Object arguments) {
        Window window = pending.get(tab);
        if (window != null && window.warmup != arguments) window.cancel();
        if (candidate != null && candidate.tab == tab) candidate = null;
    }

    // A null contents means that the process-wide native bridge finished preparing.
    void onReady(Object contents) {
        for (Window window : pending.values()) {
            if (!window.waiting || (contents != null && window.wc != contents)) continue;
            // Coalesce signals and leave the notifying callback before resuming Chrome.
            // Keep the scheduled recheck if the handler refuses the wakeup.
            if (main.post(window)) window.waiting = false;
        }
    }

    private final class Window implements Runnable {
        final Object owner, tab, wc;
        final String address;
        final Method resume;
        final long deadline = SystemClock.uptimeMillis() + StartupScriptNavigation.WAIT_MS;
        Object warmup;
        boolean filter;
        boolean waiting;

        Window(Object owner, Object tab, Object wc, String address, Method resume) {
            this.owner = owner;
            this.tab = tab;
            this.wc = wc;
            this.address = address;
            this.resume = resume;
        }

        void cancel() {
            if (pending.get(tab) == this) pending.remove(tab);
            main.removeCallbacks(this);
        }

        private boolean current() throws ReflectiveOperationException {
            if (pending.get(tab) != this || ScriptBrowser.closed(tab) || ChromeHost.destroyed(wc)
                    || HostReflection.callMethod(tab, "getWebContents") != wc) return false;
            Object visible = visibleUrl.get(getUrl.invoke(tab));
            return "".equals(visible) || "about:blank".equals(visible);
        }

        @Override public void run() {
            // A signal may have beaten the fallback timer. Ignore reentrant notifications
            // until warmup and preparation have returned and we actually need to wait.
            main.removeCallbacks(this);
            waiting = false;
            try {
                if (!current()) return;
                try {
                    if (SystemClock.uptimeMillis() < deadline) {
                        if (warmup == null) {
                            warmup = params.newInstance("javascript:void(0)", 0);
                            load.invoke(tab, warmup);
                            if (!current()) return;
                            filter = delegate.needsFilter(address);
                            delegate.prepareNavigation(wc, ChromeHost.tabId(tab), deadline, true, filter, address);
                        }
                        if (pending.get(tab) != this) return;
                        if (StartupScriptNavigation.readiness(delegate, wc, address, true, filter, false, true)
                                == StartupScriptNavigation.Readiness.WAIT) {
                            waiting = main.postAtTime(this, Math.min(deadline, SystemClock.uptimeMillis() + RECHECK_MS));
                            if (waiting) return;
                        }
                    }
                } catch (Exception | LinkageError failure) {
                    HookInstaller.log("CREATED_WINDOW_PREPARE " + failure.getClass().getSimpleName());
                }
                // Preparation can synchronously trigger navigation or replace the contents.
                if (!current()) return;
                cancel();
                resume.invoke(wc);
            } catch (Exception | LinkageError failure) {
                HookInstaller.log("CREATED_WINDOW_RESUME " + failure.getClass().getSimpleName());
            } finally {
                if (!waiting) cancel();
            }
        }
    }
}
