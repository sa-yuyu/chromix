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
import java.util.WeakHashMap;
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
        private final WeakReference<Object> frame, contents, page;
        private ScriptNetwork.Cancellation preparation;
        private final java.util.List<Instance> children = new java.util.ArrayList<>();
        private final java.util.List<String> expectedIds = new java.util.ArrayList<>();
        private final Map<String, String> prepErrors = new HashMap<>();
        private final Map<String, DeferredScript> deferred = new java.util.LinkedHashMap<>();
        private Double timeOrigin;
        private Runnable deferredTimeout;
        private boolean stopped, suspended, runtimeStarted, timeOriginPending;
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
        final Map<String, ScriptNetwork.Cancellation> requests = new HashMap<>();
        final Map<String, ScriptDownloadStream> downloads = new HashMap<>();
        final Map<String, NetworkResponse> responses = new HashMap<>();
        final Map<String, JSONObject> valueSnapshots = new HashMap<>();
        final Map<String, Runnable> cookieRequests = new HashMap<>();
        final java.util.List<PendingCookieRead> pendingCookieReads = new java.util.ArrayList<>();
        final java.util.List<JSONObject> replies = new java.util.ArrayList<>();
        final Map<String, OwnedTab> tabs = new HashMap<>();
        long revision = -1, sequence, batch, navigation, wireSequence;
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

    private static final class NetworkResponse {
        final String script, id, mime;
        final ScriptNetwork.Cancellation cancel;
        final ScriptResponseStream stream;
        long offset;
        boolean headersQueued;
        boolean download;
        JSONObject completion;
        NetworkResponse(String script, String id, String mime, ScriptNetwork.Cancellation cancel, int timeout, Runnable onReady) {
            this(script, id, mime, cancel, timeout, false, onReady);
        }
        NetworkResponse(String script, String id, String mime, ScriptNetwork.Cancellation cancel, int timeout, boolean immediate, Runnable onReady) {
            this.script = script; this.id = id; this.mime = mime; this.cancel = cancel;
            stream = new ScriptResponseStream(cancel, timeout, immediate, onReady);
        }
        boolean ready() {
            return !cancel.cancelled && (headersQueued || stream.failure != null)
                    && stream.ready(!download || completion != null);
        }
    }

    private Runnable streamWaker(Instance session) {
        AtomicBoolean queued = new AtomicBoolean();
        return () -> {
            if (queued.compareAndSet(false, true)) {
                main.post(() -> {
                    queued.set(false);
                    wakePumpNow(session);
                });
            }
        };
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
    private final Map<Object, Session> documents = new WeakHashMap<>();
    private final Map<Object, WeakReference<Object>> primaryPages = new WeakHashMap<>();
    private final Map<Object, String> downloadUserAgents = new WeakHashMap<>();

    public String downloadUserAgent(Object contents) {
        WeakReference<Object> primary = primaryPages.get(contents);
        return primary == null ? null : downloadUserAgents.get(primary.get());
    }
    private final ScriptTabData tabData = new ScriptTabData();
    private final Map<Object, Session> sessions = new WeakHashMap<>();
    private final String runtime;
    private final JSONObject platform;
    private final ScriptEarlyRuntime early;
    private final java.util.concurrent.ExecutorService preparation = java.util.concurrent.Executors.newFixedThreadPool(2, ReloadWorkers.named("Script-prep"));
    private final java.util.concurrent.ThreadPoolExecutor network = new java.util.concurrent.ThreadPoolExecutor(
            3, 3, 0, java.util.concurrent.TimeUnit.MILLISECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), ReloadWorkers.named("Script-network"));

    public ScriptEngine(Application application, ScriptStore store) throws Exception {
        this(application, store, new ModuleLog());
    }

    public ScriptEngine(Application application, ScriptStore store, ModuleLog log) throws Exception {
        this.log = log;
        // Application.attach runs before LoadedApk publishes getApplicationContext().
        this.context = application; this.store = store;
        this.cookies = new ScriptCookies();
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
        primaryPages.put(contents, new WeakReference<>(page));
        Session previous = sessions.get(contents), restored = documents.get(page);
        if (!store.allowed("global")) {
            if (previous != null) stopPage(previous);
            if (restored != null && restored != previous) stopPage(restored);
            sessions.remove(contents);
            return;
        }
        if (previous == restored) return;
        if (previous != null) suspendPage(previous);
        sessions.remove(contents);
        if (restored == null || restored.stopped || restored.contents.get() != contents) return;
        sessions.put(contents, restored);
        restored.suspended = false; restored.epoch++;
        for (Instance child : restored.children) if (!child.stopped) {
            child.suspended = false; child.epoch++; child.revision = -1;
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
        if (!downloadUserAgents.containsKey(page) && (store.externalDownloaderEnabled() || store.optedIn(ScriptStore.CONFIRM_DOWNLOAD))) {
            evaluate(frame, "navigator.userAgent", value -> {
                String ua = DownloadRequest.userAgent(value);
                if (ua != null) downloadUserAgents.put(page, ua);
            });
        }
        if (!store.allowed("global")) return;
        Session session = documentSession(contents, page, frame, url);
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
        Session session = sessions.get(contents);
        if (session == null || session.stopped || session.suspended || session.deferred.isEmpty()) return;
        dispatchDeferredContent(session, session.epoch);
    }

    void onEarlyFrameRestored(Object contents) {
        if (closed || contents == null || !store.allowed("global")) return;
        Session root = sessions.get(contents);
        if (root == null || root.stopped || root.suspended) return;
        for (Instance child : new java.util.ArrayList<>(root.children)) {
            if (!child.stopped && child.suspended && child.earlyHandle.live()) {
                child.suspended = false;
                child.epoch++;
                child.revision = -1;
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

    private boolean currentPage(Session session) {
        if (closed || session == null || session.stopped || session.suspended) return false;
        try {
            Object contents = session.contents.get(), frame = session.frame.get();
            WeakReference<Object> primary = primaryPages.get(contents);
            if (contents == null || frame == null || session.page.get() == null || primary == null
                    || primary.get() != session.page.get() || sessions.get(contents) != session
                    || ChromeHost.destroyed(contents)
                    || ChromeHost.incognito(contents)
                    || ChromeHost.mainFrame(contents) != frame
                    || ChromeHost.nativePointer(frame) == 0
                    || !ChromeHost.active(frame)) return false;
            String address = ChromeHost.frameUrl(frame);
            if (!RemoteUrls.sameOrigin(session.initialUrl, address)) return false;
            session.url = address;
            return true;
        } catch (Throwable failure) { return false; }
    }

    private boolean currentInstance(Instance instance) {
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
        Session session = sessions.get(contents);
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

    private void suspendPage(Session session) {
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
        if (instance.exchanging) instance.valueSnapshots.clear();
        clearPump(instance);
        cancelCookies(instance);
        if (notifications != null) notifications.leave(instance, false);
        for (Map.Entry<String, ScriptNetwork.Cancellation> request : instance.requests.entrySet()) {
            request.getValue().abort();
            try { instance.replies.add(new JSONObject().put("id", request.getKey().split(":", 2)[1])
                    .put("error", "页面已离开，请求已取消")); } catch (Exception ignored) { }
        }
        instance.requests.clear(); instance.downloads.clear(); instance.responses.clear();
    }

    private void stopPage(Session session) {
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
        for (ScriptNetwork.Cancellation request : instance.requests.values()) request.abort();
        instance.requests.clear(); instance.downloads.clear(); instance.responses.clear();
        instance.replies.clear(); instance.tabs.clear(); instance.valueSnapshots.clear();
    }

    private ScriptStore.Entry authorized(Instance instance, String id) {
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

    private void wakePumpNow(Instance instance) {
        if (closed || instance == null || instance.stopped || instance.suspended || !instance.bridge) return;
        if (instance.exchanging) instance.wakePending = true;
        else schedulePump(instance, instance.epoch, 0);
    }

    private void enqueueReply(Instance instance, JSONObject reply) {
        instance.replies.add(reply);
        wakePumpNow(instance);
    }

    private void wakeSessionsForValues(String scriptId, Instance source) {
        for (Session root : new java.util.ArrayList<>(sessions.values())) {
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
        Session root = sessions.get(contents);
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
            instance.requests.entrySet().removeIf(item -> {
                if (authorized(instance, item.getKey().split(":", 2)[0]) != null) return false;
                item.getValue().abort();
                try { instance.replies.add(new JSONObject().put("id", item.getKey().split(":", 2)[1])
                        .put("error", "脚本已停用、修改或删除")); } catch (Exception ignored) { }
                return true;
            });
            instance.downloads.keySet().removeIf(key -> !instance.requests.containsKey(key));
            drainResponses(instance);
            java.util.Iterator<Map.Entry<String, OwnedTab>> tabs = instance.tabs.entrySet().iterator();
            while (tabs.hasNext()) {
                Map.Entry<String, OwnedTab> tab = tabs.next();
                if (ScriptBrowser.closed(tab.getValue().tab.get())) {
                    instance.replies.add(new JSONObject().put("event", "tabClosed").put("tab", tab.getKey()));
                    tabs.remove();
                }
            }
            JSONObject changes = new JSONObject();
            Map<String, JSONObject> snapshots = new HashMap<>();
            long revision = store.valuesRevision();
            if (instance.revision != revision) {
                for (String id : instance.sources.keySet()) if (authorized(instance, id) != null) {
                    JSONObject next = store.values(id); snapshots.put(id, next);
                    changes.put(id, ScriptValues.difference(instance.valueSnapshots.get(id), next));
                }
            }
            java.util.List<JSONObject> delivered = new java.util.ArrayList<>(instance.replies);
            java.util.List<PendingCookieRead> deliveredCookies = new java.util.ArrayList<>(instance.pendingCookieReads);
            for (PendingCookieRead pending : deliveredCookies) {
                delivered.add(materializeCookieRead(instance, pending));
            }
            exchange(instance, epoch, revision, changes, delivered, deliveredCookies, snapshots);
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
        for (String id : snapshots.keySet()) if (!instance.valueSnapshots.containsKey(id)) fullValues.put(id);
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
                instance.valueSnapshots.clear();
                instance.revision = -1;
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
                instance.revision = revision;
                instance.valueSnapshots.putAll(snapshots);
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
                boolean busy = requests.length() > 0 || !instance.requests.isEmpty() || hasOutbound;
                // Deliver ready replies and buffered transfers immediately instead of sleeping 100 ms.
                // An empty producer queue or pending file publication must not create a polling loop.
                boolean buffered = hasOutbound || instance.responses.values().stream().anyMatch(NetworkResponse::ready);
                long delay = instance.wakePending ? 0 : !instance.bridge ? 5000 : result.optBoolean("hidden") ? 2500
                        : buffered ? 0 : busy ? 100 : 1000;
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

    private int documentCount(Instance instance, java.util.function.ToIntFunction<Instance> count) {
        int total = 0;
        for (Instance child : instance.parent.children) total += count.applyAsInt(child);
        return total;
    }

    private static boolean grant(UserScript script, String... names) {
        for (String name : names) if (script.values("grant").contains(name)) return true;
        return false;
    }

    private static byte[] boundedRequestBody(JSONObject data) throws Exception {
        byte[] body = null;
        if (data.has("body")) {
            String rawBody = data.getString("body");
            if (rawBody.length() > 22 * 1024 * 1024) throw new IllegalArgumentException("请求体超过 16 MiB 上限");
            body = java.util.Base64.getDecoder().decode(rawBody);
        } else if (data.has("data") && !data.isNull("data")) {
            String rawText = data.getString("data");
            if (rawText.length() > 16 * 1024 * 1024) throw new IllegalArgumentException("请求体超过 16 MiB 上限");
            body = rawText.getBytes(StandardCharsets.UTF_8);
        }
        if (body != null && body.length > 16 * 1024 * 1024) throw new IllegalArgumentException("请求体超过 16 MiB 上限");
        return body;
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
                long beforeRevision = store.valuesRevision();
                JSONObject saved = store.changeValues(scriptId, set, remove), patch = new JSONObject();
                for (java.util.Iterator<String> keys = set.keys(); keys.hasNext();) {
                    String name = keys.next(); patch.put(name, saved.opt(name) == null ? JSONObject.NULL : saved.get(name));
                }
                for (int i = 0; i < remove.length(); i++) patch.put(remove.getString(i), JSONObject.NULL);
                reply.put("valuePatch", patch);
                // The reply covers only this write. Preserve unseen writes from other documents for the next diff.
                if (session.revision == beforeRevision && store.valuesRevision() == beforeRevision + 1
                        && session.valueSnapshots.containsKey(scriptId)) {
                    session.valueSnapshots.put(scriptId, saved);
                    session.revision = beforeRevision + 1;
                }
                wakeSessionsForValues(scriptId, session);
            } else if ("xhr".equals(op)) {
                if (!grant(entry.script, "GM_xmlhttpRequest", "GM.xmlHttpRequest", "GM.xmlhttpRequest")) throw new IllegalArgumentException("未授权的网络请求");
                if (documentCount(session, s -> s.requests.size()) >= 8) throw new IllegalArgumentException("最多 8 个并发请求");
                Map<String, String> headers = new HashMap<>();
                JSONObject input = data.getJSONObject("headers");
                for (java.util.Iterator<String> keys = input.keys(); keys.hasNext();) {
                    String name = keys.next(); headers.put(name, input.getString(name));
                }
                if (data.optBoolean("anonymous")) headers.keySet().removeIf(name -> name.equalsIgnoreCase("Cookie") || name.equalsIgnoreCase("Cookie2"));
                byte[] body = boundedRequestBody(data);
                String address = data.getString("url"), method = data.getString("method");
                String overrideMime = data.optString("overrideMimeType");
                if (overrideMime.length() > 256 || overrideMime.contains("\r") || overrideMime.contains("\n")) throw new IllegalArgumentException("无效的 MIME 类型");
                ScriptNetwork.Redirect redirect = ScriptNetwork.redirect(data.optString("redirect", "follow"));
                boolean streamResponse = "stream".equals(data.optString("responseType"));
                ScriptNetwork.Authentication authentication = data.has("user") || data.has("password")
                        ? new ScriptNetwork.Authentication(data.optString("user"), data.optString("password")) : null;
                boolean upload = data.optBoolean("upload");
                int timeout = requestTimeout(data);
                ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation(); session.requests.put(scriptId + ":" + id, cancel);
                NetworkResponse transfer = new NetworkResponse(scriptId, id, overrideMime, cancel, timeout, streamResponse, streamWaker(session));
                session.responses.put(scriptId + ":" + id, transfer);
                ScriptNetwork.CookieAccess cookieAccess = networkCookies(session, scriptId, cancel, data.optBoolean("anonymous"));
                long started = android.os.SystemClock.elapsedRealtime();
                submitNetwork(session, scriptId, id, cancel, timeout, () -> {
                    ScriptNetwork.Observer observer = new ScriptNetwork.Observer() {
                        private int sequence;
                        private void send(String phase, JSONObject result, long loaded, long total) {
                            try {
                                JSONObject event = new JSONObject().put("id", id).put("event", "xhrEvent").put("more", true).put("phase", phase)
                                        .put("sequence", ++sequence).put("result", result).put("loaded", loaded).put("total", total);
                                main.post(() -> {
                                    if (!currentInstance(session) || cancel.cancelled || authorized(session, scriptId) == null) return;
                                    // Keep headers and the upload endpoints; coalesce only intermediate progress.
                                    boolean intermediate = phase.equals("progress") || phase.equals("upload") && loaded > 0 && loaded < total;
                                    if (intermediate) session.replies.removeIf(item -> "xhrEvent".equals(item.optString("event"))
                                            && id.equals(item.optString("id")) && phase.equals(item.optString("phase"))
                                            && (phase.equals("progress") || item.optLong("loaded") > 0 && item.optLong("loaded") < item.optLong("total")));
                                    if (phase.equals("headers")) transfer.headersQueued = true;
                                    enqueueReply(session, event);
                                });
                            } catch (Exception ignored) { }
                        }
                        @Override public void headers(ScriptNetwork.Response result) {
                            try { send("headers", xhrResponse(result, overrideMime), 0, -1); } catch (Exception ignored) { }
                        }
                        @Override public void progress(ScriptNetwork.Response result, long loaded, long total) {
                            try { transfer.stream.flush(); } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
                            // Renderer-visible progress follows acknowledged body chunks.
                        }
                        @Override public void upload(long loaded, long total) { if (upload) send("upload", null, loaded, total); }
                    };
                    try {
                        ScriptNetwork.Response result = ScriptNetwork.xhr(address, method, headers, body, timeout,
                                url -> ScriptNetwork.allowed(entry.script, session.url, url), cancel, transfer.stream,
                                64L * 1024 * 1024, observer, authentication, cookieAccess, redirect);
                        transfer.stream.complete(result);
                        if (log.recording() || result.status >= 400) log.networkResult(
                                "GM 请求 · " + ModuleLog.scriptName(entry.script.name), result.status,
                                "请求地址　" + ModuleLog.safeUrl(address) + "\n最终地址　" + ModuleLog.safeUrl(result.url)
                                        + "\n方法　" + method + "\n接收　" + result.loaded + " bytes\n耗时　"
                                        + (android.os.SystemClock.elapsedRealtime() - started) + " ms");
                    } catch (Exception failure) {
                        if (!cancel.cancelled) log.failure(ModuleLog.Source.SCRIPT, scriptId + ":xhr", "GM 请求失败",
                                ModuleLog.scriptName(entry.script.name) + "\n请求地址　" + ModuleLog.safeUrl(address), failure);
                        transfer.stream.fail(failure instanceof java.io.UncheckedIOException io ? io.getCause() : failure);
                    }
                });
                return;
            } else if ("downloadChunk".equals(op)) {
                if (!grant(entry.script, "GM_download", "GM.download")) throw new IllegalArgumentException("未授权的下载操作");
                ScriptDownloadStream stream = session.downloads.get(scriptId + ":" + data.getString("transfer"));
                if (stream == null) throw new IllegalStateException("下载已结束或不存在");
                long offset = data.getLong("offset");
                if (data.getDouble("offset") != offset) throw new IllegalArgumentException("无效的分块偏移");
                stream.append(offset, data.getString("base64"), data.getBoolean("last"));
            } else if ("download".equals(op)) {
                if (!grant(entry.script, "GM_download", "GM.download")) throw new IllegalArgumentException("未授权的下载操作");
                if (documentCount(session, s -> s.requests.size()) >= 8) throw new IllegalArgumentException("最多 8 个并发请求");
                String name = ScriptDownload.filename(data.getString("name"));
                boolean saveAs = data.optBoolean("saveAs");
                Map<String, String> headers = new HashMap<>();
                JSONObject input = data.optJSONObject("headers");
                if (input != null) for (java.util.Iterator<String> keys = input.keys(); keys.hasNext();) {
                    String key = keys.next(); headers.put(key, input.getString(key));
                }
                boolean streamed = data.has("streamSize"), blob = data.has("base64") || streamed, anonymous = data.optBoolean("anonymous");
                if (anonymous) headers.keySet().removeIf(key -> key.equalsIgnoreCase("Cookie") || key.equalsIgnoreCase("Cookie2"));
                byte[] body = boundedRequestBody(data);
                ScriptNetwork.Authentication authentication = data.has("user") || data.has("password")
                        ? new ScriptNetwork.Authentication(data.optString("user"), data.optString("password")) : null;
                String address = data.optString("url"), encoded = data.optString("base64"), method = data.optString("method", "GET");
                if (encoded.length() > 22 * 1024 * 1024) throw new IllegalArgumentException("下载数据超过 16 MiB 上限");
                ScriptNetwork.Redirect redirect = ScriptNetwork.redirect(data.optString("redirect", "follow"));
                int timeout = requestTimeout(data);
                ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
                long streamSize = streamed ? data.getLong("streamSize") : 0;
                if (streamed && data.getDouble("streamSize") != streamSize) throw new IllegalArgumentException("无效的下载大小");
                ScriptDownloadStream stream = streamed ? new ScriptDownloadStream(streamSize, Math.max(0, timeout), cancel) : null;
                NetworkResponse responseBody = !blob && data.optBoolean("returnBody")
                        ? new NetworkResponse(scriptId, id, "application/octet-stream", cancel, timeout, streamWaker(session)) : null;
                if (responseBody != null) {
                    responseBody.download = true; responseBody.headersQueued = true;
                    session.responses.put(scriptId + ":" + id, responseBody);
                }
                session.requests.put(scriptId + ":" + id, cancel);
                if (stream != null) session.downloads.put(scriptId + ":" + id, stream);
                ScriptNetwork.CookieAccess cookieAccess = networkCookies(session, scriptId, cancel, blob || anonymous);
                submitNetwork(session, scriptId, id, cancel, timeout, () -> {
                    ScriptDownload download = null;
                    ScriptNetwork.Progress progress = new ScriptNetwork.Progress() {
                        private int sequence;
                        @Override public void update(long loaded, long total) {
                            if (!data.optBoolean("progress") && !blob) return;
                            int next = ++sequence;
                            main.post(() -> {
                                if (!currentInstance(session) || cancel.cancelled || authorized(session, scriptId) == null) return;
                                try {
                                    session.replies.removeIf(item -> "downloadProgress".equals(item.optString("event")) && id.equals(item.optString("id")));
                                    enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadProgress").put("more", true)
                                            .put("sequence", next).put("loaded", loaded).put("total", total));
                                } catch (Exception ignored) { }
                            });
                        }
                    };
                    try {
                        cancel.check(); download = new ScriptDownload(context, name);
                        String mime;
                        JSONObject outcome = new JSONObject().put("name", name);
                        try (java.io.OutputStream output = download.open()) {
                            if (stream != null) {
                                main.post(() -> {
                                    if (!currentInstance(session) || cancel.cancelled || authorized(session, scriptId) == null) return;
                                    try { enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadReady").put("more", true)); }
                                    catch (Exception ignored) { }
                                });
                                long loaded = stream.transferTo(output, progress);
                                mime = data.optString("mime", "application/octet-stream");
                                outcome.put("loaded", loaded).put("total", loaded).put("lengthComputable", true);
                            } else if (blob) {
                                byte[] bytes = java.util.Base64.getDecoder().decode(encoded);
                                cancel.check(); output.write(bytes); mime = data.optString("mime", "application/octet-stream");
                                progress.update(bytes.length, bytes.length);
                                outcome.put("loaded", bytes.length).put("total", bytes.length).put("lengthComputable", true);
                            } else {
                                ScriptNetwork.Response result = ScriptNetwork.transfer(address, method, headers, body,
                                        timeout, url -> ScriptNetwork.allowed(entry.script, session.url, url), cancel,
                                        responseBody == null ? output : responseBody.stream.tee(output),
                                        ScriptDownload.MAX_BYTES, progress, null, authentication, cookieAccess, redirect);
                                if (result.status < 200 || result.status >= 300) throw new ScriptNetwork.HttpStatusException(result.status);
                                mime = result.mime;
                                outcome.put("loaded", result.loaded).put("total", Math.max(0, result.total))
                                        .put("lengthComputable", result.total >= 0).put("status", result.status).put("finalUrl", result.url)
                                        .put("statusText", result.statusText).put("responseHeaders", result.headers);
                                if (responseBody != null) responseBody.stream.complete(result);
                            }
                        }
                        cancel.check();
                        ScriptDownload completed = download;
                        String contentType = mime;
                        main.post(() -> {
                            boolean handedToPicker = false;
                            try {
                                if (cancel.cancelled || session.requests.get(scriptId + ":" + id) != cancel) return;
                                if (!currentInstance(session)) throw new IllegalStateException("页面已离开，请求已取消");
                                if (authorized(session, scriptId) == null) throw new IllegalStateException("脚本已停用、修改或删除");
                                if (saveAs) {
                                    Object contents = session.contents();
                                    android.app.Activity activity = ScriptBrowser.activity(contents);
                                    if (!ChromeHost.foreground(activity, contents)) throw new IllegalStateException("请选择来源标签页后再下载");
                                    ScriptDownloadPicker.show(this, activity, completed, name, contentType, cancel,
                                            () -> authorized(session, scriptId) != null, (uri, error, aborted, timedOut) -> {
                                                // Revoke/leave may already have removed this request and queued its error.
                                                if (session.requests.get(scriptId + ":" + id) != cancel) return;
                                                try {
                                                    if (error != null) {
                                                        reply.put("error", error).put("aborted", aborted).put("timeout", timedOut);
                                                        if (aborted) log.diagnostic(ModuleLog.Source.SCRIPT,
                                                                "GM 下载 · " + ModuleLog.scriptName(entry.script.name), "保存已取消", "阶段　选择位置或写入目标文件");
                                                        else log.event(ModuleLog.Source.SCRIPT, "GM 下载 · " + ModuleLog.scriptName(entry.script.name),
                                                                timedOut ? "保存超时" : "保存失败", "阶段　选择位置或写入目标文件");
                                                    } else downloadResult(reply, outcome, entry.script.name, name, uri);
                                                } catch (Exception failure) {
                                                    try { reply.put("error", String.valueOf(failure.getMessage())); } catch (Exception ignored) { }
                                                }
                                                finishDownload(session, scriptId, id, reply, responseBody);
                                            });
                                    handedToPicker = true;
                                    session.downloads.remove(scriptId + ":" + id);
                                    enqueueReply(session, new JSONObject().put("id", id).put("event", "downloadSaving").put("more", true));
                                    return;
                                }
                                downloadResult(reply, outcome, entry.script.name, name, completed.publish(contentType));
                            } catch (Exception failure) {
                                log.failure(ModuleLog.Source.SCRIPT, scriptId + ":save", "GM 下载保存失败",
                                        ModuleLog.scriptName(entry.script.name) + "\n阶段　发布文件或打开保存位置选择器", failure);
                                try { reply.put("error", String.valueOf(failure.getMessage())); } catch (Exception ignored) { }
                            } finally {
                                if (!handedToPicker) {
                                    completed.close();
                                }
                            }
                            finishDownload(session, scriptId, id, reply, responseBody);
                        });
                    } catch (Exception failure) {
                        if (download != null) download.close();
                        if (!cancel.cancelled) log.failure(ModuleLog.Source.SCRIPT, scriptId + ":download", "GM 下载传输失败",
                                ModuleLog.scriptName(entry.script.name) + "\n请求地址　" + (blob ? "本地数据" : ModuleLog.safeUrl(address)), failure);
                        try { reply.put("error", String.valueOf(failure.getMessage()))
                                .put("timeout", failure instanceof java.net.SocketTimeoutException); } catch (Exception ignored) { }
                        main.post(() -> {
                            if (session.requests.get(scriptId + ":" + id) != cancel || cancel.cancelled) return;
                            finishDownload(session, scriptId, id, reply, responseBody);
                        });
                    }
                });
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
                String target = scriptId + ":" + data.getString("id");
                session.downloads.remove(target);
                ScriptNetwork.Cancellation cancel = session.requests.remove(target);
                if (cancel != null) cancel.abort();
            } else throw new IllegalArgumentException("未知脚本操作");
        } catch (Exception failure) {
            log.failure(ModuleLog.Source.SCRIPT, scriptId + ":" + op, "GM 操作失败",
                    "操作　" + ModuleLog.scriptName(op) + "\n页面　" + ModuleLog.safeUrl(session.url), failure);
            if ("xhr".equals(op) || "download".equals(op)) {
                String requestKey = scriptId + ":" + id;
                ScriptNetwork.Cancellation cancel = session.requests.remove(requestKey);
                if (cancel != null) cancel.abort();
                session.downloads.remove(requestKey); session.responses.remove(requestKey);
            }
            reply.put("error", failure.getMessage() == null ? "脚本操作失败" : failure.getMessage());
            if ("values".equals(op) && session.sources.containsKey(scriptId)) reply.put("values", store.values(scriptId));
        }
        session.replies.add(reply);
    }

    private ScriptNetwork.CookieAccess networkCookies(Instance session, String scriptId,
            ScriptNetwork.Cancellation cancel, boolean anonymous) {
        if (anonymous) return null;
        int epoch = session.epoch;
        String cookieSite = !ScriptRequestCookies.sameSite(session.parent.url, session.url) ? "" : session.url;
        return new ScriptNetworkCookies(cookies, session::contents, cookieSite, address -> {
            if (session.epoch != epoch) throw new IllegalStateException("来源文档已变化");
            ScriptStore.Entry entry = authorized(session, scriptId);
            if (entry == null || !ScriptNetwork.allowed(entry.script, session.url, address))
                throw new IllegalStateException("脚本或网络目标未授权");
        }, cancel);
    }

    private static JSONObject xhrResponse(ScriptNetwork.Response result, String overrideMime) throws Exception {
        JSONObject response = new JSONObject().put("status", result.status).put("statusText", result.statusText)
                .put("bodyStream", true)
                .put("responseHeaders", result.headers).put("finalUrl", result.url)
                .put("loaded", result.loaded).put("total", Math.max(0, result.total)).put("lengthComputable", result.total >= 0)
                .put("mime", overrideMime.isEmpty() ? result.mime : overrideMime);
        return response;
    }

    private void submitNetwork(Instance session, String script, String id, ScriptNetwork.Cancellation cancel,
                               int timeout, Runnable transfer) {
        String key = script + ":" + id;
        if (timeout > 0) cancel.deadline = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(timeout);
        Runnable expired = () -> {
            if (!session.requests.remove(key, cancel)) return;
            session.downloads.remove(key); session.responses.remove(key);
            cancel.abort();
            try { enqueueReply(session, new JSONObject().put("id", id).put("timeout", true).put("error", "请求超时")); }
            catch (org.json.JSONException ignored) { }
        };
        class Queued implements Runnable {
            final Runnable expire = () -> { if (network.remove(this)) expired.run(); };
            @Override public void run() {
                cancel.dequeue = null;
                if (timeout > 0) main.removeCallbacks(expire);
                if (cancel.cancelled) return;
                if (timeout > 0 && System.nanoTime() >= cancel.deadline) main.post(expired);
                else transfer.run();
            }
        }
        Queued queued = new Queued();
        cancel.dequeue = () -> { network.remove(queued); main.removeCallbacks(queued.expire); };
        if (timeout > 0) main.postDelayed(queued.expire, timeout);
        network.execute(queued);
    }

    private static int requestTimeout(JSONObject data) throws Exception {
        double value = data.optDouble("timeout", 0);
        if (!Double.isFinite(value) || value < 0 || value > Integer.MAX_VALUE || value != (long) value)
            throw new IllegalArgumentException("无效的请求超时");
        return value == 0 ? -1 : (int) value;
    }

    private void drainResponses(Instance session) throws Exception {
        java.util.Iterator<Map.Entry<String, NetworkResponse>> iterator = session.responses.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, NetworkResponse> item = iterator.next(); NetworkResponse work = item.getValue();
            if (work.cancel.cancelled || !session.requests.containsKey(item.getKey()) || authorized(session, work.script) == null) {
                work.cancel.abort(); iterator.remove(); continue;
            }
            String event = work.download ? "downloadData" : "xhrData";
            if (session.replies.stream().anyMatch(reply -> work.id.equals(reply.optString("id")) && event.equals(reply.optString("event")))) continue;
            if (!work.headersQueued && work.stream.failure == null) continue;
            // Observe completion before polling: completion may enqueue its last chunk.
            boolean complete = work.stream.done;
            byte[] chunk = work.stream.poll();
            if (chunk != null) {
                session.replies.add(new JSONObject().put("id", work.id).put("event", event).put("more", true).put("offset", work.offset)
                        .put("base64", java.util.Base64.getEncoder().encodeToString(chunk)));
                work.offset += chunk.length;
            } else if (complete && (!work.download || work.completion != null)) {
                JSONObject reply = work.download ? work.completion.put("streamed", true) : new JSONObject().put("id", work.id);
                if (work.stream.failure != null) reply.put("error", String.valueOf(work.stream.failure.getMessage()))
                        .put("timeout", work.stream.failure instanceof java.net.SocketTimeoutException);
                else if (!work.download) reply.put("result", xhrResponse(work.stream.result, work.mime)).put("streamed", true);
                session.requests.remove(item.getKey()); iterator.remove(); session.replies.add(reply);
            }
        }
    }

    String earlyStatus(Object contents) { return early.status(contents); }
    String earlyDiagnostics(Object contents) { return early.diagnosticSummary(contents); }
    void setDiagnosticListener(Consumer<String> listener) { early.diagnosticListener = listener; }

    private void finishDownload(Instance session, String script, String id, JSONObject reply, NetworkResponse body) {
        String key = script + ":" + id;
        session.downloads.remove(key);
        // Picker cancellation aborts the stream as well. Deliver its terminal result directly,
        // before the response drainer discards cancelled work.
        if (reply.has("error")) {
            session.responses.remove(key); session.requests.remove(key); enqueueReply(session, reply);
        } else if (body != null) { body.completion = reply; wakePumpNow(session); }
        else { session.requests.remove(key); enqueueReply(session, reply); }
    }

    private void downloadResult(JSONObject reply, JSONObject outcome, String script, String name, String uri) throws Exception {
        reply.put("result", outcome.put("url", uri));
        log.diagnostic(ModuleLog.Source.SCRIPT, "GM 下载 · " + ModuleLog.scriptName(script), "已保存",
                "文件　" + ModuleLog.scriptName(name) + "\n大小　" + outcome.optLong("loaded") + " bytes");
        if (downloadObserver != null) try { downloadObserver.accept(name, uri); }
        catch (RuntimeException ignored) { }
    }
    public io.github.chromix.core.ScriptDevTools reloadClient(Object contents) { return early.reloadClient(contents); }

    public void restoredNavigationStart(Object frame, Consumer<Object> callback) {
        evaluate(frame, "performance.getEntriesByType('navigation')[0]?.type === 'back_forward' ? performance.timeOrigin : null", callback);
    }

    public boolean missedEarlyScript(Object page, String url) {
        Session session = documents.get(page);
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
        for (Session session : new java.util.ArrayList<>(documents.values())) {
            if (session.contents.get() == contents) stopPage(session);
        }
        documents.values().removeIf(session -> session.contents.get() == contents);
        sessions.remove(contents); primaryPages.remove(contents); early.forget(contents);
    }

    public void prepareNavigation(Object contents, int tabId, long deadline) { early.prepareNavigation(contents, tabId, deadline); }

    public void close() {
        if (closed) return;
        closed = true;
        for (Session session : new java.util.ArrayList<>(documents.values())) stopPage(session);
        ScriptDownloadPicker.cancelOwner(this);
        documents.clear(); sessions.clear(); primaryPages.clear();
        cookies.close();
        if (notifications != null) notifications.close();
        main.removeCallbacksAndMessages(null); early.close(); preparation.shutdownNow(); network.shutdownNow();
        Thread cleanup = ReloadWorkers.thread(() -> {
            try {
                for (var pool : java.util.List.of(preparation, network)) {
                    if (!pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                        android.util.Log.w("Chromix", pool == network ? "Network cleanup delayed" : "Script preparation cleanup delayed");
                        pool.awaitTermination(Long.MAX_VALUE, java.util.concurrent.TimeUnit.NANOSECONDS);
                    }
                }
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

    public Session session(Object contents) { return sessions.get(contents); }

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
        Session root = sessions.get(contents);
        if (root == null) {
            // A document-start script can request GM APIs before DOMContentLoaded.
            // Bind it to the native Page now; the regular runtime is installed later.
            try {
                WeakReference<Object> primary = primaryPages.get(contents);
                Object page = primary == null ? null : primary.get();
                Object frame = ChromeHost.mainFrame(contents);
                if (page == null || frame == null) return false;
                String url = ChromeHost.frameUrl(frame);
                if (RemoteUrls.webUri(url) == null) return false;
                root = documentSession(contents, page, frame, url);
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
        for (Session archived : new java.util.ArrayList<>(documents.values())) {
            if (archived.contents.get() != contents) continue;
            for (Instance child : new java.util.ArrayList<>(archived.children)) {
                if (child.earlyHandle.retired) { stopInstance(child); archived.children.remove(child); }
            }
        }
        Session root = sessions.get(contents);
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

    private Session documentSession(Object contents, Object page, Object frame, String url) {
        Session existing = documents.get(page);
        if (existing != null) return existing;
        Session session = new Session(contents, page, frame, url);
        documents.put(page, session); sessions.put(contents, session);
        readTimeOrigin(session);
        return session;
    }

    private void readTimeOrigin(Session session) {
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
