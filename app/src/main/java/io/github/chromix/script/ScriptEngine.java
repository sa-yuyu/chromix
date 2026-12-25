package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;

import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.DownloadRequest;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.app.Application;
import android.os.Handler;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Native authorizes runtime mailboxes; the page receives no Java object or DOM bridge. */
public final class ScriptEngine {
    /** Per-Chrome-Page container tracking lifecycle, top timeOrigin, expected scripts, and live frame instances. */
    public static final class Session {
        public String initialUrl;
        public String url;
        public final String token = UUID.randomUUID().toString();
        private final Map<String, String> mainSources = new java.util.LinkedHashMap<>();
        final WeakReference<Object> frame, contents, page;
        private ScriptNetwork.Cancellation preparation;
        private final java.util.List<Instance> children = new java.util.ArrayList<>();
        private final Map<String, String> prepErrors = new HashMap<>();
        private final Map<String, DeferredScript> deferred = new java.util.LinkedHashMap<>();
        private Double timeOrigin;
        private Runnable deferredTimeout;
        boolean stopped, suspended;
        private boolean runtimeStarted, timeOriginPending;
        private volatile int epoch;

        void expectMain(ScriptStore.Entry entry) {
            mainSources.put(entry.id, entry.script.source);
        }

        Instance register(ScriptEarlyRuntime.Handle handle) {
            ScriptStore.Entry entry = handle.entry;
            Instance child = new Instance(this, handle, handle.url, needsBridge(entry.script));
            child.sources.put(entry.id, entry.script.source);
            children.add(child);
            return child;
        }

        // Frame-only scripts leave the panel when their last live instance goes away.
        public Map<String, String> panelSources() {
            Map<String, String> result = new HashMap<>(mainSources);
            for (Instance child : children) {
                if (!child.stopped && !child.suspended && child.earlyHandle.live()) {
                    child.sources.forEach(result::putIfAbsent);
                }
            }
            return result;
        }

        Session(Object contents, Object page, Object frame, String url) {
            this.page = new WeakReference<>(page);
            this.contents = new WeakReference<>(contents); this.frame = new WeakReference<>(frame);
            this.initialUrl = url; this.url = url;
        }
    }

    record PendingCookieRead(String requestId, String scriptId, JSONArray rawCookies,
            ScriptCookieQuery query, boolean allowHttpOnlyAtRequest, boolean incognito) {}

    /** Single script execution instance bound to one frame's CDP handle and GM bridge pump. */
    static final class Instance {
        final Session parent;
        final ScriptEarlyRuntime.Handle earlyHandle;
        String token;
        // Pre-registered bridge tokens are shared across frames; UI routes must identify an instance.
        final String menuRoute = UUID.randomUUID().toString();
        final String initialUrl;
        String url;
        final boolean bridge;
        final Map<String, String> sources = new HashMap<>();
        final ScriptTransfers.State transfers = new ScriptTransfers.State();
        final ScriptValueSync values;
        final Map<String, Runnable> cookieRequests = new HashMap<>();
        final java.util.List<PendingCookieRead> pendingCookieReads = new java.util.ArrayList<>();
        final java.util.List<JSONObject> replies = new java.util.ArrayList<>();
        final Map<String, OwnedTab> tabs = new HashMap<>();
        private long sequence;
        long batch, navigation, wireSequence;
        boolean stopped, suspended, exchanging, wakePending;
        int epoch, missedCallbacks;
        long bridgeIncident;
        Runnable scheduledPump;
        String failure;
        Instance(Session parent, ScriptEarlyRuntime.Handle earlyHandle, String url, boolean bridge) {
            this.parent = parent;
            this.earlyHandle = earlyHandle;
            values = earlyHandle == null ? new ScriptValueSync()
                    : new ScriptValueSync(earlyHandle.entry, earlyHandle.valuesRevision);
            this.token = earlyHandle == null ? UUID.randomUUID().toString() : earlyHandle.token;
            this.initialUrl = url;
            this.url = url;
            this.bridge = bridge;
        }
        boolean active(int expectedEpoch) {
            return epoch == expectedEpoch && !stopped && !suspended;
        }

        boolean accept(long next) {
            if (next <= sequence) return false;
            sequence = next;
            return true;
        }

        ScriptTrace trace() {
            if (stopped || suspended || earlyHandle == null || earlyHandle.connection.trace == null
                    || earlyHandle.connection.disposed || !earlyHandle.live()) return null;
            Object owner = contents();
            return owner != null && owner == earlyHandle.connection.contents.get() ? earlyHandle.connection.trace : null;
        }

        boolean incognito() { return earlyHandle != null && earlyHandle.connection.incognito; }

        Object contents() { return parent == null ? null : parent.contents.get(); }
    }

    static final class OwnedTab {
        final String script;
        final WeakReference<Object> tab;
        OwnedTab(String script, Object tab) { this.script = script; this.tab = new WeakReference<>(tab); }
    }

    private boolean closed;
    private final ScriptStore store;
    private final Context context;
    private final ScriptRequests requests;
    private final ScriptBridgePump bridgePump;
    final ModuleLog moduleLog;
    private final ScriptCookies cookies;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScriptPages pages = new ScriptPages(this);

    public String downloadUserAgent(Object contents) { return pages.downloadUserAgent(contents); }
    boolean incognitoScriptsAllowed() { return store.incognitoScripts(); }
    private final ScriptEarlyRuntime early;
    private final ScriptDependencyCoordinator dependencies = new ScriptDependencyCoordinator();
    private final java.util.concurrent.ExecutorService preparation = java.util.concurrent.Executors.newFixedThreadPool(2, ReloadWorkers.named("Script-prep"));
    private final ScriptTransfers transfers;

    public ScriptEngine(Application application, ScriptStore store, ModuleLog log) throws Exception {
        // Application.attach runs before LoadedApk publishes getApplicationContext().
        this.context = application; this.store = store;
        moduleLog = log;
        this.cookies = new ScriptCookies(store::incognitoScripts);
        transfers = new ScriptTransfers(this, main, context, log, cookies);
        requests = new ScriptRequests(this, store, transfers, context);
        bridgePump = new ScriptBridgePump(this, main, store, requests, new ScriptDiagnostics(this, log));
        JSONObject platform = new JSONObject().put("os", "android").put("browserName", "Chrome");
        String[] abis = android.os.Process.is64Bit() ? android.os.Build.SUPPORTED_64_BIT_ABIS : android.os.Build.SUPPORTED_32_BIT_ABIS;
        if (abis.length > 0) {
            String arch = switch (abis[0]) {
                case "arm64-v8a" -> "arm64";
                case "armeabi", "armeabi-v7a" -> "arm";
                case "x86_64" -> "x86-64";
                case "x86" -> "x86-32";
                case "mips", "mips64" -> abis[0];
                default -> "";
            };
            if (!arch.isEmpty()) platform.put("arch", arch);
        }
        try {
            platform.put("browserVersion", context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) { }
        early = new ScriptEarlyRuntime(store, this, platform);
    }

    /** Called at every main-page activation, including BFCache restores without DOMContentLoaded. */
    public void primaryPage(Object contents, Object page) {
        selectPage(contents, page, ScriptTrace.Lifecycle.PAGE);
    }

    private void selectPage(Object contents, Object page, ScriptTrace.Lifecycle step) {
        if (closed) return;
        early.observe(contents);
        early.lifecycle(contents, step);
        pages.select(contents, page, store.allowed("global")
                && (!ChromeHost.incognito(contents) || store.incognitoScripts()));
    }

    void resumePage(Session restored) {
        restored.suspended = false; restored.epoch++;
        for (Instance child : restored.children) if (!child.stopped) {
            child.suspended = false; child.epoch++; child.values.invalidate();
            int epoch = child.epoch;
            main.post(() -> bridgePump.pump(child, epoch));
        }
        if (restored.runtimeStarted) {
            if (!restored.deferred.isEmpty()) {
                prepareDeferred(restored);
                dispatchDeferredContent(restored, restored.epoch);
            }
            Log.i(ChromixPolicy.LOG_TAG, "US_PAGE_RESUMED");
        }
    }

    public void document(Object contents, Object page, Object frame, String url) throws Exception {
        if (closed || RemoteUrls.webUri(url) == null) return;
        boolean incognito = ChromeHost.incognito(contents);
        selectPage(contents, page, ScriptTrace.Lifecycle.DOM);
        if ((!incognito || store.incognitoDownloader())
                && !pages.hasUserAgent(page) && (store.externalDownloaderEnabled() || store.chrome(ChromeFlag.CONFIRM_DOWNLOAD))) {
            evaluate(frame, "navigator.userAgent", value -> {
                String ua = DownloadRequest.userAgent(value);
                if (ua != null) pages.userAgent(page, ua);
            });
        }
        if (incognito && !store.incognitoScripts()) return;
        if (!store.allowed("global")) return;
        Session session = pages.document(contents, page, frame, url);
        if (session.runtimeStarted || session.stopped) return;
        session.runtimeStarted = true;
        boolean checkPopup = false;
        for (ScriptStore.Entry entry : store.all()) if (store.runnable(entry, session.initialUrl)) {
            session.expectMain(entry);
            if (hasMainFrameChild(session.children, entry.id)) continue;
            if (!entry.script.earlyRuntime()) session.deferred.put(entry.id, new DeferredScript(entry));
            else if (entry.script.canRecoverPopup()) checkPopup = true;
        }
        if (session.mainSources.isEmpty()) return;
        early.attach(contents);
        prepareDeferred(session);
        if (checkPopup) recoverPopup(session, frame);
    }

    private void recoverPopup(Session session, Object frame) {
        // A same-origin popup may reuse its initial Window; a cross-origin popup can commit
        // before registration. Only the former qualifies for the bridge-free page path.
        int epoch = session.epoch;
        boolean retained = ScriptBrowser.openedWithOpener(session.contents.get());
        evaluate(frame, "(()=>{const parent=window.opener;if(!parent && !" + retained + ")return null;"
                + "let same=false;try{same=!!parent && parent.location.origin===location.origin}"
                + "catch(e){if(e.name!=='SecurityError')return null}"
                + "return {same,origin:performance.timeOrigin}})()", value -> {
            if (!(value instanceof JSONObject popup) || session.epoch != epoch || !currentPage(session)
                    || session.suspended || session.stopped || !store.allowed("global")) return;
            double origin = popup.optDouble("origin", Double.NaN);
            if (!Double.isFinite(origin) || session.timeOrigin != null && session.timeOrigin != origin) return;
            session.timeOrigin = origin;
            for (String id : session.mainSources.keySet()) {
                ScriptStore.Entry entry = store.find(id);
                if (entry == null || !entry.script.canRecoverPopup() || hasMainFrameChild(session.children, id)
                        || !entry.script.source.equals(session.mainSources.get(id)) || !store.runnable(entry, session.initialUrl)) continue;
                session.deferred.putIfAbsent(id, new DeferredScript(entry, popup.optBoolean("same")));
            }
            prepareDeferred(session);
        });
    }

    private void prepareDeferred(Session session) {
        if (session.deferred.isEmpty() || session.preparation != null) return;
        var pending = new java.util.ArrayList<DeferredScript>();
        for (DeferredScript task : session.deferred.values()) {
            if (task.config == null && !hasMainFrameChild(session.children, task.entry.id)) pending.add(task);
        }
        if (pending.isEmpty()) return;
        var cancellation = new ScriptNetwork.Cancellation();
        session.preparation = cancellation;
        preparation.submit(() -> {
            Map<String, DeferredScript.Config> configs = new HashMap<>();
            Map<String, String> errors = new HashMap<>();
            for (DeferredScript task : pending) {
                if (cancellation.cancelled) return;
                ScriptStore.Entry entry = task.entry;
                if (!entry.sameContent(store.find(entry.id))) continue;
                try {
                    JSONObject config = configuration(entry, cancellation);
                    if (config.has("error")) errors.put(entry.id, config.getString("error"));
                    else configs.put(entry.id, new DeferredScript.Config(config, store.valueSnapshot(entry)));
                } catch (Exception failure) {
                    errors.put(entry.id, "准备失败 · " + failure.getClass().getSimpleName());
                }
            }
            main.post(() -> {
                // A BFCache restore may already own a new preparation for this same Session.
                if (session.preparation != cancellation) return;
                session.preparation = null;
                for (DeferredScript task : pending) {
                    String id = task.entry.id;
                    if (session.deferred.get(id) != task) continue;
                    task.config = configs.get(id);
                    if (task.config == null) {
                        session.deferred.remove(id);
                        if (errors.containsKey(id) && task.entry.sameContent(store.find(id))) {
                            session.prepErrors.put(id, errors.get(id));
                        }
                    }
                }
                // A popup check can enqueue more work while content scripts are preparing.
                prepareDeferred(session);
                dispatchDeferredContent(session, session.epoch);
            });
        });
    }

    static boolean hasMainFrameChild(Iterable<Instance> children, String scriptId) {
        for (Instance child : children) {
            if (!child.stopped && child.earlyHandle.mainFrame() && child.earlyHandle.entry.id.equals(scriptId)
                    && (child.earlyHandle.live() || child.earlyHandle.archived())) {
                return true;
            }
        }
        return false;
    }

    private java.util.function.Consumer<Object> startupListener;

    public void setStartupListener(java.util.function.Consumer<Object> listener) { startupListener = listener; }

    void onEarlyConnected(Object contents) {
        if (closed || contents == null) return;
        if (startupListener != null) startupListener.accept(contents);
        Session session = pages.active(contents);
        if (session == null || session.stopped || session.suspended || session.deferred.isEmpty()) return;
        dispatchDeferredContent(session, session.epoch);
    }

    void recordLatePrepError(Object contents, String scriptId, String url, String message) {
        if (closed || contents == null || scriptId == null || message == null) return;
        main.post(() -> {
            if (closed) return;
            Session session = pages.active(contents);
            if (session != null && !session.stopped && RemoteUrls.sameOrigin(session.initialUrl, url)) {
                session.prepErrors.put(scriptId, message);
            }
        });
    }

    void onEarlyFrameRestored(Object contents) {
        if (closed || contents == null || !store.allowed("global")
                || (ChromeHost.incognito(contents) && !store.incognitoScripts())) return;
        Session root = pages.active(contents);
        if (root == null || root.stopped || root.suspended) return;
        for (Instance child : new java.util.ArrayList<>(root.children)) {
            if (!child.stopped && child.suspended && child.earlyHandle.live()) {
                child.suspended = false;
                child.epoch++;
                child.values.invalidate();
                int epoch = child.epoch;
                main.post(() -> bridgePump.pump(child, epoch));
            }
        }
    }

    private void clearDeferredTimeout(Session session) {
        if (session.deferredTimeout != null) {
            main.removeCallbacks(session.deferredTimeout);
            session.deferredTimeout = null;
        }
    }

    /** Inject non-early content scripts into their own isolated world when CDP wasn't pre-registered yet. */
    private void dispatchDeferredContent(Session session, int epoch) {
        if (closed || session.epoch != epoch || session.stopped || session.suspended
                || session.deferred.isEmpty() || session.preparation != null
                || !store.allowed("global") || !currentPage(session)) return;
        Object contents = session.contents.get();
        if (contents == null) return;
        early.attach(contents);
        boolean ready = session.timeOrigin != null && early.canInjectContent(contents);
        var it = session.deferred.values().iterator();
        while (it.hasNext()) {
            DeferredScript task = it.next();
            ScriptStore.Entry current = store.find(task.entry.id);
            if (hasMainFrameChild(session.children, task.entry.id) || !task.entry.sameContent(current)
                    || !store.runnable(current, session.initialUrl)) {
                task.cancelled = true;
                it.remove();
            } else if (ready && task.config != null && task.begin()) {
                early.injectContentNow(contents, task, session.timeOrigin, session.initialUrl,
                        () -> session.epoch == epoch && !task.cancelled,
                        result -> main.post(() -> injectionFinished(session, task, result)));
            }
        }
        if (session.deferred.isEmpty()) {
            clearDeferredTimeout(session);
            return;
        }
        // Trigger whichever prerequisite is missing; completion callbacks (readTimeOrigin / onEarlyConnected) re-enter here.
        if (session.timeOrigin == null) readTimeOrigin(session);
        early.retrySoon(contents);
        if (session.deferredTimeout == null) {
            Runnable guard = () -> {
                session.deferredTimeout = null;
                if (closed || session.epoch != epoch || session.stopped || session.suspended
                        || session.deferred.isEmpty()) return;
                for (DeferredScript task : session.deferred.values()) {
                    task.cancelled = true;
                    if (!hasMainFrameChild(session.children, task.entry.id)) {
                        session.prepErrors.put(task.entry.id, DeferredScript.UNCONFIRMED);
                    }
                }
                session.deferred.clear();
            };
            session.deferredTimeout = guard;
            main.postDelayed(guard, 8000L);
        }
    }

    private void injectionFinished(Session session, DeferredScript task, DeferredScript.Result result) {
        String id = task.entry.id;
        if (closed || session.stopped || session.deferred.get(id) != task) return;
        if (task.retry(result)) {
            if (!session.suspended) {
                int epoch = session.epoch;
                main.postDelayed(() -> dispatchDeferredContent(session, epoch), 150L);
            }
            return;
        }
        session.deferred.remove(id);
        if (session.deferred.isEmpty()) clearDeferredTimeout(session);
        if (result != DeferredScript.Result.SUCCESS && !hasMainFrameChild(session.children, id)
                && task.entry.sameContent(store.find(id))) session.prepErrors.put(id, DeferredScript.UNCONFIRMED);
    }

    private boolean currentPage(Session session) { return !closed && pages.current(session); }

    boolean currentInstance(Instance instance) {
        if (closed || instance == null || instance.stopped || instance.suspended) return false;
        try {
            Session root = instance.parent;
            if (root == null || !currentPage(root) || root.timeOrigin == null
                    || !instance.earlyHandle.belongs(root.timeOrigin)) return false;
            String address = instance.earlyHandle.currentUrl();
            if (!RemoteUrls.sameOrigin(instance.initialUrl, address)) return false;
            updateUrl(instance, address);
            return true;
        } catch (Throwable failure) { return false; }
    }

    /** NavigationHandle fields discovered from the installed APK native callback contracts. */
    public void navigation(Object contents, Object handle) throws Exception {
        if (!ChromeHost.committedNavigation(handle)) return;
        early.lifecycle(contents, ScriptTrace.Lifecycle.COMMIT);
        Session session = pages.active(contents);
        if (session == null || ChromeHost.committedPage(handle) != session.page.get()) return;
        // currentPage verifies the Page, frame, lifecycle and origin before accepting the new URL.
        currentPage(session);
    }

    private void updateUrl(Instance instance, String address) throws Exception {
        if (address.equals(instance.url)) return;
        String previous = instance.url; instance.url = address;
        // CDP delivers each frame's own same-document navigation independently.
        if (!instance.bridge) return;
        if (instance.earlyHandle.realm.equals("page")) {
            // Main-world instances share the DOM event target. Dispatch each change once.
            for (Instance child : instance.parent.children) {
                if (!child.stopped && child.earlyHandle.realm.equals("page")
                        && child.earlyHandle.sameFrame(instance.earlyHandle) && child.earlyHandle.live()
                        && grant(child.earlyHandle.entry.script, "window.onurlchange")) {
                    if (child != instance) return;
                    break;
                }
            }
        }
        // Keep navigation delivery bounded if the renderer is frozen or floods pushState.
        int count = 0; JSONObject last = null;
        for (JSONObject item : instance.replies) if ("urlchange".equals(item.optString("event"))) { count++; last = item; }
        if (count >= 32 && last != null) { previous = last.getString("oldUrl"); instance.replies.remove(last); }
        enqueueReply(instance, new JSONObject().put("event", "urlchange").put("navigation", ++instance.navigation)
                .put("oldUrl", previous).put("url", address));
    }

    void suspendPage(Session session) {
        for (Instance child : session.children) suspendInstance(child);
        if (session.suspended || session.stopped) return;
        session.suspended = true; session.epoch++;
        cancelPreparation(session);
    }

    private void cancelPreparation(Session session) {
        if (session.preparation != null) session.preparation.abort();
        session.preparation = null;
        session.timeOriginPending = false;
        clearDeferredTimeout(session);
    }

    void suspendInstance(Instance instance) {
        if (instance.suspended || instance.stopped) return;
        instance.suspended = true; instance.epoch++;
        if (instance.exchanging) instance.values.reset();
        bridgePump.clearPump(instance);
        cancelCookies(instance);
        requests.leave(instance, false);
        transfers.suspend(instance);
    }

    void stopPage(Session session) {
        for (Instance child : session.children) stopInstance(child);
        session.stopped = true; session.epoch++;
        cancelPreparation(session);
        session.deferred.clear();
    }

    void stopInstance(Instance instance) {
        ScriptDiagnostics.end(instance);
        instance.stopped = true; instance.epoch++;
        instance.earlyHandle.connection.cancelValues(instance);
        bridgePump.clearPump(instance);
        cancelCookies(instance);
        instance.pendingCookieReads.clear();
        requests.leave(instance, true);
        transfers.stop(instance);
        instance.replies.clear(); instance.tabs.clear(); instance.values.reset();
    }

    void stopContents(Object contents) {
        pages.stop(contents);
    }

    ScriptStore.Entry authorized(Instance instance, String id) {
        if (instance.incognito() && !store.incognitoScripts()) return null;
        if (!currentInstance(instance)) return null;
        ScriptStore.Entry entry = store.find(id);
        return entry != null && store.runnable(entry, instance.initialUrl)
                && entry.script.source.equals(instance.sources.get(id)) ? entry : null;
    }

    private void cancelCookies(Instance instance) {
        for (Map.Entry<String, Runnable> pending : instance.cookieRequests.entrySet()) {
            pending.getValue().run();
            try { instance.replies.add(new JSONObject().put("id", pending.getKey())
                    .put("error", "页面已离开，Cookie 操作已取消；已发送的写入或删除可能已生效")); } catch (Exception ignored) { }
        }
        instance.cookieRequests.clear();
        for (PendingCookieRead pending : instance.pendingCookieReads) {
            try { instance.replies.add(new JSONObject().put("id", pending.requestId)
                    .put("error", "页面已离开，Cookie 结果已丢弃")); } catch (Exception ignored) { }
        }
        instance.pendingCookieReads.clear();
    }

    static JSONObject selectCookieReply(String requestId, JSONArray rawCookies, UserScript script,
            ScriptCookieQuery query, boolean allowHttpOnly) throws Exception {
        return selectCookieReply(requestId, rawCookies, script, query, allowHttpOnly, false);
    }

    static JSONObject selectCookieReply(String requestId, JSONArray rawCookies, UserScript script,
            ScriptCookieQuery query, boolean allowHttpOnly, boolean incognito) throws Exception {
        JSONObject reply = new JSONObject().put("id", requestId);
        try {
            reply.put("result", ScriptCookies.select(rawCookies, script, query, allowHttpOnly, incognito));
        } catch (Exception failure) {
            String message = failure.getMessage();
            reply.put("error", message == null || message.isEmpty() ? "Cookie 操作失败" : message);
        }
        return reply;
    }

    JSONObject materializeCookieRead(Instance instance, PendingCookieRead pending) throws Exception {
        ScriptStore.Entry current = authorized(instance, pending.scriptId);
        if (current == null) {
            return new JSONObject().put("id", pending.requestId).put("error", "脚本已停用、修改或删除");
        }
        boolean allowHttpOnly = pending.allowHttpOnlyAtRequest && store.cookieHttpOnly(pending.scriptId);
        return selectCookieReply(pending.requestId, pending.rawCookies, current.script, pending.query, allowHttpOnly, pending.incognito);
    }

    void cookieRequest(Instance instance, ScriptStore.Entry entry, JSONObject data, JSONObject reply) throws Exception {
        String method = data.getString("method");
        boolean read = "list".equals(method);
        JSONObject options = data.getJSONObject("details");
        Map<String, Object> fields = new HashMap<>();
        for (java.util.Iterator<String> keys = options.keys(); keys.hasNext();) {
            String key = keys.next(); fields.put(key, options.get(key));
        }
        boolean httpOnly = store.cookieHttpOnly(entry.id);
        boolean incognito = instance.incognito();
        java.util.function.Predicate<String> scope = address -> !store.excluded(entry.id, address);
        ScriptCookieQuery query = read ? new ScriptCookieQuery(entry.script, instance.url, fields, scope, incognito) : null;
        ScriptCookieMutation mutation = read ? null : new ScriptCookieMutation(method, entry.script,
                instance.url, fields, scope, httpOnly, incognito);
        if (documentCount(instance, s -> s.cookieRequests.size()) >= 4) throw new IllegalStateException("每页最多 4 个并发 Cookie 操作");
        String requestId = reply.getString("id");
        int epoch = instance.epoch;
        boolean[] completed = {false};
        ScriptCookies.Callback callback = (result, error, timedOut) -> {
            completed[0] = true; instance.cookieRequests.remove(requestId);
            if (instance.epoch != epoch || !currentInstance(instance)) return;
            try {
                ScriptStore.Entry current = authorized(instance, entry.id);
                if (current == null) throw new IllegalStateException("脚本已停用、修改或删除");
                if (error != null) throw new IllegalStateException(error);
                if (read) {
                    instance.pendingCookieReads.add(new PendingCookieRead(requestId, entry.id, result, query, httpOnly, incognito));
                    wakePumpNow(instance);
                    return;
                }
            } catch (Throwable failure) {
                reply.remove("result");
                try { reply.put("error", failure instanceof Exception && failure.getMessage() != null
                        ? failure.getMessage() : "Cookie 操作失败"); } catch (Exception ignored) { }
            }
            enqueueReply(instance, reply);
        };
        Runnable cancel = read ? cookies.list(instance.contents(), query, callback)
                : cookies.mutate(instance.contents(), mutation, entry.script, scope, () -> {
                    if (instance.epoch != epoch) throw new IllegalStateException("页面已离开，Cookie 操作已取消");
                    ScriptStore.Entry current = authorized(instance, entry.id);
                    if (current == null) throw new IllegalStateException("脚本已停用、修改或删除");
                    boolean liveAllowHttpOnly = httpOnly && store.cookieHttpOnly(entry.id);
                    mutation.authorize(current.script, scope, liveAllowHttpOnly);
                    return liveAllowHttpOnly;
                }, callback);
        if (!completed[0]) instance.cookieRequests.put(requestId, cancel);
    }

    // All scheduling runs on the main thread. Keep one exchange per document runtime.
    void wakePumpNow(Instance instance) {
        if (closed || instance == null || instance.stopped || instance.suspended || !instance.bridge) return;
        bridgePump.wake(instance);
    }

    void enqueueReply(Instance instance, JSONObject reply) {
        instance.replies.add(reply);
        wakePumpNow(instance);
    }

    void wakeSessionsForValues(String scriptId, Instance source) {
        for (Session root : pages.activeSnapshot()) {
            if (root == null || root.stopped || root.suspended) continue;
            for (Instance child : root.children) {
                if (child != source && !child.stopped && !child.suspended
                        && child.bridge && child.sources.containsKey(scriptId)) {
                    wakePumpNow(child);
                }
            }
        }
    }

    void wakeEarly(Object contents, ScriptEarlyRuntime.Handle handle) {
        Session root = pages.active(contents);
        if (root == null) return; // Attachment will perform the first drain.
        for (Instance child : root.children) if (child.earlyHandle == handle && currentInstance(child)) {
            bridgePump.wake(child);
            return;
        }
    }

    private static boolean needsBridge(UserScript script) {
        return script.usesValues || grant(script, "window.onurlchange", "window.close", "window.focus")
                || script.values("grant").stream().anyMatch(grant -> grant.matches(
                "GM[_.](xml[Hh]ttpRequest|setClipboard|openInTab|download|notification|cookie|log)"));
    }

    static int documentCount(Instance instance, java.util.function.ToIntFunction<Instance> count) {
        int total = 0;
        for (Instance child : instance.parent.children) total += count.applyAsInt(child);
        return total;
    }

    static boolean grant(UserScript script, String... names) {
        for (String name : names) if (script.values("grant").contains(name)) return true;
        return false;
    }

    String earlyStatus(Object contents) { return early.status(contents); }

    public io.github.chromix.core.CdpClient reloadClient(Object contents) { return early.reloadClient(contents); }

    public void restoredNavigationStart(Object frame, Consumer<Object> callback) {
        evaluate(frame, "performance.getEntriesByType('navigation')[0]?.type === 'back_forward' ? performance.timeOrigin : null", callback);
    }

    public boolean missedEarlyScript(Object page, String url) {
        Session session = pages.cached(page);
        if (!store.allowed("global")) return false;
        for (ScriptStore.Entry entry : store.all()) {
            if (entry.script.earlyRuntime() && store.runnable(entry, url)
                    && (session == null || !hasMainFrameChild(session.children, entry.id))) return true;
        }
        return false;
    }

    public boolean hasEarlyMainScript(String url) { return early.hasEarlyMainScript(url); }

    public boolean needsEarlyRegistration(String url) { return early.needsRegistration(url); }

    public boolean earlyReady(Object contents) { return early.ready(contents); }

    public void prepareNavigation(Object contents, int tabId, long deadline) { early.prepareNavigation(contents, tabId, deadline); }

    public void close() {
        if (closed) return;
        closed = true;
        pages.close();
        ScriptDownloadPicker.cancelOwner(this);
        cookies.close();
        requests.close();
        dependencies.clear();
        main.removeCallbacksAndMessages(null); early.close(); preparation.shutdownNow(); transfers.shutdown();
        Thread cleanup = ReloadWorkers.thread(() -> {
            try {
                if (!preparation.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                    android.util.Log.w("Chromix", "Script preparation cleanup delayed");
                    preparation.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS);
                }
                transfers.awaitClosed();
                early.awaitClosed(); store.close();
            } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            catch (Throwable failure) { android.util.Log.w("Chromix", "Script cleanup: " + failure.getClass().getSimpleName()); }
        }, "userscript-engine-cleanup");
        cleanup.setDaemon(true); cleanup.start();
    }

    public void onContentsVisible(Object contents) {
        if (!closed && store.allowed("global")) early.reconnectVisible(contents);
    }

    public void observeActivity(android.app.Activity activity) {
        if (closed || activity == null || activity.isFinishing() || activity.isDestroyed() || !ChromeHostResolver.ready()) return;
        try {
            Object tab = ChromeHost.activeTab(activity);
            if (tab != null && !ScriptBrowser.closed(tab)) early.observe(HostReflection.callMethod(tab, "getWebContents"));
        } catch (Throwable ignored) { /* Non-tabbed activities have no active tab. */ }
    }

    public Session session(Object contents) { return pages.active(contents); }

    public void notificationIntent(Intent intent) {
        requests.notificationIntent(intent);
    }

    public void snapshot(Session session, Consumer<JSONObject> callback) {
        snapshot(session, null, callback);
    }

    /** The panel requests counts for collapsed scripts and a prefix for expanded scripts. */
    public void snapshot(Session session, Map<String, Integer> menuLimits, Consumer<JSONObject> callback) {
        if (session == null || !currentPage(session) || !session.runtimeStarted) { callback.accept(null); return; }
        try {
            JSONArray scripts = new JSONArray();
            String earlyStatus = early.status(session.contents.get());
            for (String id : session.mainSources.keySet()) {
                String prepError = session.prepErrors.get(id);
                boolean hasChild = hasMainFrameChild(session.children, id);
                scripts.put(new JSONObject().put("id", id)
                        .put("status", DeferredScript.UNCONFIRMED.equals(prepError) ? "unconfirmed" : prepError != null ? "error" : "pending")
                        .put("error", prepError != null ? prepError : (hasChild ? "" : earlyStatus))
                        .put("instances", 0)
                        .put("runnable", false)
                        .put("menus", new JSONArray()));
            }
            JSONObject base = new JSONObject().put("token", session.token).put("scripts", scripts);
            snapshotChildren(session, new java.util.ArrayList<>(session.children), base, menuLimits, callback);
        } catch (Exception ignored) { callback.accept(null); }
    }

    private void snapshotChildren(Session root, java.util.List<Instance> children,
            JSONObject base, Map<String, Integer> menuLimits, Consumer<JSONObject> callback) {
        if (closed || !currentPage(root)) { callback.accept(null); return; }
        java.util.List<Instance> live = new java.util.ArrayList<>(children.size());
        for (Instance child : children) if (currentInstance(child)) live.add(child);
        if (live.isEmpty()) { callback.accept(base); return; }
        JSONObject[] collected = new JSONObject[live.size()];
        int[] remaining = {live.size()};
        for (int idx = 0; idx < live.size(); idx++) {
            final int slot = idx;
            Instance child = live.get(idx);
            int limit = menuLimits == null ? Integer.MAX_VALUE
                    : menuLimits.getOrDefault(child.earlyHandle.entry.id, 0);
            snapshotOne(child, limit, extra -> {
                try {
                    if (currentInstance(child)) {
                        String id = child.earlyHandle.entry.id;
                        JSONObject item = extra != null && extra.getJSONArray("scripts").length() > 0
                                ? extra.getJSONArray("scripts").getJSONObject(0)
                                : new JSONObject().put("id", id).put("status", "error").put("menus", new JSONArray()).put("menuCount", 0)
                                        .put("error", child.earlyHandle.failure == null ? "框架脚本通信中断，请刷新页面" : child.earlyHandle.failure);
                        item.put("instances", 1).put("runnable", authorized(child, id) != null);
                        JSONArray menus = item.getJSONArray("menus");
                        for (int i = 0; i < menus.length(); i++) {
                            JSONObject menu = menus.getJSONObject(i);
                            menu.put("frame", child.menuRoute);
                            if (!child.earlyHandle.mainFrame()) {
                                String host = RemoteUrls.site(child.url);
                                menu.put("title", menu.optString("title") + " · " + host).put("hint", child.url);
                            }
                        }
                        collected[slot] = item;
                    }
                } catch (Exception ignored) { }
                if (--remaining[0] == 0) {
                    if (closed || !currentPage(root)) { callback.accept(null); return; }
                    try {
                        JSONArray list = base.getJSONArray("scripts");
                        for (JSONObject item : collected) {
                            if (item != null) ScriptSnapshot.merge(list, item, menuLimits == null ? Integer.MAX_VALUE
                                    : menuLimits.getOrDefault(item.getString("id"), 0));
                        }
                        callback.accept(base);
                    } catch (Exception ignored) { callback.accept(null); }
                }
            });
        }
    }

    private void snapshotOne(Instance instance, int menuLimit, Consumer<JSONObject> callback) {
        if (!currentInstance(instance)) { callback.accept(null); return; }
        evaluateBridge(instance, "snapshot", new JSONArray().put(instance.token).put(menuLimit), true, result -> {
            try {
                JSONObject snapshot = result instanceof String ? new JSONObject((String) result) : null;
                callback.accept(snapshot != null && snapshot.has("scripts") ? snapshot : null);
            } catch (Exception ignored) { callback.accept(null); }
        });
    }

    static Instance menuTarget(Iterable<Instance> candidates, String scriptId, String frameRoute) {
        for (Instance candidate : candidates)
            if (!candidate.stopped && !candidate.suspended && candidate.menuRoute.equals(frameRoute)
                    && candidate.sources.containsKey(scriptId)) return candidate;
        return null;
    }

    static Instance mainMenuTarget(Iterable<Instance> candidates, String scriptId) {
        for (Instance candidate : candidates) {
            if (!candidate.stopped && !candidate.suspended && candidate.earlyHandle.mainFrame()
                    && candidate.sources.containsKey(scriptId) && candidate.earlyHandle.live()) return candidate;
        }
        return null;
    }

    public void command(Session session, String scriptId, String commandId, String frameRoute, Consumer<Boolean> callback) {
        Instance child = !frameRoute.isEmpty() ? menuTarget(session.children, scriptId, frameRoute)
                : mainMenuTarget(session.children, scriptId);
        if (child == null) { callback.accept(false); return; }
        ScriptStore.Entry entry = store.find(scriptId);
        if (!currentInstance(child) || entry == null || !store.runnable(entry, child.initialUrl)
                || !entry.script.source.equals(child.sources.get(scriptId))) { callback.accept(false); return; }
        evaluateBridge(child, "command", new JSONArray().put(scriptId).put(commandId), false,
                value -> callback.accept(Boolean.TRUE.equals(value)));
    }

    public void prepareStartupScripts() {
        early.prepareStartup(context);
    }

    record ConfigResult(JSONObject config, Throwable failure, boolean retryable,
            long retryAtMs, int attempts, boolean reportFailure) {}

    ConfigResult loadConfiguration(ScriptStore.Entry entry, ScriptNetwork.Cancellation cancellation) throws Exception {
        JSONObject assets;
        Throwable loadFailure = null;
        boolean retryable = false;
        long retryAtMs = 0L;
        int attempts = 0;
        boolean reportFailure = false;
        try {
            ScriptDependencyCoordinator.Outcome outcome = dependencies.load(
                    entry, cancellation,
                    store::assets,
                    store::cacheAssets,
                    (target, cancel) -> ScriptDependencies.load(target.script, target.sourceUrl, cancel));
            if (outcome.failure() == null) {
                assets = outcome.assets();
            } else {
                loadFailure = outcome.failure();
                retryable = outcome.retryable();
                retryAtMs = outcome.retryAtMs();
                attempts = outcome.attempts();
                reportFailure = outcome.reportFailure();
                assets = new JSONObject().put("error", "依赖加载失败：" + loadFailure.getMessage());
            }
        } catch (Exception failure) {
            loadFailure = failure;
            retryable = ScriptDependencies.isRetryable(failure);
            reportFailure = !cancellation.cancelled;
            assets = new JSONObject().put("error", "依赖加载失败：" + failure.getMessage());
        }
        return new ConfigResult(ScriptConfiguration.build(entry, assets),
                loadFailure, retryable, retryAtMs, attempts, reportFailure);
    }

    JSONObject configuration(ScriptStore.Entry entry, ScriptNetwork.Cancellation cancellation) throws Exception {
        return loadConfiguration(entry, cancellation).config();
    }

    boolean attachEarly(Object contents, ScriptEarlyRuntime.Handle handle) {
        if (closed) return false;
        Session root = pages.active(contents);
        if (root == null) {
            // A document-start script can request GM APIs before DOMContentLoaded.
            // Bind it to the native Page now; the regular runtime is installed later.
            try {
                Object page = pages.primary(contents);
                Object frame = ChromeHost.mainFrame(contents);
                if (page == null || frame == null) return false;
                String url = ChromeHost.frameUrl(frame);
                if (RemoteUrls.webUri(url) == null) return false;
                root = pages.document(contents, page, frame, url);
            } catch (Throwable ignored) { return false; }
        }
        if (root.timeOrigin == null) { readTimeOrigin(root); return false; }
        if (!handle.belongs(root.timeOrigin) || !currentPage(root)) return false;
        // Only a handle from this confirmed document may supply its original URL.
        if (handle.mainFrame() && !root.runtimeStarted && root.children.isEmpty()) root.initialUrl = handle.url;
        if (handle.connection.incognito && !store.incognitoScripts()) return true;
        ScriptStore.Entry entry = store.find(handle.entry.id);
        if (entry == null || !entry.sameContent(handle.entry) || !store.runnable(entry, handle.url)) return true;
        for (Instance child : root.children) if (!child.stopped && child.sources.containsKey(entry.id)
                && child.earlyHandle.sameFrame(handle) && child.earlyHandle.live()) return true;
        Instance child = root.register(handle);
        int epoch = child.epoch;
        main.post(() -> bridgePump.pump(child, epoch));
        return true;
    }

    void pruneFrames(Object contents) {
        for (Session archived : pages.snapshot()) {
            if (archived.contents.get() != contents) continue;
            for (Instance child : new java.util.ArrayList<>(archived.children)) {
                if (child.earlyHandle.retired) { stopInstance(child); archived.children.remove(child); }
            }
        }
        Session root = pages.active(contents);
        if (root == null) return;
        for (Instance child : new java.util.ArrayList<>(root.children)) if (!child.earlyHandle.live()) {
            if (child.earlyHandle.archived()) {
                suspendInstance(child);
                continue;
            }
            stopInstance(child); root.children.remove(child);
        }
    }

    void readTimeOrigin(Session session) {
        if (session.timeOriginPending || session.timeOrigin != null || !currentPage(session)) return;
        session.timeOriginPending = true;
        int epoch = session.epoch;
        evaluate(session.frame.get(), "performance.timeOrigin", value -> {
            if (closed || session.epoch != epoch) return;
            session.timeOriginPending = false;
            if (!currentPage(session)) return;
            if (value instanceof Number) {
                session.timeOrigin = ((Number) value).doubleValue();
                early.attach(session.contents.get());
                if (!session.deferred.isEmpty()) dispatchDeferredContent(session, epoch);
            } else if (!session.deferred.isEmpty() && session.deferredTimeout != null) {
                main.postDelayed(() -> readTimeOrigin(session), 150L);
            }
        });
    }

    void evaluateBridge(Instance instance, String method, JSONArray arguments, boolean stringify, Consumer<Object> callback) {
        early.evaluate(instance.earlyHandle, method, arguments, stringify, callback);
    }

    void evaluate(Object frame, String code, Consumer<Object> callback) {
        AtomicBoolean completed = new AtomicBoolean();
        Runnable timeout = () -> { if (completed.compareAndSet(false, true)) callback.accept(null); };
        try {
            if (ChromeHost.nativePointer(frame) == 0) { callback.accept(null); return; }
            ClassLoader loader = frame.getClass().getClassLoader();
            Class<?> type = Class.forName("org.chromium.content_public.browser.JavaScriptCallback", false, loader);
            Object proxy = Proxy.newProxyInstance(loader, new Class<?>[]{type}, (object, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    if (method.getName().equals("hashCode")) return System.identityHashCode(object);
                    if (method.getName().equals("equals")) return object == args[0];
                    return "UserscriptCallback";
                }
                if (completed.compareAndSet(false, true)) {
                    main.removeCallbacks(timeout);
                    Object result = null;
                    try {
                        if (args != null && args.length == 1 && args[0] instanceof String
                                && ((String) args[0]).length() <= 1024 * 1024) {
                            result = new JSONTokener((String) args[0]).nextValue();
                        }
                    } catch (Exception ignored) { /* Malformed or absent renderer result. */ }
                    callback.accept(result);
                }
                return null;
            });
            main.postDelayed(timeout, 5000);
            ChromeHost.evaluate(frame, code, proxy);
        } catch (Throwable failure) {
            main.removeCallbacks(timeout);
            if (completed.compareAndSet(false, true)) callback.accept(null);
            Log.i(ChromixPolicy.LOG_TAG, "US_EVALUATE_FAILED type=" + failure.getClass().getSimpleName());
        }
    }
}
