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
    private final CallbackOrder order = new CallbackOrder();

    // A decision first means opener; an add first means noopener, even without a warmup candidate.
    static final class CallbackOrder {
        private enum First { ADD, RESUME }
        private final IdentityHashMap<Object, First> first = new IdentityHashMap<>();

        boolean onAdd(Object owner) {
            return first.remove(owner) == First.RESUME;
        }

        void addedWithoutOpener(Object owner) { first.put(owner, First.ADD); }

        boolean onResume(Object owner) {
            if (first.remove(owner) == First.ADD) return true;
            first.put(owner, First.RESUME);
            return false;
        }

        void clear() { first.clear(); }
    }

    CreatedWindowNavigation(StartupScriptNavigation.Delegate delegate, Handler main, Method load,
            Constructor<?> params, Method getUrl, Field visibleUrl) {
        this.delegate = delegate;
        this.main = main;
        this.load = load;
        this.params = params;
        this.getUrl = getUrl;
        this.visibleUrl = visibleUrl;
    }

    // Chrome may reuse the initial window for the first same-origin document.
    // Send the prepared program while the original addNewContents callback owns both tabs.
    private void injectPopup(Object opener, Object contents, String url) {
        try {
            if (opener == null || opener == contents || ChromeHost.destroyed(opener)
                    || (ChromeHost.incognito(opener) && !delegate.incognitoFilterEnabled())) return;
            String source = delegate.popupScript(opener, url);
            if (source == null) return;
            Object frame = ChromeHost.mainFrame(contents);
            if (frame != null && ChromeHost.nativePointer(frame) != 0 && ChromeHost.active(frame))
                ChromeHost.evaluate(frame, source, null);
        } catch (Exception | LinkageError ignored) { /* Keep the ordinary page registration. */ }
    }

    boolean busy() { return candidate != null || !pending.isEmpty(); }

    void install(ClassLoader loader) throws ReflectiveOperationException {
        Class<?> type = Class.forName("org.chromium.chrome.browser.tab.TabWebContentsDelegateAndroidImpl", false, loader);
        Class<?> contents = Class.forName("org.chromium.content_public.browser.WebContents", false, loader);
        Method add = HostReflection.declaredMethod(type, "addNewContents", contents, contents,
                Class.forName("org.chromium.url.GURL", false, loader), int.class,
                Class.forName("org.chromium.chrome.browser.util.WindowFeatures", false, loader), boolean.class,
                Class.forName("org.chromium.chrome.browser.util.PictureInPictureWindowOptions", false, loader));
        Method decision = HostReflection.declaredMethod(type, "shouldResumeRequestsForCreatedWindow");
        if (add.getReturnType() != boolean.class || decision.getReturnType() != boolean.class) return;
        HookInstaller.optionalMethod(decision, new HookInstaller.Callback("created_window_resume") {
            @Override protected void afterCall(HookInstaller.Call call) {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                Window window = candidate;
                candidate = null;
                if (!order.onResume(call.thisObject)) {
                    if (!main.post(order::clear)) order.clear();
                    return;
                }
                if (window == null || window.owner != call.thisObject) return;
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
        HookInstaller.optionalMethod(add, new HookInstaller.Callback("created_window") {
            @Override protected void beforeCall(HookInstaller.Call call) {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                if (order.onAdd(call.thisObject)) ScriptBrowser.rememberOpener(call.args[1]);
            }

            @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                if (Looper.myLooper() != Looper.getMainLooper()) return;
                candidate = null;
                if (ScriptBrowser.openedWithOpener(call.args[1])) {
                    Object contents = call.args[1];
                    if (Boolean.TRUE.equals(call.getResult()) && ChromeHostResolver.ready()
                            && contents != null && !ChromeHost.destroyed(contents)) {
                        boolean incognito = ChromeHost.incognito(contents);
                        if (!incognito || delegate.incognitoFilterEnabled()) {
                            String url = ChromeHost.urlSpec(call.args[2]);
                            if (delegate.isWebUrl(url) && delegate.needsFilter(url)) {
                                injectPopup(call.args[0], contents, url);
                                delegate.prepareNavigation(contents, ChromeHost.tabId(ScriptBrowser.findTab(contents)),
                                        0L, false, true, url);
                            }
                        }
                    }
                    return;
                }
                order.addedWithoutOpener(call.thisObject);
                if (!main.post(() -> { order.clear(); candidate = null; })) {
                    order.clear();
                    return;
                }
                if (!Boolean.TRUE.equals(call.getResult()) || !ChromeHostResolver.ready()
                        || (int) call.args[3] != NEW_FOREGROUND_TAB || !(boolean) call.args[5]) return;
                Object wc = call.args[1];
                if (wc == null || ChromeHost.destroyed(wc)) return;
                boolean incognito = ChromeHost.incognito(wc);
                if (incognito && !delegate.incognitoScriptsEnabled() && !delegate.incognitoFilterEnabled()) return;
                String address = ChromeHost.urlSpec(call.args[2]);
                if (!delegate.isWebUrl(address)) return;
                NavigationReadiness state = NavigationReadiness.pending(
                        () -> StartupScriptNavigation.allowEarly(delegate, incognito, address) && !delegate.earlyReady(wc),
                        () -> StartupScriptNavigation.allowFilter(delegate, incognito, address) && !delegate.filterReady(wc));
                if (state == NavigationReadiness.READY) return;
                boolean early = state == NavigationReadiness.SCRIPTS_PENDING;
                Method resume = ChromeHostResolver.require("resume_created_contents");
                if (!resume.getDeclaringClass().isInstance(wc)) return;
                Object tab = ScriptBrowser.findTab(wc);
                candidate = new Window(call.thisObject, tab, wc, address, resume, early, incognito);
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
        final boolean early, incognito;
        final long deadline = SystemClock.uptimeMillis() + StartupScriptNavigation.WAIT_MS;
        Object warmup;
        boolean filter;
        boolean waiting;

        Window(Object owner, Object tab, Object wc, String address, Method resume, boolean early, boolean incognito) {
            this.early = early;
            this.incognito = incognito;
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
                            filter = StartupScriptNavigation.allowFilter(delegate, incognito, address);
                            delegate.prepareNavigation(wc, ChromeHost.tabId(tab), deadline, early, filter, address);
                        }
                        if (pending.get(tab) != this) return;
                        if (NavigationReadiness.afterWarmup(delegate, wc, early, filter)
                                .shouldWait(() -> delegate.canWaitForFilter(wc, address, true))) {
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
