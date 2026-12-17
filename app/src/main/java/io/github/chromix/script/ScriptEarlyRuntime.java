package io.github.chromix.script;

import io.github.chromix.core.CdpTargets;
import io.github.chromix.core.CdpFrame;

import io.github.chromix.core.ScriptSource;
import io.github.chromix.core.RemoteUrls;



import io.github.chromix.BuildConfig;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.IframeAttachPolicy;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.ScriptDevTools;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Future-document registration and remote-object transport; page scripts never receive Java objects. */
public final class ScriptEarlyRuntime {
    private static final int IFRAME_WAIT_MS = 500;
    static final class Handle {
        final Connection connection;
        final ScriptDevTools client;
        final ScriptStore.Entry entry;
        final String objectId, key, token, announce, url, realm;
        final boolean fallback;
        final ScriptFrames.Context context;
        boolean attached;
        volatile boolean retired;
        boolean wakeQueued;
        volatile String failure;
        final double timeOrigin;
        Handle(Connection connection, Prepared prepared, String objectId, String url,
                ScriptFrames.Context context, double timeOrigin, boolean fallback) {
            this.connection = connection; this.client = connection.client; this.entry = prepared.entry; this.objectId = objectId;
            this.fallback = fallback;
            this.key = prepared.key; this.token = prepared.token; this.announce = fallback ? prepared.fallbackAnnounce : prepared.announce;
            this.url = url; this.context = context; this.timeOrigin = timeOrigin;
            realm = fallback ? "content" : prepared.realm;
        }
        boolean live() { return !retired && client != null && client == connection.client && !client.isClosed() && connection.frames.live(context); }
        boolean archived() { return !retired && client != null && client == connection.client && !client.isClosed() && connection.frames.archived(context); }
        boolean belongs(double rootTimeOrigin) {
            return live() && context.document.timeOrigin != null && context.document.timeOrigin == timeOrigin
                    && connection.frames.belongs(context, rootTimeOrigin);
        }
        boolean mainFrame() { return context.document == context.document.top; }
        String currentUrl() { return context.document.url; }
        boolean sameFrame(Handle other) { return context.document == other.context.document; }
    }
    static final class Prepared {
        final ScriptStore.Entry entry;
        final String key, token, announce, fallbackAnnounce;
        final String realm;
        String source, fallbackSource, policy, values;

        // Retain only script identity, never the old transport or remote object.
        Prepared(Handle previous) {
            entry = previous.entry;
            key = previous.key;
            token = previous.token;
            announce = previous.announce;
            fallbackAnnounce = previous.announce;
            realm = previous.realm;
        }

        Prepared(ScriptStore.Entry entry) {
            this(entry, entry.script.pageWorld() || entry.script.autoWorld() ? "page" : "content");
        }
        Prepared(ScriptStore.Entry entry, String realm) {
            key = "__userscript_" + UUID.randomUUID().toString().replace("-", "");
            token = UUID.randomUUID().toString();
            announce = UUID.randomUUID().toString();
            fallbackAnnounce = UUID.randomUUID().toString();
            this.entry = entry; this.realm = realm;
        }
    }
    public static final class Target implements CdpTargets.Link {
        @Override public String session() { return session; }
        @Override public String parent() { return parent; }
        public final String session, parent;
        public final Map<String, String> registrations = new HashMap<>();
        public String pagePrimRegistration;
        public volatile String pageFlushRegistration;
        public volatile boolean initialized, waitingForDebugger, nativelyInherited;
        public volatile CompletableFuture<JSONObject> childDiscovery;
        volatile boolean pauseChildren;
        CompletableFuture<JSONObject> initialPageEnable;
        public String anchorRegistration;
        public volatile String failure;
        public Target(String session, String parent) { this.session = session; this.parent = parent; }

        synchronized boolean claimResume() {
            if (!waitingForDebugger) return false;
            waitingForDebugger = false;
            return true;
        }

        boolean ready() {
            CompletableFuture<JSONObject> discovery = childDiscovery;
            return initialized && failure == null && pageFlushRegistration != null
                    && discovery != null && discovery.isDone() && !discovery.isCompletedExceptionally();
        }

        boolean needsRepair() {
            return failure != null || discoveryFailed() || (initialized && pageFlushRegistration == null);
        }

        boolean discoveryFailed() {
            CompletableFuture<JSONObject> discovery = childDiscovery;
            return discovery != null && discovery.isCompletedExceptionally();
        }
    }

    public static boolean applyInherited(Target target, Map<String, String> inherited) {
        if (target == null || inherited == null) return false;
        target.nativelyInherited = true;
        for (Map.Entry<String, String> entry : inherited.entrySet()) {
            if ("__anchor__".equals(entry.getKey())) target.anchorRegistration = entry.getValue();
            else if ("__page_prim__".equals(entry.getKey())) target.pagePrimRegistration = entry.getValue();
            else if ("__page_flush__".equals(entry.getKey())) target.pageFlushRegistration = entry.getValue();
            else target.registrations.put(entry.getKey(), entry.getValue());
        }
        return true;
    }

    @FunctionalInterface
    public interface CleanupTransport {
        CompletableFuture<?> command(String session, String method, Map<String, Object> arguments);
    }

    /** Release every known target even when a renderer has already disappeared. */
    public static CompletableFuture<Void> releaseTargets(Collection<Target> targets, String binding, CleanupTransport transport) {
        List<Target> snapshot = new ArrayList<>(targets);
        // A root auto-attach reset detaches its children. Queue their cleanup first.
        snapshot.sort(Comparator.comparing(target -> target.session.isEmpty()));
        List<CompletableFuture<?>> pending = new ArrayList<>();
        for (Target target : snapshot) if (!target.session.isEmpty() && target.claimResume())
            cleanupCommand(transport, pending, target.session, "Runtime.runIfWaitingForDebugger", Collections.emptyMap());
        for (Target target : snapshot) {
            Set<String> identifiers = new LinkedHashSet<>(target.registrations.values());
            if (target.pagePrimRegistration != null) identifiers.add(target.pagePrimRegistration);
            if (target.pageFlushRegistration != null) identifiers.add(target.pageFlushRegistration);
            if (target.anchorRegistration != null) identifiers.add(target.anchorRegistration);
            for (String id : identifiers) cleanupCommand(transport, pending, target.session,
                    "Page.removeScriptToEvaluateOnNewDocument", Map.of("identifier", id));
            cleanupCommand(transport, pending, target.session, "Runtime.removeBinding", Map.of("name", binding));
            cleanupCommand(transport, pending, target.session, "Runtime.disable", Collections.emptyMap());
            cleanupCommand(transport, pending, target.session, "Page.disable", Collections.emptyMap());
        }
        for (Target target : snapshot) cleanupCommand(transport, pending, target.session, "Target.setAutoAttach",
                Map.of("autoAttach", false, "waitForDebuggerOnStart", false, "flatten", true));
        return CompletableFuture.allOf(pending.toArray(new CompletableFuture<?>[0]));
    }

    private static void cleanupCommand(CleanupTransport transport, List<CompletableFuture<?>> pending,
            String session, String method, Map<String, Object> arguments) {
        try { pending.add(transport.command(session, method, arguments).handle((value, failure) -> null)); }
        catch (RuntimeException ignored) { /* Keep releasing other targets; the caller always closes the socket. */ }
    }
    private boolean closed;
    private final ScriptStartupCache startup = new ScriptStartupCache();

    void prepareStartup(android.content.Context context) {
        main.postDelayed(startup::expire, 4000);
        preparation.execute(() -> {
            try { startup.prepare(context, store); }
            catch (RuntimeException ignored) { startup.expire(); }
            try {
                if (demand().scripts) loadTemplates();
            } catch (java.io.IOException | RuntimeException ignored) { /* Retry on refresh. */ }
        });
    }
    private final Runnable ticker = this::tick;
    private final ScriptStore store;
    private final ScriptEngine engine;
    private volatile ScriptTemplates templates;

    private void loadTemplates() throws java.io.IOException {
        if (templates != null) return;
        // demand() also runs on the UI thread. Never hold its monitor during resource I/O.
        synchronized (startup) {
            if (templates == null) templates = ScriptTemplates.load();
        }
    }
    private final JSONObject platform;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long startedAt = android.os.SystemClock.uptimeMillis();
    private final ExecutorService preparation = Executors.newFixedThreadPool(2, ReloadWorkers.named("Script-preparation"));
    private final ExecutorService transport = Executors.newFixedThreadPool(3, ReloadWorkers.named("Script-transport"));
    volatile Consumer<String> diagnosticListener;
    private record Demand(long scriptRevision, boolean scripts, boolean earlyFrames) { }
    private Demand cachedDemand;

    private synchronized Demand demand() {
        long scriptRev = store.scriptConfigurationRevision();
        if (cachedDemand == null || cachedDemand.scriptRevision != scriptRev) {
            boolean scripts = false, earlyFrames = false;
            if (store.allowed("global")) for (ScriptStore.Entry entry : store.all()) {
                if (!entry.enabled || !entry.script.limitations.isEmpty()) continue;
                scripts = true;
                if (entry.script.runsInSubframes() && entry.script.earlyRuntime()) {
                    earlyFrames = true;
                    break;
                }
            }
            cachedDemand = new Demand(scriptRev, scripts, earlyFrames);
        }
        return cachedDemand;
    }
    // Retain connections until tick can explicitly close sockets for collected owners.
    private final List<Connection> connections = new ArrayList<>();

    private Connection connection(Object contents) {
        for (Connection connection : connections) if (connection.contents.get() == contents) return connection;
        return null;
    }

    ScriptEarlyRuntime(ScriptStore store, ScriptEngine engine, JSONObject platform) {
        this.store = store; this.engine = engine; this.platform = platform;
        main.postDelayed(ticker, 1000);
    }

    void observe(Object contents) {
        if (closed) return;
        try {
            if (contents == null || ChromeHost.destroyed(contents)
                    || ChromeHost.incognito(contents)) return;
            Connection connection = connection(contents);
            if (connection == null) {
                Object tab = ScriptBrowser.findTab(contents);
                connection = new Connection(contents, ChromeHost.tabId(tab));
                connections.add(connection);
            }
            connection.refresh();
        } catch (Throwable ignored) { /* The owner can be absent while a tab is being created. Retry at page activation. */ }
    }

    void prepareNavigation(Object contents, int tabId, long deadline) {
        if (closed || ChromeHost.destroyed(contents) || ChromeHost.incognito(contents)) return;
        Connection c = connection(contents);
        if (c == null) {
            c = new Connection(contents, tabId);
            connections.add(c);
        }
        if (c.startupDeadline == 0) {
            c.startupDeadline = deadline;
            c.retryAfter = 0;
        }
        c.refresh();
    }

    private void tick() {
        if (closed) return;
        for (Connection connection : new ArrayList<>(connections)) {
            Object contents = connection.contents.get();
            try {
                if (contents == null || ChromeHost.destroyed(contents)) {
                    connection.dispose(); connections.remove(connection); continue;
                }
                connection.refresh();
                attach(contents);
            } catch (Throwable ignored) { }
        }
        main.postDelayed(ticker, 1000);
    }

    void attach(Object contents) {
        if (closed) return;
        Connection connection = connection(contents);
        if (connection == null) return;
        synchronized (connection.handles) {
            for (Handle handle : connection.handles) if (!handle.attached && handle.client == connection.client)
                handle.attached = engine.attachEarly(contents, handle);
        }
    }

    ScriptDevTools reloadClient(Object contents) {
        Connection c = connection(contents);
        return c == null ? null : c.client;
    }

    boolean ready(Object contents) {
        Connection c = connection(contents);
        return !closed && c != null && !c.busy && c.failure == null && c.client != null
                && !c.client.isClosed() && c.appliedConfigRevision == store.scriptConfigurationRevision()
                && c.targets.values().stream().allMatch(Target::ready);
    }

    boolean canInjectContent(Object contents) {
        Connection c = connection(contents);
        if (closed || c == null || c.busy) return false;
        // A failed connection also clears busy. Wait for the next connection callback
        // without spending a document's limited injection attempts during backoff.
        ScriptDevTools client = c.client;
        return client != null && !client.isClosed();
    }

    public static long reconnectBackoffMs(boolean starting, boolean warmingUp, int failureStreak) {
        if (starting) return 80L;
        if (warmingUp) return 250L;
        if (failureStreak <= 1) return 300L;
        if (failureStreak == 2) return 1500L;
        return 5000L;
    }

    static final long VALUES_REFRESH_DEBOUNCE_MS = 1500L;

    static boolean shouldDeferValuesRefresh(boolean configChanged, boolean valuesChanged, long dirtyAgeMs) {
        return !configChanged && valuesChanged && dirtyAgeMs >= 0 && dirtyAgeMs < VALUES_REFRESH_DEBOUNCE_MS;
    }

    void retrySoon(Object contents) {
        if (closed || contents == null) return;
        Connection c = connection(contents);
        if (c == null) {
            observe(contents);
            return;
        }
        if (!c.busy && (c.client == null || c.client.isClosed())) {
            c.refresh();
        }
    }

    void injectContentNow(Object contents, DeferredScript task, double timeOrigin, String url,
                          java.util.function.BooleanSupplier current, Consumer<DeferredScript.Result> done) {
        Connection c = closed ? null : connection(contents);
        if (c == null) done.accept(DeferredScript.Result.NOT_SENT);
        else c.injectContentNow(task, timeOrigin, url, current, done);
    }

    void forget(Object contents) {
        Connection c = connection(contents);
        if (c != null) { c.dispose(); connections.remove(c); }
    }

    void close() {
        closed = true; main.removeCallbacksAndMessages(null);
        startup.expire();
        for (Connection c : new ArrayList<>(connections)) c.dispose();
        connections.clear(); preparation.shutdownNow(); transport.shutdownNow();
    }

    void awaitClosed() throws InterruptedException {
        while (!preparation.awaitTermination(1, TimeUnit.SECONDS)) { }
        while (!transport.awaitTermination(1, TimeUnit.SECONDS)) { }
    }

    String status(Object contents) {
        Connection c = connection(contents);
        if (c == null) return "早期脚本入口尚未连接，请刷新页面";
        String error = c.diagnosticFailure();
        return error != null ? error : c.busy ? "早期脚本和依赖正在准备，完成后请刷新页面" : "早期脚本已预注册，请刷新页面";
    }

    String diagnosticSummary(Object contents) {
        Connection c = connection(contents);
        String bridge = (NativeDevToolsBridge.isActive() ? "原生已激活" : "降级/未激活") + "(" + NativeDevToolsBridge.status() + ")";
        if (c == null) return "桥接=" + bridge + "；连接=未建立";
        int handleCount;
        synchronized (c.handles) { handleCount = c.handles.size(); }
        String error = c.diagnosticFailure();
        return "桥接=" + bridge + "；目标=" + c.targets.size() + "；句柄=" + handleCount
                + (error == null ? "" : "；错误=" + error);
    }

    void evaluate(Handle handle, String method, JSONArray arguments, boolean stringify, Consumer<Object> callback) {
        if (closed) { callback.accept(null); return; }
        ScriptDevTools cdp = handle.client;
        if (cdp == null || !handle.live()) {
            handle.failure = "早期脚本连接已断开，请刷新页面";
            main.post(() -> callback.accept(null));
            return;
        }
        try {
            JSONArray params = new JSONArray().put(new JSONObject().put("objectId", handle.objectId));
            List<String> names = new ArrayList<>();
            for (int i = 0; i < arguments.length(); i++) {
                params.put(new JSONObject().put("value", arguments.get(i))); names.add("a" + i);
            }
            String signature = String.join(",", names);
            String code = "snapshot".equals(method)
                    ? "runtime.snapshot(" + signature + ")"
                    : "runtime." + method + "(" + signature + ")";
            if (stringify) code = "runtime.stringify(" + code + ")";
            // exchangeWire, readWire, and snapshot verify handle.token internally; only command needs the token guard.
            String body = "command".equals(method)
                    ? "return runtime.snapshot(" + JSONObject.quote(handle.token) + ") !== null ? (" + code + ") : null;"
                    : "return " + code + ";";
            JSONObject invocation = new JSONObject()
                    .put("functionDeclaration", "function(runtime" + (signature.isEmpty() ? "" : "," + signature)
                            + "){" + body + "}")
                    .put("arguments", params).put("returnByValue", true).put("silent", true);
            // Unique context identity prevents a renderer swap from reusing numeric context/object IDs.
            if (!handle.context.uniqueId.isEmpty()) invocation.put("uniqueContextId", handle.context.uniqueId);
            else invocation.put("objectId", handle.objectId);
            cdp.commandAsync(handle.context.session, "Runtime.callFunctionOn", invocation, 5000, false)
                    .whenComplete((response, error) -> {
                        Object value = null;
                        if (error != null || response == null) {
                            if (cdp.isClosed() || !handle.live()) handle.failure = "早期脚本连接已断开，请刷新页面";
                        } else if (!response.has("exceptionDetails")) {
                            JSONObject res = response.optJSONObject("result");
                            value = res == null ? null : res.opt("value");
                            handle.failure = null;
                        } else {
                            handle.failure = "脚本通信出错，请刷新页面";
                        }
                        Object result = value == JSONObject.NULL ? null : value;
                        main.post(() -> callback.accept(result));
                    });
        } catch (Exception ignored) {
            handle.failure = "早期脚本连接已断开，请刷新页面";
            main.post(() -> callback.accept(null));
        }
    }

    private final class Connection {
        final WeakReference<Object> contents;
        final int tabId;
        final String wakeBinding = "__userscript_wake_" + UUID.randomUUID().toString().replace("-", "");
        final String anchor = UUID.randomUUID().toString();
        final String pagePrimKey = "__cp_prim_" + UUID.randomUUID().toString().replace("-", "");
        final String pageStageSecret = UUID.randomUUID().toString().replace("-", "");
        final String inheritSecret = UUID.randomUUID().toString().replace("-", "");
        final ScriptFrames frames = new ScriptFrames();
        final Map<String, Target> targets = new ConcurrentHashMap<>();
        final ScriptRegistrations registrations = new ScriptRegistrations(targets, this::evictTarget, this::anchorSource);
        final Map<ScriptFrames.Context, Set<String>> fallbacks = new ConcurrentHashMap<>();
        final Map<String, Prepared> onDemand = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, false) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Prepared> eldest) { return size() > 128; }
        });
        final Map<ScriptFrames.Document, Set<String>> onDemandSent = new ConcurrentHashMap<>();
        // Socket reader never waits for this lock. Registration updates are serialized per tab.
        final Object registrationLock = new Object();
        volatile int connectionGeneration;
        final Map<String, Prepared> prepared = new ConcurrentHashMap<>();
        final Map<String, Prepared> retiredPrepared = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Prepared> eldest) { return size() > 64; }
        });
        private record PendingAnnouncement(Prepared item, String objectId, String url,
                ScriptFrames.Context context, double timeOrigin, boolean fallback) {}
        private final List<PendingAnnouncement> pendingAnnouncements = new ArrayList<>();
        final List<Handle> handles = new ArrayList<>();
        volatile ScriptDevTools client;
        volatile boolean busy, disposed;
        volatile ScriptNetwork.Cancellation loading;
        volatile String failure;
        volatile long revision = -1, appliedConfigRevision = -1, appliedValuesRevision = -1, valuesDirtySince, retryAfter;
        volatile int disconnectStreak;
        volatile long startupDeadline;
        final long createdAt = android.os.SystemClock.uptimeMillis();
        Connection(Object contents, int tabId) { this.contents = new WeakReference<>(contents); this.tabId = tabId; }

        private String diagnosticFailure() {
            if (failure != null) return failure;
            for (Target target : targets.values()) if (target.failure != null) return target.failure;
            ScriptFrames.Document document = frames.mainDocument();
            return document == null ? null : document.fallbackFailure;
        }

        private record Recovery(Prepared item, String frame, String url, double timeOrigin, boolean fallback) {}
        private final Map<String, Recovery> recovery = new ConcurrentHashMap<>();

        private void openRoot(int generation) throws Exception {
            synchronized (handles) {
                // A second disconnect may precede the first replay from an attached child.
                for (Handle h : handles) {
                    if (h.retired || h.context.uniqueId.isEmpty()) continue;
                    recovery.put(h.context.uniqueId + ":" + h.announce,
                            new Recovery(new Prepared(h), h.context.document.id, h.url, h.timeOrigin, h.fallback));
                }
                handles.clear();
            }
            targets.clear(); frames.clear(); fallbacks.clear(); onDemand.clear(); onDemandSent.clear();
            prepared.clear(); retiredPrepared.clear();
            synchronized (pendingAnnouncements) { pendingAnnouncements.clear(); }
            client = new ScriptDevTools(tabId, message -> {
                if (!disposed && connectionGeneration == generation) event(message);
            }, reason -> main.post(() -> {
                if (!disposed && connectionGeneration == generation) {
                    failure = "早期脚本连接已断开，请刷新页面";
                    revision = -1; appliedConfigRevision = -1;
                }
            }));
            Target root = new Target("", ""); targets.put("", root);
            initialize(root);
            // Allow attached subtargets to replay their own announcements, then drop misses.
            if (!recovery.isEmpty()) main.postDelayed(() -> {
                if (connectionGeneration == generation) recovery.clear();
            }, 10_000L);
            main.post(() -> {
                Object owner = contents.get();
                if (owner != null && !disposed && connectionGeneration == generation) engine.onEarlyConnected(owner);
            });
        }

        private static final long[] STARTUP_RETRY_MS = {40, 40};

        private Future<Integer> openFirstTarget(int generation) {
            return transport.submit(() -> {
                int current = generation;
                for (int attempt = 0; ; attempt++) {
                    synchronized (registrationLock) {
                        if (disposed || connectionGeneration != current || !needed()) return current;
                        if (attempt > 0) current = ++connectionGeneration;
                        try {
                            openRoot(current);
                            return current;
                        } catch (java.io.IOException error) {
                            // The socket and restored tab can appear at different points during startup.
                            if (client != null || disposed || attempt == STARTUP_RETRY_MS.length
                                    || android.os.SystemClock.uptimeMillis() - startedAt >= 4000L) throw error;
                        }
                    }
                    Thread.sleep(STARTUP_RETRY_MS[attempt]);
                }
            });
        }

        void refresh() {
            long next = store.configurationRevision(), configRevision = store.scriptConfigurationRevision();
            long valuesRevision = store.valuesRevision();
            if (disposed) return;
            boolean scriptsNeeded = demand().scripts;
            if (!scriptsNeeded) {
                ScriptNetwork.Cancellation cancellation = loading;
                if (cancellation != null) cancellation.abort();
            }
            if (busy) return;
            if (!scriptsNeeded) {
                if (client == null) {
                    revision = next; appliedConfigRevision = configRevision; appliedValuesRevision = valuesRevision;
                    valuesDirtySince = 0; disconnectStreak = 0; failure = null; retryAfter = 0; return;
                }
                busy = true;
                preparation.execute(() -> {
                    synchronized (registrationLock) {
                        try {
                            disconnectIdle();
                            revision = next; appliedConfigRevision = configRevision; appliedValuesRevision = valuesRevision;
                            valuesDirtySince = 0; disconnectStreak = 0; failure = null; retryAfter = 0;
                        }
                        finally { busy = false; }
                    }
                });
                return;
            }
            boolean connected = client != null && !client.isClosed();
            if (connected && revision == next && targets.values().stream().noneMatch(Target::needsRepair)) {
                valuesDirtySince = 0;
                return;
            }
            long nowMs = System.currentTimeMillis();
            if (nowMs < retryAfter) return;
            if (!connected && connectionGeneration != 0 && connections.size() >= 32
                    && android.os.SystemClock.uptimeMillis() >= startupDeadline
                    && ScriptBrowser.hiddenTab(contents.get())) return;
            boolean configChanged = !connected || appliedConfigRevision != configRevision;
            boolean valuesChanged = !connected || appliedValuesRevision != valuesRevision;
            if (connected && !configChanged && valuesChanged) {
                if (valuesDirtySince == 0) valuesDirtySince = nowMs;
                if (shouldDeferValuesRefresh(false, true, nowMs - valuesDirtySince)) return;
            }
            busy = true;
            preparation.execute(() -> {
                Future<Integer> opening = null;
                try {
                    // Also covers enabling scripts after launch and a failed prewarm.
                    if (disposed || !needed()) return;
                    loadTemplates();
                    // Phase 1 (short lock): establish/verify CDP connection and initialize targets.
                    Map<String, Prepared> existingById = new HashMap<>();
                    int generation;
                    synchronized (registrationLock) {
                        // The switch can change while this task waits for preparation capacity.
                        if (disposed || !needed()) { disconnectIdle(); revision = next; return; }
                        if (client == null || client.isClosed()) {
                            client = null;
                            // A newly observed tab can race prepareNavigation, even in a warm process.
                            if (connectionGeneration == 0) opening = openFirstTarget(++connectionGeneration);
                            else openRoot(++connectionGeneration);
                        }
                        generation = connectionGeneration;
                        if (disposed) return;
                        if (opening == null) for (Prepared old : prepared.values()) existingById.put(old.entry.id, old);
                    }

                    // Phase 2 (lock-free): prepare scripts while Chrome makes the first target available.
                    Map<String, ScriptStore.Entry> selected = new LinkedHashMap<>();
                    if (store.allowed("global")) for (ScriptStore.Entry entry : store.all()) {
                        if (entry.enabled && entry.script.limitations.isEmpty())
                            selected.put(entry.id, entry);
                    }
                    List<Prepared> toInstall = new ArrayList<>();
                    Set<String> failedIds = new HashSet<>();
                    String lastFailure = prepareScripts(configRevision, existingById, selected, toInstall, failedIds);
                    if (opening != null) generation = opening.get(12, TimeUnit.SECONDS);

                    // Phase 3 (short lock): include targets attached during preparation.
                    synchronized (registrationLock) {
                        if (disposed || generation != connectionGeneration || contents.get() == null
                                || configRevision != store.scriptConfigurationRevision()) return;
                        if (client == null || client.isClosed()) { revision = -1; appliedConfigRevision = -1; return; }
                        for (Target target : new ArrayList<>(targets.values())) {
                            try {
                                if (target.discoveryFailed() || target.pauseChildren != demand().earlyFrames)
                                    discoverChildren(target, client);
                                if (!target.initialized) initialize(target);
                                if (target.initialized) target.failure = null;
                            } catch (Exception error) {
                                if (!target.session.isEmpty() && CdpErrors.isAlreadyRemoved(error)) {
                                    evictTarget(target);
                                } else if (target.session.isEmpty()) {
                                    lastFailure = "早期脚本初始化失败：" + CdpErrors.message(error);
                                } else {
                                    target.failure = "iframe 状态同步失败：" + CdpErrors.message(error);
                                }
                            }
                        }
                        for (Prepared old : new ArrayList<>(prepared.values())) {
                            if (!selected.containsKey(old.entry.id) || failedIds.contains(old.entry.id)) {
                                purgeRetiredByScriptId(old.entry.id);
                                remove(old, false);
                            }
                        }
                        Set<Target> flushTargets = new LinkedHashSet<>();
                        Target root = targets.get("");
                        boolean batch = opening != null && root != null && root.initialized && prepared.isEmpty();
                        for (Prepared item : toInstall) {
                            if (disposed || configRevision != store.scriptConfigurationRevision()) break;
                            try {
                                for (Prepared old : new ArrayList<>(prepared.values())) {
                                    if (old.entry.id.equals(item.entry.id)) {
                                        if (old.entry.sameContent(item.entry)) retiredPrepared.put(old.announce, old);
                                        else purgeRetiredByScriptId(old.entry.id);
                                        remove(old, !configChanged && valuesChanged && old.entry.sameContent(item.entry));
                                    }
                                }
                                prepared.put(item.announce, item);
                                // Don't leave other scripts unregistered while a large value snapshot is sent.
                                if (!configChanged && valuesChanged) {
                                    for (Target target : new ArrayList<>(targets.values())) {
                                        if (target.initialized && registrations.register(target, item, client)
                                                && item.realm.equals("page")) flushTargets.add(target);
                                    }
                                }
                            } catch (Exception error) {
                                if (client == null || client.isClosed()) throw error;
                                lastFailure = "早期脚本准备失败：" + CdpErrors.message(error);
                            }
                        }
                        if (batch && !disposed && configRevision == store.scriptConfigurationRevision()) {
                            registrations.addMissing(root, client, toInstall);
                            if (toInstall.stream().anyMatch(item -> item.realm.equals("page") || item.entry.script.autoWorld()))
                                flushTargets.add(root);
                        }
                        // Keep installation order for new scripts, then repair any missing registrations.
                        Set<Prepared> pending = new LinkedHashSet<>(toInstall);
                        pending.retainAll(new HashSet<>(prepared.values()));
                        pending.addAll(prepared.values());
                        for (Target target : new ArrayList<>(targets.values())) {
                            if (!target.initialized) continue;
                            if (target.pageFlushRegistration == null) flushTargets.add(target);
                            for (Prepared item : pending) {
                                try {
                                    if (registrations.register(target, item, client) && item.realm.equals("page")) flushTargets.add(target);
                                } catch (Exception error) {
                                    if (target.session.isEmpty()) lastFailure = "框架脚本准备失败：" + CdpErrors.message(error);
                                    else target.failure = "框架脚本准备失败：" + CdpErrors.message(error);
                                }
                            }
                        }
                        for (Target target : flushTargets) {
                            try { refreshPageFlush(target); }
                            catch (Exception error) {
                                if (!target.session.isEmpty() && CdpErrors.isGoneTarget(error)) {
                                    evictTarget(target);
                                } else if (target.session.isEmpty()) {
                                    lastFailure = "页面阶段初始化失败：" + CdpErrors.message(error);
                                } else {
                                    target.failure = "页面阶段初始化失败：" + CdpErrors.message(error);
                                }
                            }
                        }
                        if (lastFailure == null) {
                            revision = next;
                            appliedConfigRevision = configRevision;
                            appliedValuesRevision = valuesRevision;
                            valuesDirtySince = 0;
                            disconnectStreak = 0;
                            failure = null;
                        } else {
                            revision = -1;
                            failure = lastFailure;
                            disconnectStreak++;
                            long delay = reconnectBackoffMs(false, false, disconnectStreak);
                            retryAfter = System.currentTimeMillis() + delay;
                            if (delay < 1000L) main.postDelayed(() -> { if (!closed && !disposed) refresh(); }, delay);
                        }
                    }
                } catch (Exception error) {
                    synchronized (registrationLock) {
                        if (opening != null) {
                            connectionGeneration++;
                            opening.cancel(false);
                        }
                        failure = "早期脚本入口不可用：" + CdpErrors.message(error);
                        revision = -1; appliedConfigRevision = -1;
                        NativeDevToolsBridge.removeRoot(inheritSecret);
                        ScriptDevTools old = client; client = null; if (old != null) old.close();
                        prepared.clear(); retiredPrepared.clear();
                        disconnectStreak++;
                        long nowUptime = android.os.SystemClock.uptimeMillis();
                        boolean starting = nowUptime <= startupDeadline;
                        boolean warmingUp = (nowUptime - startedAt) < 15_000L || (nowUptime - createdAt) < 8_000L;
                        long delay = reconnectBackoffMs(starting, warmingUp, disconnectStreak);
                        retryAfter = System.currentTimeMillis() + delay;
                        if (delay < 1000L) main.postDelayed(() -> { if (!closed && !disposed) refresh(); }, delay);
                    }
                } finally {
                    synchronized (registrationLock) {
                        if (!disposed && !needed()) disconnectIdle();
                        else if (!disposed && client != null && !client.isClosed()) syncNativeRoot();
                        if (disposed) {
                            NativeDevToolsBridge.removeRoot(inheritSecret);
                            ScriptDevTools old = client; client = null; if (old != null) old.close();
                        }
                        loading = null; busy = false;
                        if (!disposed) {
                            main.post(() -> {
                                Object owner = contents.get();
                                if (owner != null && !disposed) engine.onEarlyConnected(owner);
                            });
                        }
                    }
                }
            });
        }

        private String prepareScripts(long configRevision, Map<String, Prepared> existingById,
                Map<String, ScriptStore.Entry> selected, List<Prepared> toInstall, Set<String> failedIds) {
            String lastFailure = null;
            for (ScriptStore.Entry entry : selected.values()) {
                if (disposed || configRevision != store.scriptConfigurationRevision()) break;
                try {
                    ScriptExclusions exclusions = store.exclusions(entry.id);
                    JSONObject policy = new JSONObject()
                            .put("excludeMatch", new JSONArray(exclusions.rules))
                            .put("disabledSites", new JSONArray(store.disabledSites(entry.id)));
                    String policyText = policy.toString(), valuesText = store.values(entry.id).toString();
                    Prepared previous = existingById.get(entry.id);
                    if (previous != null && previous.entry.sameContent(entry)
                            && policyText.equals(previous.policy) && valuesText.equals(previous.values)) continue;
                    Prepared item = new Prepared(entry);
                    ScriptNetwork.Cancellation cancellation = new ScriptNetwork.Cancellation(); loading = cancellation;
                    if (disposed) { cancellation.abort(); break; }
                    String prefix = startup.take(entry);
                    JSONObject config = prefix == null ? engine.configuration(entry, cancellation)
                            : new JSONObject().put("values", store.values(entry.id));
                    if (config.has("error")) throw new IllegalStateException(config.getString("error"));
                    attachPolicyAndRegex(entry, config, exclusions, policy.getJSONArray("disabledSites"));
                    item.policy = policyText; item.values = config.getJSONObject("values").toString();
                    item.source = source(item, config, prefix, false, true);
                    if (entry.script.autoWorld()) item.fallbackSource = source(item, config, prefix, true, true);
                    if (disposed || configRevision != store.scriptConfigurationRevision()) break;
                    toInstall.add(item);
                } catch (Exception error) {
                    failedIds.add(entry.id);
                    lastFailure = "早期脚本准备失败：" + error.getMessage();
                }
            }
            return lastFailure;
        }

        private void purgeRetiredByScriptId(String scriptId) {
            synchronized (retiredPrepared) {
                retiredPrepared.values().removeIf(item -> item.entry.id.equals(scriptId));
            }
        }

        private boolean needed() {
            return demand().scripts;
        }

        /** Unlike dispose(), this leaves the owner available for a later re-enable. */
        private void disconnectIdle() {
            ScriptDevTools old = client;
            client = null; connectionGeneration++;
            try {
                if (old != null && !old.isClosed()) releaseTargets(targets.values(), wakeBinding,
                        (session, method, arguments) -> old.commandAsync(session, method, new JSONObject(arguments), 1500, false))
                        .get(2, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException ignored) {
                // Detaching the socket is the final fallback, including newly attached targets.
            } finally {
                NativeDevToolsBridge.removeRoot(inheritSecret);
                if (old != null) old.close();
                prepared.clear(); retiredPrepared.clear(); targets.clear(); frames.clear(); fallbacks.clear(); onDemand.clear(); onDemandSent.clear();
                synchronized (pendingAnnouncements) { pendingAnnouncements.clear(); }
                synchronized (handles) { handles.clear(); }
                recovery.clear();
                main.post(() -> { Object owner = contents.get(); if (owner != null && !disposed) engine.pruneFrames(owner); });
            }
        }

        private String source(Prepared item, JSONObject original, String prefix, boolean fallback, boolean earlyMode) throws Exception {
            JSONObject config = original;
            if (fallback) {
                boolean missedStart = item.entry.script.runAt.equals("document-start");
                boolean needsUnsafeWindow = item.entry.script.values("grant").contains("unsafeWindow");
                if (missedStart || needsUnsafeWindow) {
                    config = new JSONObject(original.toString());
                    config.put("environmentError", missedStart
                            ? "auto 已回退到隔离环境，但已错过 document-start；未执行脚本"
                            : "页面环境不可用；隔离环境不能提供真实 unsafeWindow");
                }
            }
            String realm = fallback ? "content" : item.realm;
            String embedded = templates.runtime().replace("__CONFIG__", JSONObject.quote(item.key) + "," + JSONObject.quote(item.token)
                    + ",[config]," + JSONObject.quote(BuildConfig.VERSION_NAME) + "," + ScriptSource.asciiJson(platform.toString())
                    + ",{realm:" + JSONObject.quote(realm) + ",private:true,early:" + (!fallback && earlyMode)
                    + ",waitForDom:true,deferInstall:true,wake:notifyNative}");
            return ScriptSource.requireAscii(templates.bootstrap().replace("__PAGE_WORLD__", String.valueOf(realm.equals("page")))
                    .replace("__PLAIN_POPUP__", String.valueOf(item.entry.script.plainPopup()))
                    .replace("__OPENED_WITH_OPENER__", String.valueOf(ScriptBrowser.openedWithOpener(contents.get())))
                    .replace("__PAGE_PRIM_KEY__", JSONObject.quote(pagePrimKey))
                    .replace("__PAGE_STAGE_SECRET__", JSONObject.quote(pageStageSecret))
                    .replace("__ANNOUNCE__", JSONObject.quote(fallback ? item.fallbackAnnounce : item.announce))
                    .replace("__WAKE_BINDING__", JSONObject.quote(wakeBinding))
                    .replace("__URL_PATTERN__", templates.urlPattern()).replace("__RUNTIME__", embedded)
                    .replace("__SCRIPT_CONFIG__", ScriptStartupCache.argument(prefix, config)));
        }

        private void evictTarget(Target target) {
            if (target == null || target.session.isEmpty() || !targets.remove(target.session, target)) return;
            frames.clearSession(target.session);
            ScriptDevTools cdp = client;
            main.post(() -> notifyIfReady(cdp));
        }

        private String pagePrimSource() {
            return templates.pagePrim()
                    .replace("__INHERIT_SECRET__", inheritSecret)
                    .replace("__PAGE_PRIM_KEY__", JSONObject.quote(pagePrimKey))
                    .replace("__WAKE_BINDING__", JSONObject.quote(wakeBinding))
                    .replace("__PAGE_STAGE_SECRET__", JSONObject.quote(pageStageSecret));
        }

        private String pageFlushSource() {
            return templates.pageFlush()
                    .replace("__INHERIT_SECRET__", inheritSecret)
                    .replace("__PAGE_PRIM_KEY__", JSONObject.quote(pagePrimKey))
                    .replace("__PAGE_STAGE_SECRET__", JSONObject.quote(pageStageSecret));
        }

        private String anchorSource() {
            return "/*cp:" + inheritSecret + "*/console.debug(" + JSONObject.quote(anchor) + ",performance.timeOrigin)";
        }

        private void syncNativeRoot() {
            List<NativeDevToolsBridge.ScriptSpec> specs = new ArrayList<>();
            specs.add(new NativeDevToolsBridge.ScriptSpec("__page_prim__", pagePrimSource(), ""));
            specs.add(new NativeDevToolsBridge.ScriptSpec("__anchor__", anchorSource(), "ChromeUserscripts-document"));
            for (Prepared item : prepared.values()) {
                if (!item.entry.script.runsInSubframes()) continue;
                String world = item.realm.equals("content") ? "ChromeUserscripts-" + item.entry.id : "";
                specs.add(new NativeDevToolsBridge.ScriptSpec(item.announce, item.source, world));
            }
            specs.add(new NativeDevToolsBridge.ScriptSpec("__page_flush__", pageFlushSource(), ""));
            NativeDevToolsBridge.updateRoot(inheritSecret, specs);
        }

        private void refreshPageFlush(Target target) throws Exception {
            ScriptDevTools cdp = client;
            if (cdp == null || targets.get(target.session) != target) return;
            if (target.pageFlushRegistration != null) {
                try {
                    cdp.command(target.session, "Page.removeScriptToEvaluateOnNewDocument",
                            new JSONObject().put("identifier", target.pageFlushRegistration));
                } catch (Exception error) {
                    if (targets.get(target.session) != target) return;
                    if (CdpErrors.isGoneTarget(error) || !CdpErrors.isAlreadyRemoved(error)) {
                        if (target.session.isEmpty() || !CdpErrors.isGoneTarget(error)) cdp.close();
                        throw error;
                    }
                }
                target.pageFlushRegistration = null;
            }
            target.pageFlushRegistration = cdp.command(target.session, "Page.addScriptToEvaluateOnNewDocument",
                    new JSONObject().put("source", pageFlushSource()).put("runImmediately", false)).getString("identifier");
        }

        private void initialize(Target target) throws Exception {
            target.failure = null;
            ScriptDevTools cdp = client;
            boolean closeOnTimeout = target.session.isEmpty();
            if (target.session.isEmpty() && target.childDiscovery == null) discoverChildren(target, cdp);
            CompletableFuture<JSONObject> pageEnabled = target.initialPageEnable;
            target.initialPageEnable = null;
            if (pageEnabled == null) pageEnabled = cdp.commandAsync(target.session, "Page.enable", new JSONObject(), 10000, closeOnTimeout);
            // Runtime.enable replays retained console objects before its response. Seed first so
            // these contexts belong to the current frame instead of a detached placeholder.
            boolean restoring = !recovery.isEmpty();
            if (restoring) {
                pageEnabled.get(11, TimeUnit.SECONDS);
                tree(cdp.command(target.session, "Page.getFrameTree", new JSONObject()).getJSONObject("frameTree"), target.session);
            }
            CompletableFuture<JSONObject> runtimeEnabled = cdp.commandAsync(target.session, "Runtime.enable", new JSONObject(), 10000, closeOnTimeout);
            CompletableFuture.allOf(pageEnabled, runtimeEnabled).get(11, TimeUnit.SECONDS);

            // Wave 2: wake binding, frame tree and bootstrap scripts.
            List<CompletableFuture<?>> wave2 = new ArrayList<>();
            wave2.add(cdp.commandAsync(target.session, "Runtime.addBinding", new JSONObject().put("name", wakeBinding), 5000, false)
                    .handle((v, error) -> null)); // Optional wake hints; polling still works.
            for (String key : new ArrayList<>(target.registrations.keySet())) {
                if (!prepared.containsKey(key)) registrations.removeRegistration(target, key, cdp);
            }
            CompletableFuture<JSONObject> frameTreeFuture = restoring ? null : cdp.commandAsync(target.session, "Page.getFrameTree", new JSONObject(), 10000, closeOnTimeout);
            if (frameTreeFuture != null) wave2.add(frameTreeFuture);
            CompletableFuture<JSONObject> primFuture = null;
            if (target.pagePrimRegistration == null) {
                primFuture = cdp.commandAsync(target.session, "Page.addScriptToEvaluateOnNewDocument",
                        new JSONObject().put("source", pagePrimSource()).put("runImmediately", true), 10000, closeOnTimeout);
                wave2.add(primFuture);
            }
            // Seed ScriptFrames BEFORE registering the runImmediately anchor so its announcement finds the frame.
            if (frameTreeFuture != null) tree(frameTreeFuture.get(11, TimeUnit.SECONDS).getJSONObject("frameTree"), target.session);
            // A fresh root has no inherited scripts to remove. The CDP writer preserves prim -> anchor -> flush.
            CompletableFuture<JSONObject> anchor = null, flush = null;
            if (target.session.isEmpty() && prepared.isEmpty() && target.anchorRegistration == null
                    && target.pageFlushRegistration == null) {
                anchor = registrations.addAnchor(target, cdp);
                flush = cdp.commandAsync(target.session, "Page.addScriptToEvaluateOnNewDocument",
                        new JSONObject().put("source", pageFlushSource()).put("runImmediately", false), 10000, true);
                wave2.add(anchor);
                wave2.add(flush);
            }
            CompletableFuture.allOf(wave2.toArray(new CompletableFuture<?>[0])).get(11, TimeUnit.SECONDS);
            if (primFuture != null) target.pagePrimRegistration = primFuture.get().getString("identifier");
            if (anchor != null) target.anchorRegistration = anchor.get().getString("identifier");
            if (flush != null) target.pageFlushRegistration = flush.get().getString("identifier");

            registrations.addMissing(target, cdp, prepared.values());
            if (targets.get(target.session) != target) return;
            if (target.pageFlushRegistration == null) {
                target.pageFlushRegistration = cdp.command(target.session, "Page.addScriptToEvaluateOnNewDocument",
                        new JSONObject().put("source", pageFlushSource()).put("runImmediately", false)).getString("identifier");
            }
            if (target.session.isEmpty()) syncNativeRoot();
            target.initialized = true;
        }

        // The writer preserves order. Keep successful identifiers even if another command fails.
        private void remove(Prepared item, boolean valuesOnly) throws Exception {
            for (Target target : new ArrayList<>(targets.values())) {
                registrations.removeRegistration(target, item.announce, client, valuesOnly);
            }
            prepared.remove(item.announce);
        }

        private void tree(JSONObject tree, String session) {
            JSONObject root = tree.optJSONObject("frame");
            if (root == null) return;
            String targetId = root.optString("id");
            CdpFrame.walk(tree, "", frame -> {
                if (frame.id().equals(targetId)) frame(frame, session);
                else frames.seedChild(session, frame.id(), frame.parent(), frame.loader(), frame.url());
            });
            flushPendingAnnouncements();
        }

        private void frame(CdpFrame frame, String session) {
            boolean root = session.isEmpty() && frame.parent().isEmpty();
            boolean restored = frames.navigate(session, frame.id(), frame.parent(), frame.loader(), frame.url(), root);
            flushPendingAnnouncements();
            if (restored) {
                main.post(() -> {
                    Object owner = contents.get();
                    if (owner != null && !disposed) engine.onEarlyFrameRestored(owner);
                });
            } else if (root) {
                main.post(() -> {
                    Object owner = contents.get();
                    if (owner != null && !disposed) engine.onEarlyConnected(owner);
                });
            }
        }

        private void completeAnnouncement(Prepared item, String objectId, String url,
                ScriptFrames.Context context, double timeOrigin, boolean fallback) {
            if (!frames.live(context)) return;
            if (!store.runnable(item.entry, url) || !RemoteUrls.sameOrigin(url, context.document.url)
                    || !item.entry.script.runsInSubframes() && context.document != context.document.top) return;
            if (objectId.isEmpty()) {
                if (!fallback) fallback(item, context, timeOrigin, url);
                return;
            }
            // A detached opener cannot re-authorize a page bridge, including via replay.
            if (!fallback && item.realm.equals("page") && context.document == context.document.top
                    && ScriptBrowser.openedWithOpener(contents.get())) return;
            Handle handle = new Handle(this, item, objectId, url, context, timeOrigin, fallback);
            synchronized (handles) {
                for (Handle old : handles) if (old.sameFrame(handle) && old.entry.id.equals(handle.entry.id)) return;
                if (handles.size() >= 256) {
                    Handle victim = null;
                    for (Handle old : handles) {
                        if (old.archived()) { victim = old; break; }
                        if (victim == null && handle.mainFrame() && !old.mainFrame()) victim = old;
                    }
                    if (victim == null) {
                        android.util.Log.w("Chromix", "Script handle limit reached");
                        return;
                    }
                    victim.retired = true;
                    handles.remove(victim);
                    main.post(() -> { Object owner = contents.get(); if (owner != null && !disposed) engine.pruneFrames(owner); });
                }
                handles.add(handle);
            }
            main.post(() -> {
                Object owner = contents.get();
                if (owner != null && !disposed && handle.live()) handle.attached = engine.attachEarly(owner, handle);
            });
        }

        private static boolean awaitingUrl(ScriptFrames.Document doc, String announcedUrl) {
            return doc.url.isEmpty() || ("about:blank".equals(doc.url) && doc.loader.isEmpty() && !"about:blank".equals(announcedUrl));
        }

        private void flushPendingAnnouncements() {
            List<PendingAnnouncement> ready = null;
            synchronized (pendingAnnouncements) {
                if (pendingAnnouncements.isEmpty()) return;
                Iterator<PendingAnnouncement> it = pendingAnnouncements.iterator();
                while (it.hasNext()) {
                    PendingAnnouncement pending = it.next();
                    if (!frames.tracked(pending.context)) {
                        it.remove();
                        continue;
                    }
                    if (frames.live(pending.context) && !awaitingUrl(pending.context.document, pending.url)) {
                        it.remove();
                        if (ready == null) ready = new ArrayList<>();
                        ready.add(pending);
                    }
                }
            }
            if (ready != null) {
                for (PendingAnnouncement pending : ready) {
                    completeAnnouncement(pending.item, pending.objectId, pending.url,
                            pending.context, pending.timeOrigin, pending.fallback);
                }
            }
        }

        private void prune() {
            synchronized (pendingAnnouncements) { pendingAnnouncements.removeIf(p -> !frames.tracked(p.context)); }
            synchronized (handles) {
                int archived = 0;
                for (int i = handles.size() - 1; i >= 0; i--) {
                    Handle handle = handles.get(i);
                    if (handle.live() || (handle.archived() && ++archived <= 128)) continue;
                    handle.retired = true;
                    handles.remove(i);
                }
            }
            fallbacks.keySet().removeIf(context -> !frames.live(context) && !frames.archived(context));
            ScriptFrames.Document mainDoc = frames.mainDocument();
            onDemandSent.keySet().removeIf(doc -> doc != mainDoc);
            main.post(() -> { Object owner = contents.get(); if (owner != null && !disposed) engine.pruneFrames(owner); });
        }

        private void attachPolicyAndRegex(ScriptStore.Entry entry, JSONObject config,
                ScriptExclusions exclusions, JSONArray disabledSites) throws Exception {
            config.put("excludeMatch", new JSONArray(exclusions.rules))
                    .put("disabledSites", disabledSites);
            Map<String, int[][]> patterns = entry.script.regexPrograms();
            patterns.putAll(exclusions.regexPrograms());
            config.put("regexPrograms", new JSONObject(patterns));
        }

        void injectContentNow(DeferredScript task, double timeOrigin, String url,
                              java.util.function.BooleanSupplier current, Consumer<DeferredScript.Result> done) {
            ScriptStore.Entry entry = task.entry;
            ScriptDevTools cdp = client;
            ScriptFrames.Document doc = frames.mainDocument();
            if (disposed || cdp == null || cdp.isClosed() || doc == null || !frames.assignTopTimeOrigin(timeOrigin)) {
                done.accept(DeferredScript.Result.NOT_SENT);
                return;
            }
            Set<String> sent = onDemandSent.computeIfAbsent(doc, ignored -> ConcurrentHashMap.newKeySet());
            if (!sent.add(entry.id)) {
                done.accept(DeferredScript.Result.SUCCESS);
                return;
            }
            if (task.sameOriginPopup && entry.script.plainPopup()) {
                try {
                    String expression = PlainPopup.expression(task.config, timeOrigin, url, BuildConfig.VERSION_NAME, platform);
                    transport.execute(() -> {
                        CompletableFuture<JSONObject> evaluation;
                        try {
                            if (disposed || cdp != client || !current.getAsBoolean()
                                    || !stillRunnable(entry, url) || frames.mainDocument() != doc) {
                                sent.remove(entry.id);
                                done.accept(DeferredScript.Result.NOT_SENT);
                                return;
                            }
                            JSONObject args = new JSONObject().put("expression", expression).put("awaitPromise", true);
                            // BFCache and reconnect must not run the same body twice, even if the reply is lost.
                            if (!doc.announced.add(entry.id)) {
                                done.accept(DeferredScript.Result.SUCCESS);
                                return;
                            }
                            // Waiting for DOMContentLoaded must neither occupy a worker nor close the tab's root.
                            evaluation = cdp.commandAsync("", "Runtime.evaluate", args, 10000, false);
                        } catch (Exception ignored) {
                            boolean announced = doc.announced.contains(entry.id);
                            if (!announced) sent.remove(entry.id);
                            done.accept(announced ? DeferredScript.Result.FAILED : DeferredScript.Result.NOT_SENT);
                            return;
                        }
                        evaluation.whenComplete((reply, error) -> {
                            JSONObject value = reply == null ? null : reply.optJSONObject("result");
                            boolean ran = error == null && value != null && !reply.has("exceptionDetails")
                                    && value.optBoolean("value");
                            done.accept(ran ? DeferredScript.Result.SUCCESS : DeferredScript.Result.FAILED);
                        });
                    });
                } catch (Exception error) {
                    sent.remove(entry.id);
                    done.accept(DeferredScript.Result.FAILED);
                }
                return;
            }
            Prepared item = new Prepared(entry, "content");
            try {
                ScriptExclusions exclusions = store.exclusions(entry.id);
                JSONObject config = new JSONObject(task.config.toString());
                attachPolicyAndRegex(entry, config, exclusions, new JSONArray(store.disabledSites(entry.id)));
                item.source = source(item, config, null, false, false);
                transport.execute(() -> {
                    DeferredScript.Result result = DeferredScript.Result.NOT_SENT;
                    try {
                        if (!current.getAsBoolean() || disposed || cdp != client || frames.mainDocument() != doc) return;
                        int id = cdp.command("", "Page.createIsolatedWorld", new JSONObject()
                                .put("frameId", doc.id)
                                .put("worldName", "ChromeUserscripts-" + item.entry.id))
                                .getInt("executionContextId");
                        ScriptFrames.Context isolated = frames.context("", id);
                        if (disposed || cdp != client || isolated == null || isolated.document != doc
                                || frames.mainDocument() != doc) return;
                        String popup = entry.script.canRecoverPopup()
                                ? " && window === window.top && (window.opener || "
                                    + ScriptBrowser.openedWithOpener(contents.get()) + ")" : "";
                        String expression = "if(performance.timeOrigin===" + timeOrigin + popup + "){" + item.source + "\n;true}else{false}";
                        JSONObject evaluation = new JSONObject().put("expression", expression);
                        if (!isolated.uniqueId.isEmpty()) evaluation.put("uniqueContextId", isolated.uniqueId);
                        else evaluation.put("contextId", id);
                        if (!stillRunnable(entry, url) || !current.getAsBoolean()) return;
                        // createIsolatedWorld is also a round trip past pre-parser announcements.
                        // Do not race a page handle or a fallback already awaiting attachment.
                        if (entry.script.canRecoverPopup() && doc.announced.contains(entry.id)) {
                            result = DeferredScript.Result.SUCCESS;
                            return;
                        }
                        onDemand.put(item.announce, item);
                        // Once evaluation starts, even a lost reply may have run the script.
                        result = DeferredScript.Result.FAILED;
                        JSONObject reply = cdp.command("", "Runtime.evaluate", evaluation);
                        if (!reply.has("exceptionDetails") && reply.getJSONObject("result").optBoolean("value")) {
                            result = DeferredScript.Result.SUCCESS;
                        }
                    } catch (Exception ignored) {
                        // The send boundary above determines whether a retry is safe.
                    } finally {
                        if (result == DeferredScript.Result.NOT_SENT) sent.remove(entry.id);
                        done.accept(result);
                    }
                });
            } catch (Exception error) {
                sent.remove(entry.id);
                done.accept(DeferredScript.Result.FAILED);
            }
        }

        private void discoverChildren(Target target, ScriptDevTools cdp) {
            // Child attachment events can arrive before this command is acknowledged.
            // Let other sessions register while Chrome finishes discovering descendants.
            var options = new java.util.HashMap<>(IframeAttachPolicy.ENABLE);
            target.pauseChildren = demand().earlyFrames;
            if (target.pauseChildren) {
                // Chrome may pause dedicated workers even when the target filter hides them.
                // Receive their attachment so attached() can resume them without injecting scripts.
                options.put("waitForDebuggerOnStart", true);
                options.put("filter", List.of(Map.of("type", "iframe", "exclude", false),
                        Map.of("type", "worker", "exclude", false), Map.of("exclude", true)));
            }
            var discovery = cdp.commandAsync(target.session, "Target.setAutoAttach",
                    new JSONObject(options), 10000, false);
            target.childDiscovery = discovery;
            discovery.whenComplete((response, error) -> main.post(() -> {
                if (disposed || client != cdp || targets.get(target.session) != target
                        || target.childDiscovery != discovery) return;
                if (error == null) {
                    notifyIfReady(cdp);
                    return;
                }
                if (!target.session.isEmpty() && CdpErrors.isGoneTarget(error)) {
                    evictTarget(target);
                    return;
                }
                // Discovery is retried independently of Page/Runtime initialization.
                if (target.session.isEmpty()) failure = "跨进程 iframe 自动连接不可用：" + CdpErrors.message(error);
                retryAfter = System.currentTimeMillis() + reconnectBackoffMs(false, false, ++disconnectStreak);
                revision = -1;
            }));
        }

        private void notifyIfReady(ScriptDevTools cdp) {
            Object owner = contents.get();
            if (!disposed && client == cdp && owner != null && ready(owner)) engine.onEarlyConnected(owner);
        }

        private void resume(Target target, ScriptDevTools cdp) {
            if (!target.claimResume() || cdp.isClosed()) return;
            cdp.commandAsync(target.session, "Runtime.runIfWaitingForDebugger",
                    new JSONObject(), 1500, false).whenComplete((v, error) -> {
                if (error != null && !CdpErrors.isGoneTarget(error))
                    cdp.close("iframe 恢复失败：" + CdpErrors.message(error));
            });
        }

        private void attached(JSONObject params, String parent) throws Exception {
            CdpTargets.Attachment attachment = CdpTargets.attached(parent, params);
            if (attachment == null) return;
            String session = attachment.session();
            ScriptDevTools cdp = client;
            if (cdp == null) return; // An idle teardown already owns and closes the previous socket.
            Target target = new Target(session, parent);
            target.waitingForDebugger = attachment.paused();
            if (!attachment.iframe() || !needed()) {
                resume(target, cdp);
                return;
            }
            // Native inheritance only needs Page.enable queued. Pure CDP needs registration replies.
            target.initialPageEnable = cdp.commandAsync(session, "Page.enable", new JSONObject(), 10000, false);
            applyInherited(target, NativeDevToolsBridge.takeInherited(session));
            Runnable release = () -> resume(target, cdp);
            boolean wait = target.waitingForDebugger && !target.nativelyInherited && demand().earlyFrames;
            if (!wait || !main.postDelayed(release, IFRAME_WAIT_MS)) release.run();
            targets.put(session, target);
            discoverChildren(target, cdp);
            preparation.execute(() -> {
                try {
                    synchronized (registrationLock) {
                        if (disposed || client != cdp || targets.get(session) != target || !needed()) return;
                        if (!target.initialized) initialize(target);
                    }
                    main.post(() -> notifyIfReady(cdp));
                } catch (Exception error) {
                    if (client == cdp && targets.get(session) == target) {
                        if (CdpErrors.isAlreadyRemoved(error)) {
                            evictTarget(target);
                        } else {
                            target.failure = "iframe 预注册失败：" + CdpErrors.message(error);
                            revision = -1;
                        }
                    }
                } finally {
                    if (wait) {
                        main.removeCallbacks(release);
                        release.run();
                    }
                }
            });
        }

        private void detached(String session) {
            Set<String> removed = CdpTargets.subtree(session, targets.values());
            for (String id : removed) { targets.remove(id); frames.clearSession(id); }
            ScriptDevTools cdp = client;
            if (cdp != null) cdp.sessionsDetached(removed);
            prune();
            main.post(() -> notifyIfReady(cdp));
        }

        private boolean stillRunnable(ScriptStore.Entry entry, String url) {
            ScriptStore.Entry latest = store.find(entry.id);
            return entry.sameContent(latest) && store.runnable(latest, url);
        }

        private void fallback(Prepared item, ScriptFrames.Context context, double timeOrigin, String url) {
            if (!item.entry.script.autoWorld() || !frames.live(context)) return;
            if (!fallbacks.computeIfAbsent(context, ignored -> ConcurrentHashMap.newKeySet()).add(item.announce)) return;
            ScriptDevTools cdp = client;
            transport.execute(() -> {
                try {
                    if (disposed || cdp == null || cdp != client || !frames.live(context) || !stillRunnable(item.entry, url)) return;
                    int id = cdp.command(context.session, "Page.createIsolatedWorld", new JSONObject()
                            .put("frameId", context.document.id).put("worldName", "ChromeUserscripts-auto-" + item.entry.id))
                            .getInt("executionContextId");
                    ScriptFrames.Context isolated = frames.context(context.session, id);
                    // Runtime.executionContextCreated is delivered independently of the command reply.
                    for (int retry = 0; isolated == null && retry < 10; retry++) {
                        if (disposed || cdp != client || !frames.live(context)) return;
                        Thread.sleep(10);
                        isolated = frames.context(context.session, id);
                    }
                    if (isolated == null && frames.live(context)) {
                        context.document.fallbackFailure = "auto 隔离环境建立失败，请刷新页面";
                        return;
                    }
                    if (!frames.live(context) || isolated == null || isolated.document != context.document) return;
                    // Check the original document before evaluating any source. Context IDs may be reused.
                    String expression = "if(performance.timeOrigin===" + timeOrigin + "){" + item.fallbackSource + "}";
                    JSONObject evaluation = new JSONObject().put("expression", expression);
                    if (!isolated.uniqueId.isEmpty()) evaluation.put("uniqueContextId", isolated.uniqueId);
                    else evaluation.put("contextId", id);
                    if (!stillRunnable(item.entry, url) || disposed || cdp != client || !frames.live(context) || !frames.live(isolated)) return;
                    cdp.command(context.session, "Runtime.evaluate", evaluation);
                } catch (Exception error) {
                    if (context.session.isEmpty() && frames.live(context) && !CdpErrors.isAlreadyRemoved(error)) {
                        context.document.fallbackFailure = "auto 隔离环境建立失败，请刷新页面";
                    }
                }
            });
        }

        void event(JSONObject message) {
            if (disposed) return;
            try {
                String method = message.optString("method"), session = message.optString("sessionId");
                JSONObject params = message.optJSONObject("params");
                if (params == null) return;
                if (method.equals("Target.attachedToTarget")) { attached(params, session); return; }
                String removed = CdpTargets.detached(method, session, params);
                if (!removed.isEmpty()) { detached(removed); return; }
                if (method.equals("Page.frameAttached")) {
                    frames.attached(session, params.getString("frameId"), params.getString("parentFrameId"));
                    flushPendingAnnouncements();
                    return;
                }
                if (method.equals("Page.frameNavigated")) { frame(CdpFrame.read(params.getJSONObject("frame"), ""), session); prune(); return; }
                if (method.equals("Page.navigatedWithinDocument")) { frames.withinDocument(params.getString("frameId"), params.getString("url")); return; }
                if (method.equals("Page.frameDetached")) {
                    frames.detached(session, params.getString("frameId"), !"swap".equals(params.optString("reason")));
                    flushPendingAnnouncements();
                    prune();
                    return;
                }
                if (method.equals("Runtime.executionContextCreated")) {
                    JSONObject context = params.getJSONObject("context"), aux = context.optJSONObject("auxData");
                    if (aux != null) frames.created(session, context.getInt("id"), aux.optString("frameId"), context.optString("uniqueId"));
                    return;
                }
                if (method.equals("Runtime.executionContextsCleared")) { frames.clearSession(session); prune(); return; }
                if (method.equals("Runtime.executionContextDestroyed")) {
                    frames.destroyed(session, params.optInt("executionContextId", -1), params.optString("executionContextUniqueId"));
                    prune();
                    return;
                }
                if (method.equals("Runtime.exceptionThrown")) {
                    Consumer<String> diag = diagnosticListener;
                    if (diag != null) {
                        JSONObject details = params.optJSONObject("exceptionDetails");
                        if (details != null) diag.accept(CdpErrors.formatJsException(session, details));
                    }
                    return;
                }
                int contextId = params.optInt("executionContextId", -1);
                if (method.equals("Runtime.bindingCalled")) {
                    ScriptFrames.Context context = frames.context(session, contextId);
                    if (!frames.live(context)) return;
                    if (!wakeBinding.equals(params.optString("name"))) return;
                    String payload = params.optString("payload");
                    if (payload.length() > 64) return;
                    synchronized (handles) {
                        for (Handle handle : handles) if (handle.context == context && handle.announce.equals(payload)
                                && handle.live() && !handle.wakeQueued) {
                            handle.wakeQueued = true;
                            main.postDelayed(() -> {
                                synchronized (handles) { handle.wakeQueued = false; }
                                Object owner = contents.get();
                                if (owner != null && !disposed && handle.live()) engine.wakeEarly(owner, handle);
                            }, 4);
                        }
                    }
                } else if (method.equals("Runtime.consoleAPICalled") && params.optString("type").equals("debug")) {
                    ScriptFrames.Context context = frames.observedContext(session, contextId);
                    if (!frames.tracked(context)) return;
                    JSONArray args = params.getJSONArray("args");
                    String announcement = args.length() == 0 ? "" : args.getJSONObject(0).optString("value");
                    if (args.length() == 2 && anchor.equals(announcement)) {
                        double value = args.getJSONObject(1).getDouble("value");
                        if (!Double.isFinite(value)) return;
                        context.document.timeOrigin = value;
                        if (frames.live(context)) main.post(() -> {
                            Object owner = contents.get();
                            if (owner != null && !disposed) attach(owner);
                        });
                        return;
                    }
                    if (args.length() != 4) return;
                    AnnouncementMatch matched = findAnnouncement(announcement);
                    if (matched == null) {
                        // Runtime.enable can replay a retained bridge with a fresh remote object ID.
                        String key = context.uniqueId + ":" + announcement;
                        Recovery prior = recovery.get(key);
                        if (prior == null || !prior.frame.equals(context.document.id)
                                || !prior.url.equals(args.getJSONObject(1).optString("value"))
                                || prior.timeOrigin != args.getJSONObject(3).getDouble("value")
                                || args.getJSONObject(2).optString("objectId").isEmpty()
                                || !stillRunnable(prior.item.entry, prior.url)) return;
                        if (!recovery.remove(key, prior)) return;
                        matched = new AnnouncementMatch(prior.item, prior.fallback);
                    }
                    Prepared item = matched.item;
                    boolean fallback = matched.fallback;
                    String objectId = args.getJSONObject(2).optString("objectId"), url = args.getJSONObject(1).optString("value");
                    if (!store.runnable(item.entry, url)
                            || !item.entry.script.runsInSubframes() && context.document != context.document.top) return;
                    double timeOrigin = args.getJSONObject(3).getDouble("value");
                    if (!Double.isFinite(timeOrigin)) return;
                    if (objectId.isEmpty() && !args.getJSONObject(2).optString("subtype").equals("null")) return;
                    if (context.document == context.document.top && item.entry.script.canRecoverPopup()) {
                        context.document.announced.add(item.entry.id);
                    }
                    if (!frames.live(context) || awaitingUrl(context.document, url)) {
                        synchronized (pendingAnnouncements) {
                            if (pendingAnnouncements.size() < 256) {
                                pendingAnnouncements.add(new PendingAnnouncement(item, objectId, url, context, timeOrigin, fallback));
                            }
                        }
                        return;
                    }
                    completeAnnouncement(item, objectId, url, context, timeOrigin, fallback);
                }
            } catch (Exception ignored) { }
        }

        private record AnnouncementMatch(Prepared item, boolean fallback) {}

        private AnnouncementMatch findAnnouncement(String announcement) {
            Prepared item = prepared.get(announcement);
            if (item == null) item = onDemand.get(announcement);
            if (item == null) item = retiredPrepared.get(announcement);
            if (item != null) return new AnnouncementMatch(item, false);
            for (Prepared candidate : prepared.values()) {
                if (candidate.fallbackAnnounce.equals(announcement)) return new AnnouncementMatch(candidate, true);
            }
            synchronized (retiredPrepared) {
                for (Prepared candidate : retiredPrepared.values()) {
                    if (candidate.fallbackAnnounce.equals(announcement)) return new AnnouncementMatch(candidate, true);
                }
            }
            return null;
        }

        void dispose() {
            disposed = true; connectionGeneration++;
            recovery.clear();
            NativeDevToolsBridge.removeRoot(inheritSecret);
            ScriptNetwork.Cancellation cancellation = loading; if (cancellation != null) cancellation.abort();
            ScriptDevTools old = client; client = null; if (old != null) old.close();
            synchronized (pendingAnnouncements) { pendingAnnouncements.clear(); }
            synchronized (handles) { handles.clear(); }
            prepared.clear(); retiredPrepared.clear(); frames.clear(); targets.clear(); fallbacks.clear(); onDemand.clear(); onDemandSent.clear();
        }
    }
}
