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

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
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
        public final Map<String, String> sources = new HashMap<>();
        final WeakReference<Object> frame, contents, page;
        private ScriptNetwork.Cancellation preparation;
        private final java.util.List<Instance> children = new java.util.ArrayList<>();
        private final java.util.List<String> expectedIds = new java.util.ArrayList<>();
        private final Map<String, String> prepErrors = new HashMap<>();
        private final Map<String, DeferredScript> deferred = new java.util.LinkedHashMap<>();
        private Double timeOrigin;
        private Runnable deferredTimeout;
        boolean stopped, suspended;
        private boolean runtimeStarted, timeOriginPending;
        private volatile int epoch;
        Session(Object contents, Object page, Object frame, String url) {
            this.page = new WeakReference<>(page);
            this.contents = new WeakReference<>(contents); this.frame = new WeakReference<>(frame);
            this.initialUrl = url; this.url = url;
        }
    }

    private record PendingCookieRead(String requestId, String scriptId, JSONArray rawCookies,
            ScriptCookieQuery query, boolean allowHttpOnlyAtRequest) {}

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
        final ScriptValueSync values = new ScriptValueSync();
        final Map<String, Runnable> cookieRequests = new HashMap<>();
        final java.util.List<PendingCookieRead> pendingCookieReads = new java.util.ArrayList<>();
        final java.util.List<JSONObject> replies = new java.util.ArrayList<>();
        final Map<String, OwnedTab> tabs = new HashMap<>();
        long sequence, batch, navigation, wireSequence;
        boolean stopped, suspended, exchanging, wakePending;
        int epoch, missedCallbacks;
        Runnable scheduledPump;
        String failure;
        Instance(Session parent, ScriptEarlyRuntime.Handle earlyHandle, String url, boolean bridge) {
            this.parent = parent;
            this.earlyHandle = earlyHandle;
            this.token = earlyHandle == null ? UUID.randomUUID().toString() : earlyHandle.token;
            this.initialUrl = url;
            this.url = url;
            this.bridge = bridge;
        }
        Object contents() { return parent == null ? null : parent.contents.get(); }
    }

    private static final class OwnedTab {
        final String script;
        final WeakReference<Object> tab;
        OwnedTab(String script, Object tab) { this.script = script; this.tab = new WeakReference<>(tab); }
    }

    private boolean closed;
    private final ScriptStore store;
    private final ModuleLog log;
    private final Context context;
    private ScriptNotifications notifications;
    java.util.function.BiConsumer<String, String> downloadObserver;
    java.util.function.BiConsumer<String, Object> tabObserver;
    java.util.function.BiConsumer<String, String> notificationObserver;
    java.util.function.Consumer<String> clipboardObserver;
    private final ScriptCookies cookies;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ScriptPages pages = new ScriptPages(this);

    public String downloadUserAgent(Object contents) { return pages.downloadUserAgent(contents); }
    private final ScriptTabData tabData = new ScriptTabData();
    private final String runtime;
    private final JSONObject platform;
    private final ScriptEarlyRuntime early;
    private final java.util.concurrent.ExecutorService preparation = java.util.concurrent.Executors.newFixedThreadPool(2, ReloadWorkers.named("Script-prep"));
    private final ScriptTransfers transfers;

    public ScriptEngine(Application application, ScriptStore store) throws Exception {
        this(application, store, new ModuleLog());
    }

    public ScriptEngine(Application application, ScriptStore store, ModuleLog log) throws Exception {
        this.log = log;
        // Application.attach runs before LoadedApk publishes getApplicationContext().
        this.context = application; this.store = store;
        this.cookies = new ScriptCookies();
        transfers = new ScriptTransfers(this, main, context, log, cookies);
        platform = new JSONObject().put("os", "android").put("browserName", "Chrome");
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
        runtime = runtimeResource("userscripts.js")
                .replace("__GM_WIRE_LIMIT__", Integer.toString(ScriptBridgeWire.MAX_TRANSFER_CHARS))
                .replace("__SAFE_GLOBALS__", runtimeResource("sandbox-safe.js"))
                .replace("__GLOBAL_WRAPPER__", runtimeResource("sandbox-global.js"))
                .replace("__GM_VALUES__", runtimeResource("violentmonkey/gm-values.js"))
                .replace("__GM_REQUESTS__", runtimeResource("violentmonkey/requests.js"))
                .replace("__GM_HOST__", runtimeResource("android-gm-bridge.js"))
                .replace("__GM_PAGE__", runtimeResource("android-gm-page.js"))
                .replace("__GM_BROWSER__", runtimeResource("android-gm-browser.js"))
                .replace("__GM_DOWNLOAD__", runtimeResource("android-gm-download.js"))
                .replace("__GM_COOKIE__", runtimeResource("android-gm-cookie.js"))
                .replace("__GM_TABS__", runtimeResource("violentmonkey/tabs.js"))
                .replace("__GM_NOTIFICATIONS__", runtimeResource("violentmonkey/notifications.js"))
                .replace("__GM_API__", runtimeResource("violentmonkey/gm-api.js"))
                .replace("__GM_API_WRAPPER__", runtimeResource("violentmonkey/gm-api-wrapper.js"));
        early = new ScriptEarlyRuntime(store, this, runtime, platform);
    }

    static String runtimeResource(String name) throws Exception {
        try (InputStream input = ScriptEngine.class.getResourceAsStream("/io/github/chromix/" + name)) {
            if (input == null) throw new IllegalStateException("Missing userscript resource: " + name);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] bytes = new byte[4096]; int read;
            while ((read = input.read(bytes)) != -1) output.write(bytes, 0, read);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }

    /** Called at every main-page activation, including BFCache restores without DOMContentLoaded. */
    public void primaryPage(Object contents, Object page) {
        if (closed) return;
        early.observe(contents);
        pages.select(contents, page, store.allowed("global"));
    }

    void resumePage(Session restored) {
        restored.suspended = false; restored.epoch++;
        for (Instance child : restored.children) if (!child.stopped) {
            child.suspended = false; child.epoch++; child.values.invalidate();
            int epoch = child.epoch;
            main.post(() -> pump(child, epoch));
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
        if (closed || RemoteUrls.webUri(url) == null || ChromeHost.incognito(contents)) return;
        primaryPage(contents, page);
        if (!pages.hasUserAgent(page) && (store.externalDownloaderEnabled() || store.optedIn(ScriptStore.CONFIRM_DOWNLOAD))) {
            evaluate(frame, "navigator.userAgent", value -> {
                String ua = DownloadRequest.userAgent(value);
                if (ua != null) pages.userAgent(page, ua);
            });
        }
        if (!store.allowed("global")) return;
        Session session = pages.document(contents, page, frame, url);
        if (session.runtimeStarted || session.stopped) return;
        session.runtimeStarted = true;
        for (ScriptStore.Entry entry : store.all()) if (store.runnable(entry, session.initialUrl)) {
            session.sources.put(entry.id, entry.script.source);
            session.expectedIds.add(entry.id);
            if (!entry.script.earlyRuntime() && !hasMainFrameChild(session, entry.id)) {
                session.deferred.put(entry.id, new DeferredScript(entry));
            }
        }
        if (session.expectedIds.isEmpty()) return;
        early.attach(contents);
        prepareDeferred(session);
    }

    private void prepareDeferred(Session session) {
        if (session.deferred.isEmpty() || session.preparation != null) return;
        var pending = new java.util.ArrayList<DeferredScript>();
        for (DeferredScript task : session.deferred.values()) {
            if (task.config == null && !hasMainFrameChild(session, task.entry.id)) pending.add(task);
        }
        if (pending.isEmpty()) return;
        var cancellation = new ScriptNetwork.Cancellation();
        session.preparation = cancellation;
        preparation.submit(() -> {
            Map<String, JSONObject> configs = new HashMap<>();
            Map<String, String> errors = new HashMap<>();
            for (DeferredScript task : pending) {
                if (cancellation.cancelled) return;
                ScriptStore.Entry entry = task.entry;
                if (!entry.sameContent(store.find(entry.id))) continue;
                try {
                    JSONObject config = configuration(entry, cancellation);
                    if (config.has("error")) errors.put(entry.id, config.getString("error"));
                    else configs.put(entry.id, config);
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
                dispatchDeferredContent(session, session.epoch);
            });
        });
    }

    private static boolean hasMainFrameChild(Session root, String scriptId) {
        for (Instance child : root.children) {
            if (!child.stopped && child.earlyHandle.mainFrame() && child.earlyHandle.entry.id.equals(scriptId)) {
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

    void onEarlyFrameRestored(Object contents) {
        if (closed || contents == null || !store.allowed("global")) return;
        Session root = pages.active(contents);
        if (root == null || root.stopped || root.suspended) return;
        for (Instance child : new java.util.ArrayList<>(root.children)) {
            if (!child.stopped && child.suspended && child.earlyHandle.live()) {
                child.suspended = false;
                child.epoch++;
                child.values.invalidate();
                int epoch = child.epoch;
                main.post(() -> pump(child, epoch));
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
        boolean ready = session.timeOrigin != null && !early.busy(contents);
        var it = session.deferred.values().iterator();
        while (it.hasNext()) {
            DeferredScript task = it.next();
            ScriptStore.Entry current = store.find(task.entry.id);
            if (hasMainFrameChild(session, task.entry.id) || !task.entry.sameContent(current)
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
                    if (!hasMainFrameChild(session, task.entry.id)) {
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
        if (result != DeferredScript.Result.SUCCESS && !hasMainFrameChild(session, id)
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

    private void suspendInstance(Instance instance) {
        if (instance.suspended || instance.stopped) return;
        instance.suspended = true; instance.epoch++;
        if (instance.exchanging) instance.values.reset();
        clearPump(instance);
        cancelCookies(instance);
        if (notifications != null) notifications.leave(instance, false);
        transfers.suspend(instance);
    }

    void stopPage(Session session) {
        for (Instance child : session.children) stopInstance(child);
        session.stopped = true; session.epoch++;
        cancelPreparation(session);
        session.deferred.clear();
    }

    private void stopInstance(Instance instance) {
        instance.stopped = true; instance.epoch++;
        clearPump(instance);
        cancelCookies(instance);
        instance.pendingCookieReads.clear();
        if (notifications != null) notifications.leave(instance, true);
        transfers.stop(instance);
        instance.replies.clear(); instance.tabs.clear(); instance.values.reset();
    }

    ScriptStore.Entry authorized(Instance instance, String id) {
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

    private JSONObject materializeCookieRead(Instance instance, PendingCookieRead pending) throws Exception {
        JSONObject reply = new JSONObject().put("id", pending.requestId);
        ScriptStore.Entry current = authorized(instance, pending.scriptId);
        if (current == null) {
            reply.put("error", "脚本已停用、修改或删除");
            return reply;
        }
        boolean allowHttpOnly = pending.allowHttpOnlyAtRequest && store.cookieHttpOnly(pending.scriptId);
        reply.put("result", ScriptCookies.select(pending.rawCookies, current.script, pending.query, allowHttpOnly));
        return reply;
    }

    private void cookieRequest(Instance instance, ScriptStore.Entry entry, JSONObject data, JSONObject reply) throws Exception {
        if (!grant(entry.script, "GM_cookie", "GM.cookie")) throw new IllegalArgumentException("未授权的 Cookie 操作");
        String method = data.getString("method");
        boolean read = "list".equals(method);
        JSONObject options = data.getJSONObject("details");
        Map<String, Object> fields = new HashMap<>();
        for (java.util.Iterator<String> keys = options.keys(); keys.hasNext();) {
            String key = keys.next(); fields.put(key, options.get(key));
        }
        boolean httpOnly = store.cookieHttpOnly(entry.id);
        java.util.function.Predicate<String> scope = address -> !store.excluded(entry.id, address);
        ScriptCookieQuery query = read ? new ScriptCookieQuery(entry.script, instance.url, fields, scope) : null;
        ScriptCookieMutation mutation = read ? null : new ScriptCookieMutation(method, entry.script,
                instance.url, fields, scope, httpOnly);
        if (documentCount(instance, s -> s.cookieRequests.size()) >= 4) throw new IllegalStateException("每页最多 4 个并发 Cookie 操作");
        String requestId = reply.getString("id");
        int epoch = instance.epoch;
        boolean[] completed = {false};
        ScriptCookies.Callback callback = (result, error) -> {
            completed[0] = true; instance.cookieRequests.remove(requestId);
            if (instance.epoch != epoch || !currentInstance(instance)) return;
            try {
                ScriptStore.Entry current = authorized(instance, entry.id);
                if (current == null) throw new IllegalStateException("脚本已停用、修改或删除");
                if (error != null) throw new IllegalStateException(error);
                if (read) {
                    instance.pendingCookieReads.add(new PendingCookieRead(requestId, entry.id, result, query, httpOnly));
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
                    mutation.authorize(current.script, scope, httpOnly && store.cookieHttpOnly(entry.id));
                }, callback);
        if (!completed[0]) instance.cookieRequests.put(requestId, cancel);
    }

    // All scheduling runs on the main thread. Keep one exchange per document runtime.
    private void clearPump(Instance instance) {
        if (instance.scheduledPump != null) main.removeCallbacks(instance.scheduledPump);
        instance.scheduledPump = null; instance.exchanging = false; instance.wakePending = false;
    }

    private void schedulePump(Instance instance, int epoch, long delay) {
        if (instance.epoch != epoch || instance.stopped || instance.suspended) return;
        if (instance.scheduledPump != null) main.removeCallbacks(instance.scheduledPump);
        instance.scheduledPump = () -> { instance.scheduledPump = null; pump(instance, epoch); };
        main.postDelayed(instance.scheduledPump, delay);
    }

    void wakePumpNow(Instance instance) {
        if (closed || instance == null || instance.stopped || instance.suspended || !instance.bridge) return;
        if (instance.exchanging) instance.wakePending = true;
        else schedulePump(instance, instance.epoch, 0);
    }

    void enqueueReply(Instance instance, JSONObject reply) {
        instance.replies.add(reply);
        wakePumpNow(instance);
    }

    private void wakeSessionsForValues(String scriptId, Instance source) {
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
            if (child.exchanging) child.wakePending = true;
            else schedulePump(child, child.epoch, 0);
            return;
        }
    }

    private void pump(Instance instance, int epoch) {
        if (instance.epoch != epoch || instance.stopped || instance.suspended) return;
        if (!store.allowed("global")) { stopInstance(instance); return; }
        if (!currentInstance(instance)) { suspendInstance(instance); return; }
        if (instance.exchanging) return;
        if (instance.scheduledPump != null) main.removeCallbacks(instance.scheduledPump);
        instance.scheduledPump = null;
        instance.exchanging = true;
        try {
            if (!instance.bridge) {
                exchange(instance, epoch, -1, new JSONObject(), java.util.Collections.emptyList());
                return;
            }
            if (notifications != null) notifications.prune(id -> {
                ScriptStore.Entry entry = store.find(id); return entry != null && entry.enabled;
            });
            transfers.drain(instance);
            java.util.Iterator<Map.Entry<String, OwnedTab>> tabs = instance.tabs.entrySet().iterator();
            while (tabs.hasNext()) {
                Map.Entry<String, OwnedTab> tab = tabs.next();
                if (ScriptBrowser.closed(tab.getValue().tab.get())) {
                    instance.replies.add(new JSONObject().put("event", "tabClosed").put("tab", tab.getKey()));
                    tabs.remove();
                }
            }
            ScriptValueSync.Delta delta = instance.values.pending(store, instance.sources.keySet(),
                    id -> authorized(instance, id) != null);
            java.util.List<JSONObject> delivered = new java.util.ArrayList<>(instance.replies);
            java.util.List<PendingCookieRead> deliveredCookies = new java.util.ArrayList<>(instance.pendingCookieReads);
            for (PendingCookieRead pending : deliveredCookies) {
                delivered.add(materializeCookieRead(instance, pending));
            }
            exchange(instance, epoch, delta.revision(), delta.changes(), delivered, deliveredCookies, delta.pending());
        } catch (Exception failure) { instanceError(instance, "脚本通信失败"); stopInstance(instance); }
    }

    private void exchange(Instance instance, int epoch, long revision, JSONObject changes,
            java.util.List<JSONObject> delivered) throws Exception {
        exchange(instance, epoch, revision, changes, delivered, java.util.Collections.emptyList(), java.util.Collections.emptyMap());
    }

    private void exchange(Instance instance, int epoch, long revision, JSONObject changes,
            java.util.List<JSONObject> delivered, java.util.List<PendingCookieRead> deliveredCookies,
            Map<String, JSONObject> snapshots) throws Exception {
        JSONArray replies = new JSONArray(delivered);
        JSONArray fullValues = new JSONArray();
        for (String id : snapshots.keySet()) if (!instance.values.known(id)) fullValues.put(id);
        JSONArray arguments = new JSONArray().put(instance.token).put(replies).put(changes).put(instance.batch).put(true).put(fullValues);
        long policyRevision = store.scriptConfigurationRevision();
        ScriptBridgeWire.exchange(instance.token, Long.toString(++instance.wireSequence), arguments,
                (method, args, callback) -> {
                    if (instance.epoch != epoch || !currentInstance(instance)) { callback.accept(null); return; }
                    if (store.scriptConfigurationRevision() != policyRevision) { callback.accept(null); return; }
                    evaluateBridge(instance, method, args, true, callback);
                }, value -> {
            if (instance.epoch != epoch || instance.stopped || instance.suspended) return;
            instance.exchanging = false;
            if (!currentInstance(instance)) { suspendInstance(instance); return; }
            if (value == null) {
                // The renderer may already have applied the diff, even if its reply was lost.
                // A later change back to the old value would disappear from the next diff.
                instance.values.reset();
                // Hidden/frozen renderers may not answer in five seconds. Retain replies and
                // the last batch acknowledgement so requests can be replayed on recovery.
                if (++instance.missedCallbacks >= 3) instance.failure = "等待页面恢复响应";
                schedulePump(instance, epoch, 1000);
                return;
            }
            try {
                JSONObject result = value instanceof String ? new JSONObject((String) value) : null;
                if (result == null || !instance.token.equals(result.optString("token"))) { stopInstance(instance); return; }
                instance.replies.removeAll(delivered);
                instance.pendingCookieReads.removeAll(deliveredCookies);
                instance.values.acknowledge(revision, snapshots);
                instance.missedCallbacks = 0; instance.failure = null;
                JSONArray requests = result.getJSONArray("requests");
                if (requests.length() > 16) throw new IllegalArgumentException("Too many bridge operations");
                if (instance.bridge) for (int i = 0; i < requests.length(); i++) handle(instance, requests.getJSONObject(i));
                long batch = result.getLong("batch");
                if (batch > instance.batch) {
                    recordErrors(instance, result.optJSONArray("errors"));
                    recordLogs(instance, result.optJSONArray("logs"), false);
                    recordLogs(instance, result.optJSONArray("logDrops"), true);
                }
                instance.batch = batch;
                boolean hasOutbound = !instance.replies.isEmpty() || !instance.pendingCookieReads.isEmpty();
                // Throttle background polling only when there is nothing ready to deliver.
                boolean buffered = hasOutbound || instance.transfers.ready();
                boolean busy = requests.length() > 0 || instance.transfers.busy();
                long delay = instance.wakePending ? 0 : !instance.bridge ? 5000 : buffered ? 0
                        : result.optBoolean("hidden") ? 2500 : busy ? 100 : 1000;
                instance.wakePending = false;
                schedulePump(instance, epoch, delay);
            } catch (Exception failure) { instanceError(instance, "脚本通信中断，请刷新页面"); stopInstance(instance); }
        });
    }

    private void recordErrors(Instance instance, JSONArray errors) {
        if (errors == null) return;
        for (int i = 0; i < Math.min(errors.length(), 16); i++) {
            JSONObject error = errors.optJSONObject(i);
            if (error == null) continue;
            String id = error.optString("id");
            if (!instance.sources.containsKey(id)) continue;
            ScriptStore.Entry entry = authorized(instance, id);
            if (entry == null) continue;
            String category = switch (error.optString("category")) {
                case "TypeError", "RangeError", "ReferenceError", "SyntaxError", "URIError",
                        "EvalError", "DOMException", "AggregateError" -> error.optString("category");
                default -> "Error";
            };
            int count = error.optInt("count");
            if (count > 0) scriptError(entry, category, count);
        }
    }
    private void recordLogs(Instance instance, JSONArray outputs, boolean dropped) {
        if (!instance.bridge || outputs == null) return;
        int bytes = 0;
        for (int i = 0; i < Math.min(outputs.length(), 100); i++) {
            JSONObject output = outputs.optJSONObject(i);
            if (output == null) continue;
            String id = output.optString("id");
            if (!instance.sources.containsKey(id)) continue;
            ScriptStore.Entry entry = authorized(instance, id);
            if (entry == null || !grant(entry.script, "GM_log", "GM.log")) continue;
            if (dropped) {
                long count = output.optLong("count");
                if (count > 0) log.scriptOutputDropped(entry.script.name, instance.url, Math.min(count, Integer.MAX_VALUE));
            } else if (output.opt("text") instanceof String text) {
                if (text.length() > 8192 || (bytes += (id.length() + text.length()) * 2) > 32000) break;
                log.scriptOutput(entry.script.name, instance.url, text);
            }
        }
    }

    private void scriptError(ScriptStore.Entry entry, String category, int count) {
        log.error(ModuleLog.Source.SCRIPT, entry.id, ModuleLog.scriptName(entry.script.name), category, count);
    }
    private void instanceError(Instance instance, String reason) {
        instance.failure = reason;
        log.error(ModuleLog.Source.SCRIPT, "runtime", "脚本运行环境", reason, 1);
    }

    private static boolean needsBridge(UserScript script) {
        return grant(script, "window.onurlchange", "window.close", "window.focus")
                || script.values("grant").stream().anyMatch(grant -> grant.matches(
                "GM[_.](getValue[s]?|setValue[s]?|deleteValue[s]?|listValues|addValueChangeListener|removeValueChangeListener|xml[Hh]ttpRequest|setClipboard|openInTab|getTab[s]?|saveTab|download|notification|cookie|log)"));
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

    private void handle(Instance session, JSONObject request) throws Exception {
        String id = request.getString("id"), scriptId = request.getString("script"), op = request.getString("op");
        long sequence = Long.parseLong(id);
        if (sequence <= session.sequence) return;
        session.sequence = sequence;
        JSONObject reply = new JSONObject().put("id", id);
        try {
            ScriptStore.Entry entry = authorized(session, scriptId);
            if (entry == null) throw new IllegalStateException("脚本已停用、修改或删除");
            JSONObject data = request.getJSONObject("data");
            if ("cookie".equals(op)) {
                cookieRequest(session, entry, data, reply); return;
            } else if ("values".equals(op)) {
                JSONObject set = data.getJSONObject("set"); JSONArray remove = data.getJSONArray("remove");
                if (set.length() > 0 && !grant(entry.script, "GM_setValue", "GM.setValue", "GM_setValues", "GM.setValues")
                        || remove.length() > 0 && !grant(entry.script, "GM_deleteValue", "GM.deleteValue", "GM_deleteValues", "GM.deleteValues")) {
                    throw new IllegalArgumentException("未授权的存储操作");
                }
                session.values.write(store, scriptId, set, remove, reply);
                wakeSessionsForValues(scriptId, session);
            } else if ("xhr".equals(op)) {
                transfers.xhr(session, entry, id, data);
                return;
            } else if ("downloadChunk".equals(op)) {
                transfers.chunk(session, entry, data);
            } else if ("download".equals(op)) {
                transfers.download(session, entry, id, data, reply);
                return;
            } else if ("notification".equals(op)) {
                if (!grant(entry.script, "GM_notification", "GM.notification")) throw new IllegalArgumentException("未授权的通知操作");
                if (notifications == null) notifications = new ScriptNotifications(context, script -> {
                    ScriptStore.Entry candidate = store.find(script);
                    return candidate != null && candidate.enabled && store.allowed("global")
                            && grant(candidate.script, "GM_notification", "GM.notification");
                });
                notifications.published = notificationObserver;
                WeakReference<Instance> owner = new WeakReference<>(session);
                notifications.show(session, scriptId, id, entry.script.name, data, () -> {
                    Instance active = owner.get();
                    return active != null && authorized(active, scriptId) != null;
                }, (clicked, link) -> {
                    Instance active = owner.get();
                    if (active == null || active.stopped) return;
                    try { enqueueReply(active, new JSONObject().put("id", id).put("result", clicked).put("link", link)); }
                    catch (Exception ignored) { }
                });
                return;
            } else if ("notificationRemove".equals(op)) {
                if (!grant(entry.script, "GM_notification", "GM.notification")) throw new IllegalArgumentException("未授权的通知操作");
                if (notifications != null) notifications.remove(session, scriptId, data.getString("id"));
            } else if ("notificationOpen".equals(op)) {
                if (!grant(entry.script, "GM_notification", "GM.notification") || notifications == null) throw new IllegalArgumentException("未授权的通知操作");
                String address = notifications.consumeLink(session, scriptId, data.getString("token"));
                ScriptBrowser.open(session.contents(), address, true, true, true);
            } else if ("getTab".equals(op) || "saveTab".equals(op) || "getTabs".equals(op)) {
                if (!grant(entry.script, "GM_" + op, "GM." + op)) throw new IllegalArgumentException("未授权的标签页数据操作");
                tabData.prune(ScriptBrowser::closed, idValue -> store.find(idValue) != null);
                if ("getTabs".equals(op)) reply.put("result", tabData.all(scriptId));
                else {
                    Object tab = ScriptBrowser.findTab(session.contents());
                    String tabId = String.valueOf(ChromeHost.tabId(tab));
                    if ("saveTab".equals(op)) tabData.save(tab, tabId, scriptId, data.getJSONObject("value"));
                    else reply.put("result", tabData.get(tab, tabId, scriptId));
                }
            } else if ("clipboard".equals(op)) {
                if (!grant(entry.script, "GM_setClipboard", "GM.setClipboard")) throw new IllegalArgumentException("未授权的剪贴板操作");
                ScriptBrowser.clipboard(session.contents(), entry.script.name, data.getString("text"), data.getString("mime"));
                if (clipboardObserver != null) clipboardObserver.accept(scriptId);
            } else if ("closeSelf".equals(op) || "focusSelf".equals(op)) {
                boolean close = "closeSelf".equals(op);
                if (!grant(entry.script, close ? "window.close" : "window.focus"))
                    throw new IllegalArgumentException("未授权的当前标签页操作");
                // The target always comes from this authenticated document, never the message.
                Object contents = session.contents();
                if (close) ScriptBrowser.close(ScriptBrowser.findTab(contents));
                else ScriptBrowser.focus(contents);
            } else if ("openTab".equals(op)) {
                if (!grant(entry.script, "GM_openInTab", "GM.openInTab")) throw new IllegalArgumentException("未授权的标签页操作");
                String handle = data.getString("tab");
                if (handle.length() > 100 || session.tabs.containsKey(handle) || documentCount(session, s -> s.tabs.size()) >= 16) {
                    throw new IllegalArgumentException("无效的标签页句柄或已达到 16 个标签页上限");
                }
                Object tab = ScriptBrowser.open(session.contents(), data.getString("url"),
                        data.getBoolean("active"), data.getBoolean("insert"), data.getBoolean("setParent"));
                session.tabs.put(handle, new OwnedTab(scriptId, tab));
                if (tabObserver != null) tabObserver.accept(scriptId, tab);
            } else if ("closeTab".equals(op)) {
                if (!grant(entry.script, "GM_openInTab", "GM.openInTab")) throw new IllegalArgumentException("未授权的标签页操作");
                String handle = data.getString("tab"); OwnedTab tab = session.tabs.get(handle);
                if (tab != null) {
                    if (!tab.script.equals(scriptId)) throw new IllegalArgumentException("不能关闭其他脚本的标签页");
                    ScriptBrowser.close(tab.tab.get());
                    session.tabs.remove(handle);
                }
                reply.put("event", "tabClosed").put("tab", handle);
            } else if ("abort".equals(op)) {
                transfers.abort(session, scriptId, data);
            } else throw new IllegalArgumentException("未知脚本操作");
        } catch (Exception failure) {
            log.failure(ModuleLog.Source.SCRIPT, scriptId + ":" + op, "GM 操作失败",
                    "操作　" + ModuleLog.scriptName(op) + "\n页面　" + ModuleLog.safeUrl(session.url), failure);
            if ("xhr".equals(op) || "download".equals(op)) {
                transfers.failed(session, scriptId, id);
            }
            reply.put("error", failure.getMessage() == null ? "脚本操作失败" : failure.getMessage());
            if ("values".equals(op) && session.sources.containsKey(scriptId)) reply.put("values", store.values(scriptId));
        }
        session.replies.add(reply);
    }

    String earlyStatus(Object contents) { return early.status(contents); }
    String earlyDiagnostics(Object contents) { return early.diagnosticSummary(contents); }
    void setDiagnosticListener(Consumer<String> listener) { early.diagnosticListener = listener; }

    public io.github.chromix.core.ScriptDevTools reloadClient(Object contents) { return early.reloadClient(contents); }

    public void restoredNavigationStart(Object frame, Consumer<Object> callback) {
        evaluate(frame, "performance.getEntriesByType('navigation')[0]?.type === 'back_forward' ? performance.timeOrigin : null", callback);
    }

    public boolean missedEarlyScript(Object page, String url) {
        Session session = pages.cached(page);
        if (!store.allowed("global")) return false;
        for (ScriptStore.Entry entry : store.all()) {
            if (entry.script.earlyRuntime() && store.runnable(entry, url)
                    && (session == null || !hasMainFrameChild(session, entry.id))) return true;
        }
        return false;
    }

    public boolean earlyReady(Object contents) { return early.ready(contents); }

    /** Switching to/from the diagnostic engine must invalidate the previous owner's sessions. */
    public void release(Object contents) {
        pages.release(contents);
        early.forget(contents);
    }

    public void prepareNavigation(Object contents, int tabId, long deadline) { early.prepareNavigation(contents, tabId, deadline); }

    public void close() {
        if (closed) return;
        closed = true;
        pages.close();
        ScriptDownloadPicker.cancelOwner(this);
        cookies.close();
        if (notifications != null) notifications.close();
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

    public void observeActivity(android.app.Activity activity) {
        if (closed || activity == null || activity.isFinishing() || activity.isDestroyed() || !ChromeHostResolver.ready()) return;
        try {
            Object model = ChromeHost.model(activity);
            int count = (Integer) HostReflection.callMethod(model, "getCount");
            for (int i = 0; i < count; i++) {
                Object tab = HostReflection.callMethod(model, "getTabAt", i);
                if (!ScriptBrowser.closed(tab)) early.observe(HostReflection.callMethod(tab, "getWebContents"));
            }
        } catch (Throwable ignored) { /* SettingsActivity and non-tabbed activities have no TabModel. */ }
    }

    public Session session(Object contents) { return pages.active(contents); }

    public void notificationIntent(Intent intent) {
        if (notifications != null) notifications.intent(intent);
    }

    public void snapshot(Session session, Consumer<JSONObject> callback) {
        if (session == null || !currentPage(session) || !session.runtimeStarted) { callback.accept(null); return; }
        try {
            JSONArray scripts = new JSONArray();
            String earlyStatus = early.status(session.contents.get());
            for (String id : session.expectedIds) {
                String prepError = session.prepErrors.get(id);
                boolean hasChild = hasMainFrameChild(session, id);
                scripts.put(new JSONObject().put("id", id)
                        .put("status", DeferredScript.UNCONFIRMED.equals(prepError) ? "unconfirmed" : prepError != null ? "error" : "pending")
                        .put("error", prepError != null ? prepError : (hasChild ? "" : earlyStatus))
                        .put("instances", 0)
                        .put("runnable", false)
                        .put("menus", new JSONArray()));
            }
            JSONObject base = new JSONObject().put("token", session.token).put("scripts", scripts);
            snapshotChildren(session, new java.util.ArrayList<>(session.children), base, callback);
        } catch (Exception ignored) { callback.accept(null); }
    }

    private void snapshotChildren(Session root, java.util.List<Instance> children,
            JSONObject base, Consumer<JSONObject> callback) {
        if (closed || !currentPage(root)) { callback.accept(null); return; }
        java.util.List<Instance> live = new java.util.ArrayList<>(children.size());
        for (Instance child : children) if (currentInstance(child)) live.add(child);
        if (live.isEmpty()) { callback.accept(base); return; }
        JSONObject[] collected = new JSONObject[live.size()];
        int[] remaining = {live.size()};
        for (int idx = 0; idx < live.size(); idx++) {
            final int slot = idx;
            Instance child = live.get(idx);
            snapshotOne(child, extra -> {
                try {
                    if (currentInstance(child)) {
                        String id = child.earlyHandle.entry.id;
                        JSONObject item = extra != null && extra.getJSONArray("scripts").length() > 0
                                ? extra.getJSONArray("scripts").getJSONObject(0)
                                : new JSONObject().put("id", id).put("status", "error").put("menus", new JSONArray())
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
                            if (item != null) mergeSnapshot(list, item);
                        }
                        callback.accept(base);
                    } catch (Exception ignored) { callback.accept(null); }
                }
            });
        }
    }

    private static void mergeSnapshot(JSONArray list, JSONObject incoming) throws Exception {
        for (int i = 0; i < list.length(); i++) {
            JSONObject previous = list.getJSONObject(i);
            if (!incoming.getString("id").equals(previous.optString("id"))) continue;
            if (previous.optInt("instances") == 0) { list.put(i, incoming); return; }
            previous.put("instances", previous.optInt("instances") + incoming.optInt("instances"));
            previous.put("runnable", previous.optBoolean("runnable") || incoming.optBoolean("runnable"));
            // An error in any frame stays visible; do not hide it behind another successful instance.
            if ("error".equals(incoming.optString("status"))) {
                previous.put("status", "error").put("error", incoming.optString("error"));
            } else if (!"error".equals(previous.optString("status")) && "injected".equals(incoming.optString("status"))) {
                previous.put("status", "injected");
            }
            JSONArray menus = incoming.getJSONArray("menus"), destination = previous.getJSONArray("menus");
            for (int j = 0; j < menus.length(); j++) destination.put(menus.get(j));
            return;
        }
        list.put(incoming);
    }

    private void snapshotOne(Instance instance, Consumer<JSONObject> callback) {
        if (!currentInstance(instance)) { callback.accept(null); return; }
        evaluateBridge(instance, "snapshot", new JSONArray().put(instance.token), true, result -> {
            try {
                JSONObject snapshot = result instanceof String ? new JSONObject((String) result) : null;
                callback.accept(snapshot != null && snapshot.has("scripts") ? snapshot : null);
            } catch (Exception ignored) { callback.accept(null); }
        });
    }

    public void command(Session session, String scriptId, String commandId, Consumer<Boolean> callback) {
        command(session, scriptId, commandId, "", callback);
    }

    static Instance menuTarget(Iterable<Instance> candidates, String scriptId, String frameRoute) {
        for (Instance candidate : candidates)
            if (candidate.menuRoute.equals(frameRoute) && candidate.sources.containsKey(scriptId)) return candidate;
        return null;
    }

    private static Instance mainMenuTarget(Iterable<Instance> candidates, String scriptId) {
        for (Instance candidate : candidates) {
            if (candidate.earlyHandle.mainFrame() && candidate.sources.containsKey(scriptId)) return candidate;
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

    JSONObject configuration(ScriptStore.Entry entry, ScriptNetwork.Cancellation cancellation) throws Exception {
        JSONObject assets;
        try {
            assets = store.assets(entry);
            if (assets == null) {
                assets = ScriptDependencies.load(entry.script, cancellation);
                store.cacheAssets(entry, assets);
            }
        } catch (Exception failure) {
            assets = new JSONObject().put("error", "依赖加载失败：" + failure.getMessage());
        }
        return staticConfiguration(entry, assets).put("values", store.values(entry.id));
    }

    static JSONObject staticConfiguration(ScriptStore.Entry entry, JSONObject assets) throws Exception {
        UserScript script = entry.script;
        JSONObject config = new JSONObject().put("id", entry.id).put("source", script.source)
                .put("runAt", script.runAt).put("topLevelAwait", script.topLevelAwait())
                .put("grants", new JSONArray(script.values("grant")));
        if (assets.has("error")) config.put("error", assets.getString("error"));
        else {
            config.put("requires", assets.getJSONArray("requires")).put("resources", assets.getJSONObject("resources"));
        }
        config.put("uuid", entry.id).put("updatedAt", entry.updatedAt);
        String update = script.values("updateURL").isEmpty() ? entry.sourceUrl : script.values("updateURL").get(0);
        if (!update.isEmpty() && !update.equalsIgnoreCase("none")) {
            try { config.put("updateUrl", ScriptRemote.url(update)); } catch (IllegalArgumentException ignored) { }
        }
        int metaStart = Math.max(0, script.source.indexOf("// ==UserScript=="));
        return config.put("info", new JSONObject(script.info()))
                .put("meta", script.source.substring(metaStart, script.source.indexOf("// ==/UserScript==") + 18));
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
        ScriptStore.Entry entry = store.find(handle.entry.id);
        if (entry == null || !entry.sameContent(handle.entry) || !store.runnable(entry, handle.url)) return true;
        for (Instance child : root.children) if (!child.stopped && child.sources.containsKey(entry.id)
                && child.earlyHandle.sameFrame(handle)) return true;
        Instance child = new Instance(root, handle, handle.url, needsBridge(entry.script));
        child.sources.put(entry.id, entry.script.source);
        root.children.add(child); root.sources.put(entry.id, entry.script.source);
        int epoch = child.epoch;
        main.post(() -> pump(child, epoch));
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
            String id = child.earlyHandle.entry.id;
            ScriptStore.Entry entry = store.find(id);
            if ((entry == null || !entry.script.matches(root.initialUrl))
                    && root.children.stream().noneMatch(other -> other.sources.containsKey(id))) root.sources.remove(id);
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

    private void evaluateBridge(Instance instance, String method, JSONArray arguments, boolean stringify, Consumer<Object> callback) {
        early.evaluate(instance.earlyHandle, method, arguments, stringify, callback);
    }

    private void evaluate(Object frame, String code, Consumer<Object> callback) {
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
