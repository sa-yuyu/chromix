package io.github.chromix.script;

import io.github.chromix.script.ScriptAnnouncements.Match;
import io.github.chromix.script.ScriptAnnouncements.Pending;
import io.github.chromix.core.CdpTargets;
import io.github.chromix.core.CdpPrerender;
import io.github.chromix.core.CdpFrame;
import io.github.chromix.core.CdpFrameEvents;

import io.github.chromix.core.RemoteUrls;

import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.CdpClient;
import io.github.chromix.core.CdpServiceCoordinator;
import io.github.chromix.core.CdpScriptRegistry;
import io.github.chromix.core.ScriptSource;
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
    static final class Handle {
        final Connection connection;
        final CdpClient client;
        final ScriptStore.Entry entry;
        final String objectId, key, token, announce, url, realm;
        final boolean fallback;
        final ScriptFrames.Context context;
        boolean attached;
        volatile boolean retired;
        boolean wakeQueued;
        volatile String failure;
        final double timeOrigin;
        final long valuesRevision;
        Handle(Connection connection, Prepared prepared, String objectId, String url,
                ScriptFrames.Context context, double timeOrigin, boolean fallback) {
            this.connection = connection; this.client = connection.client; this.entry = prepared.entry; this.objectId = objectId;
            this.fallback = fallback;
            valuesRevision = prepared.valuesRevision;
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
        String source, policy, values, changes, baseSource, valuesSignature;
        boolean hasBase, hasValues;

        record Part(String key, String source) {}

        static String digest(String value) {
            if (value == null) return "null";
            try {
                byte[] bytes = java.security.MessageDigest.getInstance("SHA-256")
                        .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                StringBuilder hex = new StringBuilder(bytes.length * 2 + 16);
                hex.append(value.length()).append(':');
                for (byte b : bytes) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
                return hex.toString();
            } catch (java.security.NoSuchAlgorithmException impossible) {
                return value.length() + ":" + value.hashCode();
            }
        }

        void recordValues(String value) {
            values = value;
            hasValues = value != null;
            valuesSignature = digest(value);
        }

        void releaseSources() {
            source = null;
            baseSource = null;
            values = null;
        }

        boolean hasBasePart() {
            return hasBase || baseSource != null;
        }

        boolean sharesBase(Prepared other) {
            return hasBasePart() && other.hasBasePart() && key.equals(other.key);
        }

        List<Part> parts() {
            Part launch = new Part(announce, source);
            return !hasBasePart() ? List.of(launch) : List.of(new Part(key, baseSource), launch);
        }

        static String arguments(String announceId, String changesJson) {
            String patch = changesJson == null ? "null" : ScriptSource.quoteAsciiJson(changesJson);
            return "(" + JSONObject.quote(announceId) + "," + patch + ")";
        }

        String arguments(boolean fallback) {
            return arguments(fallback ? fallbackAnnounce : announce, changes);
        }
        // A replayed context can have applied updates since injection. Reconcile it in full.
        long valuesRevision = -1;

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
            this(entry, realm, null);
        }
        Prepared(ScriptStore.Entry entry, String realm, Prepared reuse) {
            key = reuse == null ? "__userscript_" + UUID.randomUUID().toString().replace("-", "") : reuse.key;
            token = reuse == null ? UUID.randomUUID().toString() : reuse.token;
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
        public volatile String pagePrimRegistration;
        public volatile String pageRuntimeRegistration;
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
            else if ("__page_runtime__".equals(entry.getKey())) target.pageRuntimeRegistration = entry.getValue();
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
            if (target.pageRuntimeRegistration != null) identifiers.add(target.pageRuntimeRegistration);
            if (target.pageFlushRegistration != null) identifiers.add(target.pageFlushRegistration);
            if (target.anchorRegistration != null) identifiers.add(target.anchorRegistration);
            for (String id : identifiers) cleanupCommand(transport, pending, target.session,
                    CdpScriptRegistry.REMOVE, Map.of("identifier", id));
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
    private record Demand(long scriptRevision, boolean scripts, boolean earlyFrames, boolean pageScripts) { }
    private Demand cachedDemand;

    private synchronized Demand demand() {
        long scriptRev = store.scriptConfigurationRevision();
        if (cachedDemand == null || cachedDemand.scriptRevision != scriptRev) {
            boolean scripts = false, earlyFrames = false, pageScripts = false;
            if (store.allowed("global")) for (ScriptStore.Entry entry : store.all()) {
                if (!entry.enabled || !entry.script.limitations.isEmpty()) continue;
                scripts = true;
                if (entry.script.runsInSubframes() && entry.script.earlyRuntime()) earlyFrames = true;
                if (entry.script.pageWorld() || entry.script.autoWorld()) pageScripts = true;
                if (earlyFrames && pageScripts) break;
            }
            cachedDemand = new Demand(scriptRev, scripts, earlyFrames, pageScripts);
        }
        return cachedDemand;
    }

    boolean needsRegistration(String url) {
        // A child can commit before the first parent callback reveals its URL.
        return demand().earlyFrames || hasEarlyMainScript(url);
    }

    boolean hasEarlyMainScript(String url) {
        return store.allowed("global") && store.all().stream()
                .anyMatch(entry -> entry.script.earlyRuntime() && store.runnable(entry, url));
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

    private void disposeConnection(Object contents) {
        Connection existing = connection(contents);
        if (existing != null) {
            existing.dispose();
            connections.remove(existing);
        }
        engine.stopContents(contents);
    }

    void lifecycle(Object contents, ScriptTrace.Lifecycle step) {
        Connection c = connection(contents);
        if (c != null && c.trace != null && !c.disposed) {
            c.observeTrace();
            c.trace.lifecycle(step);
        }
    }

    void observe(Object contents) {
        if (closed) return;
        try {
            if (contents == null || ChromeHost.destroyed(contents)) return;
            boolean incognito = ChromeHost.incognito(contents);
            if (incognito && !store.incognitoScripts()) {
                disposeConnection(contents);
                return;
            }
            Connection connection = connection(contents);
            if (connection == null) {
                Object tab = ScriptBrowser.findTab(contents);
                connection = new Connection(contents, ChromeHost.tabId(tab), incognito);
                connections.add(connection);
                lifecycle(contents, ScriptTrace.Lifecycle.START);
            }
            connection.refresh();
        } catch (Throwable ignored) { /* The owner can be absent while a tab is being created. Retry at page activation. */ }
    }

    void prepareNavigation(Object contents, int tabId, long deadline) {
        if (closed || ChromeHost.destroyed(contents)) return;
        boolean incognito = ChromeHost.incognito(contents);
        if (incognito && !store.incognitoScripts()) {
            disposeConnection(contents);
            return;
        }
        Connection c = connection(contents);
        if (c == null) {
            c = new Connection(contents, tabId, incognito);
            connections.add(c);
            lifecycle(contents, ScriptTrace.Lifecycle.START);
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
                if (contents == null || ChromeHost.destroyed(contents)
                        || (connection.incognito && !store.incognitoScripts())) {
                    connection.dispose(); connections.remove(connection);
                    if (contents != null) engine.stopContents(contents);
                    continue;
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

    CdpClient reloadClient(Object contents) {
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
        CdpClient client = c.client;
        return client != null && !client.isClosed();
    }

    public static long reconnectBackoffMs(boolean starting, boolean warmingUp, int failureStreak) {
        if (starting) return 80L;
        if (warmingUp) return 250L;
        if (failureStreak <= 1) return 300L;
        if (failureStreak == 2) return 1500L;
        return 5000L;
    }

    // The socket may appear before Chrome publishes a restored tab. Keep the
    // tab's two discovery retries independent of any wait for the service.
    static final class FirstTargetRetry {
        private static final long[] SERVICE_WAITS_MS = {40, 80, 160, 160};
        private int serviceRetries, targetRetries;

        long nextWaitMs(boolean serviceUnavailable, long runtimeAgeMs, long now, long navigationDeadline) {
            long remaining = 4000L - runtimeAgeMs;
            if (navigationDeadline > 0) remaining = Math.min(remaining, navigationDeadline - now);
            if (remaining <= 0) return 0;
            if (!serviceUnavailable) return targetRetries++ < 2 ? Math.min(40L, remaining) : 0;
            if (serviceRetries >= SERVICE_WAITS_MS.length) return 0;
            return Math.min(SERVICE_WAITS_MS[serviceRetries++], remaining);
        }
    }

    static final long VALUES_REFRESH_DEBOUNCE_MS = 1500L;
    private static final long VALUE_CONFIRMATION_TIMEOUT_MS = 5000L;

    static boolean shouldDeferValuesRefresh(boolean configChanged, boolean valuesChanged, long dirtyAgeMs) {
        return !configChanged && valuesChanged && dirtyAgeMs >= 0 && dirtyAgeMs < VALUES_REFRESH_DEBOUNCE_MS;
    }

    static boolean canRetryPreparation(boolean retryable, long retryAt, long nowMs) {
        return retryable && nowMs >= retryAt;
    }

    static boolean shouldRefreshForWriters(boolean hasHealthyWriter, boolean retryable,
            long retryAt, long retryAfter, long nowMs) {
        if (nowMs < retryAfter) return false;
        return hasHealthyWriter || canRetryPreparation(retryable, retryAt, nowMs);
    }

    // Visibility can precede navigation. Only resume an already managed connection.
    void reconnectVisible(Object contents) {
        if (closed || contents == null) return;
        Connection c = connection(contents);
        if (c == null || c.disposed) return;
        if (c.trace != null && c.connectionGeneration != 0 && c.needed()) {
            c.observeTrace();
            c.trace.visibility(false);
        }
        if (c.busy || c.connectionGeneration == 0) return;
        CdpClient client = c.client;
        if (client != null && !client.isClosed()) return;
        if (ChromeHost.destroyed(contents) || !c.needed()) return;
        c.refresh();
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
        else c.injection.injectContentNow(task, timeOrigin, url, current, done);
    }

    void close() {
        closed = true; main.removeCallbacksAndMessages(null);
        startup.clear();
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

    void evaluate(Handle handle, String method, JSONArray arguments, boolean stringify, Consumer<Object> callback) {
        if (closed) { callback.accept(null); return; }
        CdpClient cdp = handle.client;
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
            // Wire, upload and snapshot methods verify handle.token internally.
            String body = "command".equals(method)
                    ? "return runtime.snapshot(" + JSONObject.quote(handle.token) + ",0) !== null ? (" + code + ") : null;"
                    : "return " + code + ";";
            JSONObject invocation = new JSONObject()
                    .put("functionDeclaration", "function(runtime" + (signature.isEmpty() ? "" : "," + signature)
                            + "){" + body + "}")
                    .put("arguments", params).put("returnByValue", true).put("silent", true);
            if ("readUpload".equals(method)) invocation.put("awaitPromise", true);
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

    final class Connection implements CdpFrameEvents {
        final ScriptPreparation scripts = new ScriptPreparation(this, store, engine, startup, platform);
        final ScriptChildTargets children = new ScriptChildTargets(this, main, preparation);
        final ScriptOnDemand injection = new ScriptOnDemand(this, transport, platform, store);

        ScriptTemplates templates() { return templates; }
        boolean earlyFrames() { return demand().earlyFrames; }

        final WeakReference<Object> contents;
        final int tabId;
        final boolean incognito;
        final ScriptTrace trace;
        final String wakeBinding = "__userscript_wake_" + UUID.randomUUID().toString().replace("-", "");
        final String anchor = UUID.randomUUID().toString();
        final String pagePrimKey = "__cp_prim_" + UUID.randomUUID().toString().replace("-", "");
        final String pageStageSecret = UUID.randomUUID().toString().replace("-", "");
        final String inheritSecret = UUID.randomUUID().toString().replace("-", "");
        final ScriptFrames frames = new ScriptFrames();
        final Map<String, Target> targets = new ConcurrentHashMap<>();
        final ScriptRegistrations registrations = new ScriptRegistrations(targets, this::evictTarget, this::anchorSource, scripts::parts);
        final Map<ScriptFrames.Context, Set<String>> fallbacks = new ConcurrentHashMap<>();
        final Map<ScriptFrames.Document, Set<String>> onDemandSent = new ConcurrentHashMap<>();
        final Map<ScriptFrames.Document, Set<String>> lateDispatched = new ConcurrentHashMap<>();
        // Socket reader never waits for this lock. Registration updates are serialized per tab.
        final Object registrationLock = new Object();
        volatile int connectionGeneration;
        final ScriptAnnouncements announcements = new ScriptAnnouncements(frames);
        final List<Handle> handles = new ArrayList<>();
        volatile CdpClient client;
        volatile boolean busy, disposed;
        volatile boolean nativeRootDirty = true, lastNativeEarlyFrames, lastNativePageScripts;
        volatile String failure;
        volatile long revision = -1, appliedConfigRevision = -1, appliedValuesRevision = -1, valuesDirtySince, retryAfter;
        // A dependency failure belongs to the affected scripts. Keep its retry schedule
        // independent of transport failures and publication of healthy scripts' values.
        private record PreparationFailure(Set<String> ids, String message, int attempts, long retryAt, boolean retryable) {}
        private volatile PreparationFailure preparationFailure;
        volatile int disconnectStreak;
        volatile long startupDeadline;
        final long createdAt = android.os.SystemClock.uptimeMillis();
        Connection(Object contents, int tabId) { this(contents, tabId, null); }
        Connection(Object contents, int tabId, Boolean incognito) {
            this.contents = new WeakReference<>(contents);
            this.tabId = tabId;
            this.incognito = Boolean.TRUE.equals(incognito);
            trace = contents == null || engine == null ? null : ScriptTrace.create(engine.moduleLog, tabId, incognito);
        }

        // Only the main thread owns connections. Exclude private tabs from reported counts.
        private void observeTrace() {
            if (trace == null) return;
            int managed = 0;
            for (Connection c : connections) if (c.trace != null && !c.disposed) managed++;
            trace.observe(connectionGeneration, managed);
        }

        private void traceReady(Object owner) {
            if (trace != null && needed() && ready(owner)) {
                observeTrace();
                trace.ready();
            }
        }

        private void traceFailure(String stage, int attempts, long delay, Throwable failure) {
            if (trace == null) return;
            String evidence = CdpErrors.fields(failure);
            int generation = connectionGeneration;
            main.post(() -> {
                if (!disposed && generation == connectionGeneration && contents.get() != null && needed()) {
                    observeTrace();
                    trace.failed(stage, attempts, delay, evidence);
                }
            });
        }

        private String diagnosticFailure() {
            if (failure != null) return failure;
            PreparationFailure prep = preparationFailure;
            if (prep != null) return prep.message;
            for (Target target : targets.values()) if (target.failure != null) return target.failure;
            ScriptFrames.Document document = frames.mainDocument();
            return document == null ? null : document.fallbackFailure;
        }

        void recordLatePrepError(String scriptId, String url, Throwable error) {
            String message = error == null ? "依赖加载失败" : "依赖加载失败：" + error.getMessage();
            engine.recordLatePrepError(contents.get(), scriptId, url, message);
        }

        private record Recovery(Prepared item, String frame, String url, double timeOrigin, boolean fallback) {}
        private final Map<String, Recovery> recovery = new ConcurrentHashMap<>();

        // Keep replay identity, never the old CDP object or its route.
        void resetForReconnect() {
            synchronized (handles) {
                if (handles.isEmpty()) return;
                for (Handle h : handles) {
                    if (h.retired) continue;
                    h.retired = true;
                    if (h.context.uniqueId.isEmpty()) continue;
                    recovery.put(h.context.uniqueId + ":" + h.announce,
                            new Recovery(new Prepared(h), h.context.document.id, h.url, h.timeOrigin, h.fallback));
                }
                handles.clear();
            }
            // Queue pruning before Runtime.enable can replay the old document's announcements.
            main.post(() -> {
                Object owner = contents.get();
                if (owner != null && !disposed) engine.pruneFrames(owner);
            });
        }

        private void openRoot(int generation) throws Exception {
            openRoot(generation, null);
        }

        private void openRoot(int generation, String promoted) throws Exception {
            resetForReconnect();
            targets.clear(); frames.clear(); fallbacks.clear(); onDemandSent.clear(); lateDispatched.clear();
            if (promoted == null) announcements.clear();
            else announcements.prune();
            nativeRootDirty = true;
            Consumer<JSONObject> events = message -> {
                if (!disposed && connectionGeneration == generation) event(message);
            };
            Consumer<String> disconnected = reason -> main.post(() -> {
                if (!disposed && connectionGeneration == generation) {
                    failure = "早期脚本连接已断开，请刷新页面";
                    if (trace != null && contents.get() != null && needed()) {
                        CdpClient current = client;
                        if (current != null && current.isClosed() && generation == connectionGeneration) {
                            observeTrace();
                            trace.lost(current);
                        }
                    }
                    revision = -1; appliedConfigRevision = -1;
                }
            });
            client = promoted == null ? new CdpClient(tabId, events, disconnected)
                    : CdpClient.target(promoted, events, disconnected);
            Target root = new Target("", ""); targets.put("", root);
            initialize(root, promoted != null);
            if (disposed || generation != connectionGeneration) { client.close(); return; }
            boolean early = store.all().stream().anyMatch(e ->
                    e.enabled && e.script.limitations.isEmpty() && e.script.earlyRuntime());
            client.watchPrerenders(transport, early, new Prerender(generation));
            // Allow attached subtargets to replay their own announcements, then drop misses.
            if (!recovery.isEmpty()) main.postDelayed(() -> {
                if (connectionGeneration == generation) recovery.clear();
            }, 10_000L);
            main.post(() -> {
                Object owner = contents.get();
                if (owner != null && !disposed && connectionGeneration == generation) {
                    observeTrace();
                    engine.onEarlyConnected(owner);
                }
            });
        }

        private final class Prerender implements CdpPrerender.Listener {
            private final int generation;
            private final Set<String> live = ConcurrentHashMap.newKeySet();

            Prerender(int generation) { this.generation = generation; }

            private boolean current() {
                CdpClient owner = client;
                return !disposed && generation == connectionGeneration && contents.get() != null
                        && owner != null && !owner.isClosed() && needed();
            }

            @Override public void detached(String session) { live.remove(session); }

            @Override public void attached(CdpClient tab, String session, String id, Runnable resume) {
                live.add(session);
                preparation.execute(() -> {
                    try {
                        synchronized (registrationLock) {
                            if (!current() || !live.contains(session)) return;
                            // The renderer may not exist yet. Queue the complete ordered batch
                            // before resuming, without awaiting renderer-side acknowledgements.
                            tab.commandAsync(session, "Page.enable", new JSONObject(), 5000, false);
                            CdpScriptRegistry registry = tab.scripts(session);
                            add(registry, pagePrimSource(), "");
                            if (demand().pageScripts) add(registry, pageRuntimeSource(), "");
                            add(registry, anchorSource(), "ChromeUserscripts-document");
                            try {
                                // A prerender is a top-level document, including for @noframes.
                                for (Prepared item : announcements.active()) {
                                    if (!current() || !live.contains(session)) return;
                                    for (Prepared.Part part : scripts.parts(item))
                                        registry.addAsync(ScriptRegistrations.parameters(item, part, false),
                                                5000, false, null);
                                }
                            } finally { add(registry, pageFlushSource(), ""); }
                        }
                    } catch (Exception unavailable) {
                        // Activation still installs the regular root and on-demand scripts.
                    } finally { resume.run(); }
                });
            }

            private void add(CdpScriptRegistry registry, String source, String world) {
                registry.addAsync(CdpScriptRegistry.parameters(source, world, false), 5000, false, null);
            }

            @Override public void activated(String page) {
                preparation.execute(() -> {
                    synchronized (registrationLock) {
                        if (!current()) return;
                        CdpClient previous = client;
                        ++connectionGeneration;
                        client = null;
                        try {
                            // Keep the promoted agent alive until the new direct client has attached.
                            openRoot(connectionGeneration, page);
                            failure = null;
                        } catch (Exception unavailable) {
                            if (client != null) client.close();
                            revision = -1;
                        } finally { previous.close(); }
                        main.post(Connection.this::refresh);
                    }
                });
            }
        }

        private Future<Integer> openFirstTarget(int generation) {
            return transport.submit(() -> {
                FirstTargetRetry retry = new FirstTargetRetry();
                int current = generation;
                for (int attempt = 0; ; attempt++) {
                    boolean serviceUnavailable;
                    long waitMs;
                    synchronized (registrationLock) {
                        if (disposed || connectionGeneration != current || contents.get() == null || !needed()) return current;
                        if (attempt > 0) current = ++connectionGeneration;
                        try {
                            openRoot(current);
                            return current;
                        } catch (java.io.IOException error) {
                            if (client != null || disposed) throw error;
                            serviceUnavailable = CdpErrors.isServiceUnavailable(error);
                            long now = android.os.SystemClock.uptimeMillis();
                            waitMs = retry.nextWaitMs(serviceUnavailable, now - startedAt, now, startupDeadline);
                            if (waitMs == 0) throw error;
                        }
                    }
                    // Never hold the registration lock across the shared wakeup.
                    if (serviceUnavailable) CdpServiceCoordinator.awaitRetry(waitMs);
                    else Thread.sleep(waitMs);
                }
            });
        }

        // Only the writer's tab must publish its snapshot before an awaited write can navigate.
        // Keep the bridge free for unrelated requests and coalesce writes from the same exchange.
        private final Set<ScriptEngine.Instance> writers = new LinkedHashSet<>();

        void confirmValues(ScriptEngine.Instance writer, JSONObject reply) {
            writer.values.awaitPublication(reply, store.valuesRevision());
            if (writers.add(writer) && writers.size() == 1) main.post(this::publishValues);
            main.postAtTime(() -> {
                if (!writer.values.expire(reply)) return;
                if (!writer.values.awaitingPublication()) writers.remove(writer);
                if (writer.stopped) return;
                // The transaction committed. Keep valuePatch so the renderer won't roll it back.
                try { reply.put("error", "脚本数据已保存，但新页面的数据同步超时"); }
                catch (org.json.JSONException ignored) { }
                engine.enqueueReply(writer, reply);
            }, reply, android.os.SystemClock.uptimeMillis() + VALUE_CONFIRMATION_TIMEOUT_MS);
        }

        void cancelValues(ScriptEngine.Instance writer) {
            if (writers.remove(writer)) writer.values.cancelPublication(main::removeCallbacksAndMessages);
        }

        private void publishValues() {
            if (closed || disposed || busy || writers.isEmpty()) return;
            PreparationFailure failed = preparationFailure;
            long nowMs = System.currentTimeMillis();
            boolean hasHealthyWriter = false;
            writers.removeIf(writer -> {
                if (failed != null && failed.ids.contains(writer.earlyHandle.entry.id)) return false;
                writer.values.publish(appliedValuesRevision, reply -> {
                    main.removeCallbacksAndMessages(reply);
                    engine.enqueueReply(writer, reply);
                });
                return !writer.values.awaitingPublication();
            });
            for (ScriptEngine.Instance writer : writers) {
                if (failed == null || !failed.ids.contains(writer.earlyHandle.entry.id)) {
                    hasHealthyWriter = true;
                    break;
                }
            }
            if (shouldRefreshForWriters(hasHealthyWriter, failed != null && failed.retryable,
                    failed == null ? Long.MAX_VALUE : failed.retryAt, retryAfter, nowMs)) {
                refresh();
            }
        }

        void refresh() {
            long next = store.configurationRevision(), configRevision = store.scriptConfigurationRevision();
            long valuesRevision = store.valuesRevision();
            if (disposed) return;
            boolean scriptsNeeded = needed();
            if (!scriptsNeeded) {
                if (trace != null) trace.finish(false);
                scripts.cancel();
            }
            if (busy) return;
            if (!scriptsNeeded) {
                if (!store.allowed("global")) startup.clear();
                if (client == null) {
                    revision = next; appliedConfigRevision = configRevision; appliedValuesRevision = valuesRevision;
                    valuesDirtySince = 0; disconnectStreak = 0; failure = null; preparationFailure = null; retryAfter = 0; return;
                }
                busy = true;
                preparation.execute(() -> {
                    synchronized (registrationLock) {
                        try {
                            disconnectIdle();
                            revision = next; appliedConfigRevision = configRevision; appliedValuesRevision = valuesRevision;
                            valuesDirtySince = 0; disconnectStreak = 0; failure = null; preparationFailure = null; retryAfter = 0;
                        }
                        finally { busy = false; }
                    }
                });
                return;
            }
            CdpClient current = client;
            boolean connected = current != null && !current.isClosed();
            // A visible callback can start a new generation before the reader's close notification.
            if (!connected && current != null && trace != null && !trace.observedLoss(connectionGeneration)) {
                observeTrace();
                trace.lost(current);
            }
            if (!connected && trace != null) trace.needsReconnect();
            long nowMs = System.currentTimeMillis();
            boolean configChanged = !connected || appliedConfigRevision != configRevision;
            PreparationFailure previous = configChanged ? null : preparationFailure;
            boolean retryScripts = canRetryPreparation(previous != null && previous.retryable,
                    previous == null ? Long.MAX_VALUE : previous.retryAt, nowMs);
            if (connected && revision == next && !retryScripts && targets.values().stream().noneMatch(Target::needsRepair)) {
                valuesDirtySince = 0;
                return;
            }
            if (nowMs < retryAfter) {
                if (trace != null) trace.skip("backoff");
                return;
            }
            if (!connected && connectionGeneration != 0 && connections.size() >= 32
                    && android.os.SystemClock.uptimeMillis() >= startupDeadline
                    && ScriptBrowser.hiddenTab(contents.get())) {
                if (trace != null) {
                    observeTrace();
                    trace.visibility(true);
                    trace.skip("hidden_limit");
                }
                return;
            }
            boolean valuesChanged = !connected || appliedValuesRevision != valuesRevision;
            boolean deferFailed = previous != null && (!retryScripts || valuesChanged && !writers.isEmpty());
            if (connected && !configChanged && !retryScripts && valuesChanged && writers.isEmpty()) {
                if (valuesDirtySince == 0) valuesDirtySince = nowMs;
                if (shouldDeferValuesRefresh(false, true, nowMs - valuesDirtySince)) return;
            }
            if (trace != null && trace.recovering()) {
                observeTrace();
                trace.retry();
            }
            busy = true;
            preparation.execute(() -> {
                Future<Integer> opening = null;
                String stage = "templates";
                try {
                    // Also covers enabling scripts after launch and a failed prewarm.
                    if (disposed || !needed()) return;
                    loadTemplates();
                    stage = "connect";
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
                        if (opening == null) for (Prepared old : announcements.active()) existingById.put(old.entry.id, old);
                    }

                    stage = "prepare";
                    // Phase 2 (lock-free): prepare scripts while Chrome makes the first target available.
                    Map<String, ScriptStore.Entry> selected = new LinkedHashMap<>();
                    if (store.allowed("global")) for (ScriptStore.Entry entry : store.all()) {
                        if (entry.enabled && entry.script.limitations.isEmpty() && entry.script.preRegisterBody())
                            selected.put(entry.id, entry);
                    }
                    List<Prepared> toInstall = new ArrayList<>();
                    Set<String> failedIds = new HashSet<>();
                    if (deferFailed) {
                        failedIds.addAll(previous.ids);
                        selected.keySet().removeAll(previous.ids);
                    }
                    ScriptPreparation.PrepareResult preparationError = scripts.prepareScripts(configRevision, existingById, selected, toInstall, failedIds);
                    String lastFailure = null;
                    Throwable lastRegisterError = null;
                    stage = "connect";
                    if (opening != null) generation = opening.get(12, TimeUnit.SECONDS);
                    stage = "register";

                    // Phase 3 (short lock): include targets attached during preparation.
                    synchronized (registrationLock) {
                        if (disposed || generation != connectionGeneration || contents.get() == null
                                || configRevision != store.scriptConfigurationRevision()) return;
                        if (client == null || client.isClosed()) { revision = -1; appliedConfigRevision = -1; return; }
                        List<Target> attached = new ArrayList<>(targets.values());
                        for (Target target : attached) {
                            try {
                                if (target.discoveryFailed() || target.pauseChildren != demand().earlyFrames)
                                    children.discoverChildren(target, client);
                                if (target.session.isEmpty() && !target.initialized) initialize(target);
                                if (target.initialized) target.failure = null;
                            } catch (Exception error) {
                                if (!target.session.isEmpty() && CdpErrors.isAlreadyRemoved(error)) {
                                    evictTarget(target);
                                } else if (target.session.isEmpty()) {
                                    lastFailure = "早期脚本初始化失败：" + CdpErrors.message(error);
                                    lastRegisterError = error;
                                } else {
                                    target.failure = "iframe 状态同步失败：" + CdpErrors.message(error);
                                }
                            }
                        }
                        children.initializePending(attached, client);
                        for (Prepared old : new ArrayList<>(announcements.active())) {
                            if (!selected.containsKey(old.entry.id) || failedIds.contains(old.entry.id)) {
                                announcements.purge(old.entry.id);
                                remove(old, false);
                                nativeRootDirty = true;
                            }
                        }
                        Set<Target> flushTargets = new LinkedHashSet<>();
                        boolean pageEnabled = demand().pageScripts;
                        for (Target target : new ArrayList<>(targets.values())) {
                            if (!target.initialized) continue;
                            try {
                                if (pageEnabled && target.pageRuntimeRegistration == null) {
                                    target.pageRuntimeRegistration = client.scripts(target.session)
                                            .add(CdpScriptRegistry.parameters(pageRuntimeSource(), "", true));
                                    nativeRootDirty = true;
                                    flushTargets.add(target);
                                } else if (!pageEnabled && target.pageRuntimeRegistration != null) {
                                    String oldId = target.pageRuntimeRegistration;
                                    try {
                                        client.scripts(target.session).removeAsync(oldId, 10000, target.session.isEmpty())
                                                .get(11, TimeUnit.SECONDS);
                                    } catch (Exception error) {
                                        if (!target.session.isEmpty() && CdpErrors.isGoneTarget(error)) {
                                            evictTarget(target);
                                            continue;
                                        }
                                        if (!CdpErrors.isAlreadyRemoved(error) || CdpErrors.isGoneTarget(error)) {
                                            client.close();
                                            throw error;
                                        }
                                    }
                                    target.pageRuntimeRegistration = null;
                                    nativeRootDirty = true;
                                }
                            } catch (Exception error) {
                                if (client == null || client.isClosed()) throw error;
                                if (target.session.isEmpty()) {
                                    lastFailure = "早期脚本运行环境初始化失败：" + CdpErrors.message(error);
                                    lastRegisterError = error;
                                } else {
                                    target.failure = "框架运行环境同步失败：" + CdpErrors.message(error);
                                }
                            }
                        }
                        Target root = targets.get("");
                        boolean batch = opening != null && root != null && root.initialized && announcements.active().isEmpty();
                        for (Prepared item : toInstall) {
                            if (disposed || configRevision != store.scriptConfigurationRevision()) break;
                            try {
                                // A nested frame can commit during a GM write. Keep the old
                                // registration until its replacement covers every live target.
                                Prepared prior = existingById.get(item.entry.id);
                                boolean valuesOnly = (!configChanged && valuesChanged)
                                        || (prior != null && item.sharesBase(prior));
                                if (valuesOnly) {
                                    announcements.install(item);
                                    nativeRootDirty = true;
                                    for (Target target : new ArrayList<>(targets.values())) {
                                        if (target.initialized && registrations.register(target, item, client, false)
                                                && item.realm.equals("page")) flushTargets.add(target);
                                    }
                                }
                                for (Prepared old : new ArrayList<>(announcements.active())) {
                                    if (old != item && old.entry.id.equals(item.entry.id)) {
                                        if (old.entry.sameContent(item.entry)) announcements.retire(old);
                                        else announcements.purge(old.entry.id);
                                        remove(old, valuesOnly);
                                        nativeRootDirty = true;
                                    }
                                }
                                if (!valuesOnly) {
                                    announcements.install(item);
                                    nativeRootDirty = true;
                                }
                            } catch (Exception error) {
                                if (client == null || client.isClosed()) throw error;
                                if (announcements.registered(item.announce)) {
                                    announcements.retire(item);
                                    remove(item, false);
                                    nativeRootDirty = true;
                                }
                                lastFailure = "早期脚本准备失败：" + CdpErrors.message(error);
                                lastRegisterError = error;
                            }
                        }
                        if (batch && !disposed && configRevision == store.scriptConfigurationRevision()) {
                            registrations.addMissing(root, client, toInstall, true);
                            if (toInstall.stream().anyMatch(item -> item.realm.equals("page") || item.entry.script.autoWorld()))
                                flushTargets.add(root);
                        }
                        // Keep installation order for new scripts, then repair any missing registrations.
                        Set<Prepared> pending = new LinkedHashSet<>(toInstall);
                        pending.retainAll(new HashSet<>(announcements.active()));
                        pending.addAll(announcements.active());
                        for (Target target : new ArrayList<>(targets.values())) {
                            if (!target.initialized) continue;
                            if (target.pageFlushRegistration == null) flushTargets.add(target);
                            for (Prepared item : pending) {
                                try {
                                    // A child may have initialized before the first batch was prepared.
                                    if (registrations.register(target, item, client, batch) && item.realm.equals("page")) flushTargets.add(target);
                                } catch (Exception error) {
                                    if (target.session.isEmpty()) {
                                        lastFailure = "框架脚本准备失败：" + CdpErrors.message(error);
                                        lastRegisterError = error;
                                    } else {
                                        target.failure = "框架脚本准备失败：" + CdpErrors.message(error);
                                    }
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
                                    lastRegisterError = error;
                                } else {
                                    target.failure = "页面阶段初始化失败：" + CdpErrors.message(error);
                                }
                            }
                        }
                        if (lastFailure == null) {
                            if (preparationError != null) {
                                long now = System.currentTimeMillis();
                                int attempts = preparationError.attempts() > 0
                                        ? preparationError.attempts()
                                        : (previous == null ? 1 : previous.attempts + 1);
                                if (!preparationError.retryable()) {
                                    if (preparationError.reportFailure()
                                            && (previous == null || !previous.ids.equals(failedIds) || previous.retryable)) {
                                        traceFailure("prepare", attempts, -1L, preparationError.failure());
                                    }
                                    preparationFailure = new PreparationFailure(Set.copyOf(failedIds),
                                            preparationError.message(), attempts, Long.MAX_VALUE, false);
                                } else {
                                    long retryAt = preparationError.retryAtMs() > 0
                                            ? preparationError.retryAtMs()
                                            : now + reconnectBackoffMs(false, false, attempts);
                                    long delay = Math.max(0L, retryAt - now);
                                    if (preparationError.reportFailure()) {
                                        traceFailure("prepare", attempts, delay, preparationError.failure());
                                    }
                                    preparationFailure = new PreparationFailure(Set.copyOf(failedIds),
                                            preparationError.message(), attempts, retryAt, true);
                                    if (delay > 0 && delay < 1000L) main.postDelayed(() -> { if (!closed && !disposed) refresh(); }, delay);
                                }
                            } else if (!deferFailed) {
                                preparationFailure = null;
                            }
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
                            traceFailure("register", disconnectStreak, delay, lastRegisterError);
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
                        CdpClient old = client; client = null; if (old != null) old.close();
                        announcements.clear();
                        disconnectStreak++;
                        long nowUptime = android.os.SystemClock.uptimeMillis();
                        boolean starting = nowUptime <= startupDeadline;
                        boolean warmingUp = (nowUptime - startedAt) < 15_000L || (nowUptime - createdAt) < 8_000L;
                        long delay = reconnectBackoffMs(starting, warmingUp, disconnectStreak);
                        traceFailure(stage, disconnectStreak, delay, error);
                        retryAfter = System.currentTimeMillis() + delay;
                        if (delay < 1000L) main.postDelayed(() -> { if (!closed && !disposed) refresh(); }, delay);
                    }
                } finally {
                    synchronized (registrationLock) {
                        if (!disposed && !needed()) disconnectIdle();
                        else if (!disposed && client != null && !client.isClosed()) {
                            syncNativeRoot();
                            for (Prepared item : announcements.active()) item.releaseSources();
                        }
                        if (disposed) {
                            NativeDevToolsBridge.removeRoot(inheritSecret);
                            CdpClient old = client; client = null; if (old != null) old.close();
                        }
                        busy = false;
                        if (!disposed) {
                            main.post(() -> {
                                publishValues();
                                Object owner = contents.get();
                                if (owner != null && !disposed) {
                                    traceReady(owner);
                                    engine.onEarlyConnected(owner);
                                }
                            });
                        }
                    }
                }
            });
        }

        boolean needed() {
            return demand().scripts && (!incognito || store.incognitoScripts());
        }

        /** Unlike dispose(), this leaves the owner available for a later re-enable. */
        private void disconnectIdle() {
            CdpClient old = client;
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
                preparationFailure = null;
                announcements.clear(); targets.clear(); frames.clear(); fallbacks.clear(); onDemandSent.clear(); lateDispatched.clear();
                synchronized (handles) { handles.clear(); }
                recovery.clear();
                main.post(() -> { Object owner = contents.get(); if (owner != null && !disposed) engine.pruneFrames(owner); });
            }
        }

        void evictTarget(Target target) {
            if (target == null || target.session.isEmpty() || !targets.remove(target.session, target)) return;
            frames.clearSession(target.session);
            prune();
            CdpClient cdp = client;
            main.post(() -> notifyIfReady(cdp));
        }

        private String pagePrimSource() {
            return templates.pagePrim()
                    .replace("__INHERIT_SECRET__", inheritSecret)
                    .replace("__PAGE_PRIM_KEY__", JSONObject.quote(pagePrimKey))
                    .replace("__WAKE_BINDING__", JSONObject.quote(wakeBinding))
                    .replace("__PAGE_STAGE_SECRET__", JSONObject.quote(pageStageSecret));
        }

        private NativeDevToolsBridge.ScriptSpec pageRuntimeSpec() {
            String head = "/*cp:" + inheritSecret + "*/(()=>{'use strict';const g=globalThis,k="
                    + JSONObject.quote(pagePrimKey)
                    + ";const p=Object.prototype.hasOwnProperty.call(g,k)?g[k]:null;"
                    + "if(!p||typeof p.setRuntime!=='function')return;"
                    + "const r=p.readProto?p.call(p.readProto,location):location.protocol;"
                    + "if(r!=='http:'&&r!=='https:')return;"
                    + "p.setRuntime(" + JSONObject.quote(pageStageSecret) + ",";
            return new NativeDevToolsBridge.ScriptSpec("__page_runtime__", List.of(
                    NativeDevToolsBridge.ScriptSpec.Chunk.inline(head),
                    NativeDevToolsBridge.ScriptSpec.Chunk.shared(templates.pageRuntimeKey(), templates.pageRuntimeBody()),
                    NativeDevToolsBridge.ScriptSpec.Chunk.inline(");})();")), "");
        }

        private String pageRuntimeSource() {
            return pageRuntimeSpec().materialize();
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
            // Inherited registrations only cover future documents. With no early frame
            // scripts, let each CDP target install its anchor and catch up live frames.
            boolean framesEnabled = earlyFrames();
            boolean pageEnabled = demand().pageScripts;
            if (!framesEnabled) {
                if (nativeRootDirty || lastNativeEarlyFrames || lastNativePageScripts) {
                    NativeDevToolsBridge.removeRoot(inheritSecret);
                    lastNativeEarlyFrames = false;
                    lastNativePageScripts = false;
                    nativeRootDirty = false;
                }
                return;
            }
            if (!nativeRootDirty && lastNativeEarlyFrames && lastNativePageScripts == pageEnabled) return;
            List<NativeDevToolsBridge.ScriptSpec> specs = new ArrayList<>();
            specs.add(new NativeDevToolsBridge.ScriptSpec("__page_prim__", pagePrimSource(), ""));
            if (pageEnabled) specs.add(pageRuntimeSpec());
            specs.add(new NativeDevToolsBridge.ScriptSpec("__anchor__", anchorSource(), "ChromeUserscripts-document"));
            for (Prepared item : announcements.active()) {
                if (!item.entry.script.runsInSubframes()) continue;
                String world = item.realm.equals("content") ? "ChromeUserscripts-" + item.entry.id : "";
                try {
                    specs.addAll(scripts.nativeSpecs(item, world));
                } catch (Exception ignored) {
                    // Pure-CDP fallback remains active if rebuilding a released script fails.
                }
            }
            specs.add(new NativeDevToolsBridge.ScriptSpec("__page_flush__", pageFlushSource(), ""));
            NativeDevToolsBridge.updateRoot(inheritSecret, specs);
            lastNativeEarlyFrames = true;
            lastNativePageScripts = pageEnabled;
            nativeRootDirty = false;
        }

        private void refreshPageFlush(Target target) throws Exception {
            CdpClient cdp = client;
            if (cdp == null || targets.get(target.session) != target) return;
            // flush() is idempotent. A document must always have a flush registered.
            String next = cdp.scripts(target.session).add(CdpScriptRegistry.parameters(pageFlushSource(), "", false));
            if (target.pageFlushRegistration != null) {
                try {
                    cdp.scripts(target.session).remove(target.pageFlushRegistration);
                } catch (Exception error) {
                    if (targets.get(target.session) != target) return;
                    if (CdpErrors.isGoneTarget(error) || !CdpErrors.isAlreadyRemoved(error)) {
                        if (target.session.isEmpty() || !CdpErrors.isGoneTarget(error)) cdp.close();
                        throw error;
                    }
                }
            }
            target.pageFlushRegistration = next;
        }

        void initialize(Target target) throws Exception {
            initialize(target, false);
        }

        private void initialize(Target target, boolean promoted) throws Exception {
            target.failure = null;
            CdpClient cdp = client;
            boolean closeOnTimeout = target.session.isEmpty();
            if (target.session.isEmpty() && target.childDiscovery == null) children.discoverChildren(target, cdp);
            CompletableFuture<JSONObject> pageEnabled = target.initialPageEnable;
            target.initialPageEnable = null;
            if (pageEnabled == null) pageEnabled = cdp.commandAsync(target.session, "Page.enable", new JSONObject(), 10000, closeOnTimeout);
            // Runtime.enable replays retained console objects before its response. Seed first so
            // these contexts belong to the current frame instead of a detached placeholder.
            boolean restoring = promoted || !recovery.isEmpty();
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
                if (!announcements.owns(key)) registrations.removeRegistration(target, key, cdp);
            }
            CompletableFuture<JSONObject> frameTreeFuture = restoring ? null : cdp.commandAsync(target.session, "Page.getFrameTree", new JSONObject(), 10000, closeOnTimeout);
            if (frameTreeFuture != null) wave2.add(frameTreeFuture);
            CompletableFuture<JSONObject> primFuture = null;
            if (target.pagePrimRegistration == null) {
                primFuture = cdp.scripts(target.session).addAsync(
                        CdpScriptRegistry.parameters(pagePrimSource(), "", true), 10000, closeOnTimeout, null);
                wave2.add(primFuture);
            }
            CompletableFuture<JSONObject> pageRuntimeFuture = null;
            if (demand().pageScripts && target.pageRuntimeRegistration == null) {
                pageRuntimeFuture = cdp.scripts(target.session).addAsync(
                        CdpScriptRegistry.parameters(pageRuntimeSource(), "", true), 10000, closeOnTimeout, null);
                wave2.add(pageRuntimeFuture);
            }
            // Seed ScriptFrames BEFORE registering the runImmediately anchor so its announcement finds the frame.
            if (frameTreeFuture != null) tree(frameTreeFuture.get(11, TimeUnit.SECONDS).getJSONObject("frameTree"), target.session);
            // A fresh root has no inherited scripts to remove. The CDP writer preserves prim -> pageRuntime -> anchor -> flush.
            CompletableFuture<JSONObject> anchor = null, flush = null;
            if (target.session.isEmpty() && announcements.active().isEmpty() && target.anchorRegistration == null
                    && target.pageFlushRegistration == null) {
                anchor = registrations.addAnchor(target, cdp);
                flush = cdp.scripts(target.session).addAsync(
                        CdpScriptRegistry.parameters(pageFlushSource(), "", false), 10000, true, null);
                wave2.add(anchor);
                wave2.add(flush);
            }
            CompletableFuture.allOf(wave2.toArray(new CompletableFuture<?>[0])).get(11, TimeUnit.SECONDS);
            if (primFuture != null) target.pagePrimRegistration = CdpScriptRegistry.identifier(primFuture.get());
            if (pageRuntimeFuture != null) target.pageRuntimeRegistration = CdpScriptRegistry.identifier(pageRuntimeFuture.get());
            if (anchor != null) target.anchorRegistration = CdpScriptRegistry.identifier(anchor.get());
            if (flush != null) target.pageFlushRegistration = CdpScriptRegistry.identifier(flush.get());

            registrations.addMissing(target, cdp, announcements.active(), !target.initialized && !restoring);
            if (targets.get(target.session) != target) return;
            if (target.pageFlushRegistration == null) {
                target.pageFlushRegistration = cdp.scripts(target.session).add(CdpScriptRegistry.parameters(pageFlushSource(), "", false));
            }
            if (target.session.isEmpty()) syncNativeRoot();
            target.initialized = true;
            injection.dispatchLateForSession(target.session);
        }

        // The writer preserves order. Keep successful identifiers even if another command fails.
        private void remove(Prepared item, boolean valuesOnly) throws Exception {
            for (Target target : new ArrayList<>(targets.values())) {
                registrations.removeRegistration(target, item.announce, client, valuesOnly);
            }
            if (item.hasBase && !announcements.sharedBase(item)) {
                for (Target target : new ArrayList<>(targets.values())) {
                    registrations.removeRegistration(target, item.key, client, valuesOnly);
                }
            }
            announcements.remove(item);
            item.releaseSources();
            if (!item.entry.script.autoWorld()) item.changes = null;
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
            } else {
                injection.dispatchLate(frames.document(frame.id()));
                if (root) {
                    main.post(() -> {
                        Object owner = contents.get();
                        if (owner != null && !disposed) engine.onEarlyConnected(owner);
                    });
                }
            }
        }

        private void completeAnnouncement(Prepared item, String objectId, String url,
                ScriptFrames.Context context, double timeOrigin, boolean fallback) {
            if (!frames.live(context)) return;
            if (!stillRunnable(item.entry, url) || !RemoteUrls.sameOrigin(url, context.document.url)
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

        private void flushPendingAnnouncements() {
            for (Pending pending : announcements.ready()) {
                completeAnnouncement(pending.item(), pending.objectId(), pending.url(),
                        pending.context(), pending.timeOrigin(), pending.fallback());
            }
        }

        void prune() {
            announcements.prune();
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
            onDemandSent.keySet().removeIf(doc -> !frames.liveDocument(doc) && !frames.archivedDocument(doc));
            lateDispatched.keySet().removeIf(doc -> !frames.liveDocument(doc) && !frames.archivedDocument(doc));
            main.post(() -> { Object owner = contents.get(); if (owner != null && !disposed) engine.pruneFrames(owner); });
        }

        void notifyIfReady(CdpClient cdp) {
            Object owner = contents.get();
            if (!disposed && client == cdp && owner != null && ready(owner)) {
                traceReady(owner);
                engine.onEarlyConnected(owner);
            }
        }

        boolean stillRunnable(ScriptStore.Entry entry, String url) {
            if (incognito && !store.incognitoScripts()) return false;
            ScriptStore.Entry latest = store.find(entry.id);
            return entry.sameContent(latest) && store.runnable(latest, url);
        }

        private void fallback(Prepared item, ScriptFrames.Context context, double timeOrigin, String url) {
            if (!item.entry.script.autoWorld() || !frames.live(context)) return;
            if (!fallbacks.computeIfAbsent(context, ignored -> ConcurrentHashMap.newKeySet()).add(item.announce)) return;
            CdpClient cdp = client;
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
                    // Build the fallback source lazily only when the page realm actually fails.
                    ScriptPreparation.FallbackPayload payload = scripts.fallback(item);
                    // Check the original document before evaluating any source. Context IDs may be reused.
                    String expression = "if(performance.timeOrigin===" + timeOrigin + "){" + payload.source() + payload.arguments() + "}";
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

        @Override public void frameAttached(String session, String id, String parent) {
            frames.attached(session, id, parent);
            flushPendingAnnouncements();
        }

        @Override public void frameNavigated(String session, CdpFrame frame) {
            frame(frame, session);
            prune();
        }

        @Override public void frameDetached(String session, String id, boolean swap) {
            frames.detached(session, id, !swap);
            flushPendingAnnouncements();
            prune();
        }

        @Override public void withinDocument(String session, String id, String url) {
            frames.withinDocument(id, url);
        }

        void event(JSONObject message) {
            if (disposed) return;
            try {
                String method = message.optString("method"), session = message.optString("sessionId");
                JSONObject params = message.optJSONObject("params");
                if (params == null) return;
                if (method.equals("Target.attachedToTarget")) { children.attached(params, session); return; }
                String removed = CdpTargets.detached(method, session, params);
                if (!removed.isEmpty()) { children.detached(removed); return; }
                if (dispatchFrame(session, method, params)) return;
                if (method.equals("Runtime.executionContextCreated")) {
                    JSONObject context = params.getJSONObject("context"), aux = context.optJSONObject("auxData");
                    if (aux != null) {
                        boolean isDefault = aux.optBoolean("isDefault");
                        ScriptFrames.Document doc = frames.created(
                                session, context.getInt("id"), aux.optString("frameId"), context.optString("uniqueId"), isDefault);
                        if (isDefault && doc != null) injection.dispatchLate(doc);
                    }
                    return;
                }
                if (method.equals("Runtime.executionContextsCleared")) { frames.clearSession(session); prune(); return; }
                if (method.equals("Runtime.executionContextDestroyed")) {
                    frames.destroyed(session, params.optInt("executionContextId", -1), params.optString("executionContextUniqueId"));
                    prune();
                    return;
                }
                int contextId = params.optInt("executionContextId", -1);
                if (method.equals("Runtime.bindingCalled")) {
                    ScriptFrames.Context context = frames.context(session, contextId);
                    if (!frames.live(context)) return;
                    if (!wakeBinding.equals(params.optString("name"))) return;
                    String payload = params.optString("payload");
                    if (payload.length() > 64) return;
                    if (payload.startsWith("port-") && payload.length() == 41) {
                        ScriptBodyPort.observed(payload, context);
                        return;
                    }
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
                    Match matched = announcements.find(announcement);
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
                        matched = new Match(prior.item, prior.fallback);
                    }
                    Prepared item = matched.item();
                    boolean fallback = matched.fallback();
                    String objectId = args.getJSONObject(2).optString("objectId"), url = args.getJSONObject(1).optString("value");
                    if (!stillRunnable(item.entry, url)
                            || !item.entry.script.runsInSubframes() && context.document != context.document.top) return;
                    double timeOrigin = args.getJSONObject(3).getDouble("value");
                    if (!Double.isFinite(timeOrigin)) return;
                    if (objectId.isEmpty() && !args.getJSONObject(2).optString("subtype").equals("null")) return;
                    if (context.document == context.document.top && item.entry.script.canRecoverPopup()) {
                        context.document.announced.add(item.entry.id);
                    }
                    if (announcements.defer(new Pending(item, objectId, url, context, timeOrigin, fallback))) return;
                    completeAnnouncement(item, objectId, url, context, timeOrigin, fallback);
                }
            } catch (Exception ignored) { }
        }

        void dispose() {
            if (trace != null) {
                observeTrace();
                trace.lifecycle(ScriptTrace.Lifecycle.DISPOSE);
                trace.finish(true);
            }
            disposed = true; connectionGeneration++;
            preparationFailure = null;
            for (var writer : new ArrayList<>(writers)) cancelValues(writer);
            recovery.clear();
            NativeDevToolsBridge.removeRoot(inheritSecret);
            scripts.cancel();
            CdpClient old = client; client = null; if (old != null) old.close();
            synchronized (handles) { handles.clear(); }
            announcements.clear(); frames.clear(); targets.clear(); fallbacks.clear(); onDemandSent.clear(); lateDispatched.clear();
        }
    }
}
