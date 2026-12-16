// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpTargets;

import io.github.chromix.core.RemoteUrls;



import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.ScriptDevTools;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** One page connection, independently owned from userscripts and Cookie requests. */
public final class AdBlockSession implements AutoCloseable {
    private final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = ReloadWorkers.thread(task, "Adblock-page"); thread.setDaemon(true); return thread;
    });
    private final AdBlockFrames rootFrames = new AdBlockFrames();
    private final Map<RequestKey, Pending> pending = new HashMap<>();
    private final Map<RequestKey, EarlyResource> earlyResources = new HashMap<>();
    private record EarlyResource(String frameId, String networkId, JSONObject details, String origin,
                                 ScheduledFuture<?> timeout) {}
    private final Supplier<AdBlockEngine> engine;
    private final Supplier<JSONObject> configuration;
    private final ModuleLog log;
    private final AdBlockPageLog pageLog;
    private final AdBlockCounts.Tab counts;
    private final AdBlockCosmetics.RuleSaver saver;
    // The native implementation is compiled only into opt-in Debug builds.
    private volatile FrameTarget rootTarget;
    private final String inheritSecret = UUID.randomUUID().toString().replace("-", "");
    private final String strictBypassParam = "__cpab_allow_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    private final Map<String, Long> strictBypass = new HashMap<>();
    private final Map<String, BypassNonce> pendingBypassTokens = new LinkedHashMap<>();
    private record BypassNonce(String host, long expiresAt) {}
    private final Map<String, AdBlockDecision> responseModifiers = new LinkedHashMap<>();
    private final Map<String, FrameTarget> children = new HashMap<>();
    private final Map<String, WorkerChild> workers = new HashMap<>();
    private volatile AdBlockFrameTargets frameTargets;
    private volatile boolean childScriptletFailure;
    private volatile String childStyleStatus = "";
    private boolean frameAttachEnabled;
    volatile long observedRequests, confirmedRequests, failOpenRequests;
    volatile java.util.function.Consumer<String> diagnosticListener;
    final int tabId;
    public volatile boolean ready, closed;
    volatile long fetchEnabledAt;
    boolean startupServiceUnavailable;
    volatile String failure;
    private volatile ScriptDevTools cdp;
    private final java.util.concurrent.atomic.AtomicInteger queued = new java.util.concurrent.atomic.AtomicInteger();
    private volatile AdBlockFrameFetch browser;
    private int waitingForTree;
    private record RequestKey(String session, String id, boolean browser) {}
    private static final class Pending {
        final RequestKey key;
        final AdBlockFrames context;
        final String id, networkId, frameId;
        final boolean isDocumentResource;
        final long logId;
        final JSONObject request;
        final String origin, document;
        ScheduledFuture<?> timeout;
        boolean decided;
        AdBlockDecision decision = AdBlockDecision.allow("disconnected");
        Pending(RequestKey key, AdBlockFrames context, String id, String networkId, String frameId,
                boolean isDocumentResource, long logId, JSONObject request, String origin, String document) {
            this.key = key; this.context = context;
            this.id = id; this.networkId = networkId == null ? "" : networkId;
            this.frameId = frameId == null ? "" : frameId;
            this.isDocumentResource = isDocumentResource;
            this.logId = logId; this.request = request; this.origin = origin; this.document = document;
        }
    }
    // Called on a setup thread. No request matching or CDP command waits on the reader.
    AdBlockSession(int tabId, Supplier<AdBlockEngine> engine, Supplier<JSONObject> configuration,
                   ModuleLog log, AdBlockCounts.Tab counts, AdBlockPageLog pageLog, AdBlockCosmetics.RuleSaver saver) {
        this.counts = counts; this.pageLog = pageLog;
        this.tabId = tabId; this.engine = engine; this.configuration = configuration; this.log = log; this.saver = saver;
    }
    public boolean reloadPage() {
        ScriptDevTools client = cdp;
        if (closed || client == null) return false;
        try {
            client.commandAsync("Page.reload", new JSONObject(), 5000, false);
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    private String anchorSource() {
        return "/*cp:" + inheritSecret + "*/void 0";
    }

    private void syncNativeRoot() {
        if (closed) return;
        JSONObject settings = configuration.get();
        if (settings == null || !settings.optBoolean("enabled") || engine.get() == null) {
            NativeDevToolsBridge.removeRoot(inheritSecret);
            return;
        }
        List<NativeDevToolsBridge.ScriptSpec> specs = new ArrayList<>();
        specs.add(new NativeDevToolsBridge.ScriptSpec("__anchor__", anchorSource(), "ChromeAdblock-anchor"));
        FrameTarget root = rootTarget;
        if (root != null) {
            List<NativeDevToolsBridge.ScriptSpec> current = root.scripts.currentSpecs();
            specs.addAll(current);
        }
        NativeDevToolsBridge.updateRoot(inheritSecret, specs, inheritanceFlags(
                specs.size() > 1, !(io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.degraded())));
    }

    static int inheritanceFlags(boolean hasScriptlets, boolean allowRestore) {
        int flags = NativeDevToolsBridge.FLAG_ENABLE_FETCH | NativeDevToolsBridge.FLAG_ATTACH_WORKERS;
        return hasScriptlets && allowRestore ? flags | NativeDevToolsBridge.FLAG_PAGE_RESTORE : flags;
    }

    /** Unified lifecycle for both the main document target (session="") and OOPIF child targets. */
    private final class FrameTarget {
        final String session;
        final AdBlockFrames frames;
        final AdBlockScriptlets scripts;
        final AdBlockCosmetics styles;
        final boolean nativelyInherited, nativeFetchEnabled, adoptedScripts;
        volatile String anchorRegistration;
        boolean stopping, gone, responseFetchArmed, treeReady;
        final java.util.function.Consumer<JSONObject> route = this::browserRequest;

        // Browser Fetch may beat this session's initial frame tree. Queue only matching
        // inputs, never complete CDP requests, until that first document is known.
        final Map<RequestKey, EarlyResource> initial = new HashMap<>();

        void drainInitial(boolean attached) {
            for (var entry : initial.entrySet()) {
                RequestKey key = entry.getKey();
                EarlyResource resource = entry.getValue();
                resource.timeout().cancel(false);
                waitingForTree--;
                String origin = frames.documentUrl(resource.frameId());
                if (!attached || closed || origin.isEmpty() || frames.topUrl().isEmpty()) {
                    browser.allow(key.id());
                    continue;
                }
                JSONObject details = resource.details();
                try {
                    details.put("originURL", origin).put("topURL", frames.topUrl());
                    match(key, frames, resource.networkId(), resource.frameId(), false, details, resource.origin());
                } catch (Exception error) { browser.allow(key.id()); }
            }
            initial.clear();
        }

        void browserRequest(JSONObject params) {
            AdBlockFrameFetch bridge = browser;
            String id = params.optString("requestId");
            if (queued.incrementAndGet() > 2048) {
                queued.decrementAndGet();
                bridge.allow(id);
                return;
            }
            try {
                loop.execute(() -> {
                    queued.decrementAndGet();
                    if (closed || stopping || children.get(session) != this
                            || !bridge.owns(frames.attachedRoot(), route)
                            || pending.size() + earlyResources.size() + waitingForTree >= 64) {
                        bridge.allow(id);
                        return;
                    }
                    try {
                        JSONObject details = frames.request(params);
                        JSONObject request = params.getJSONObject("request");
                        details.put("range", AdBlockRequestAction.responseControl(request, "Range"))
                                .put("ifRange", AdBlockRequestAction.responseControl(request, "If-Range"));
                        observedRequests++;
                        RequestKey key = new RequestKey(session, id, true);
                        String networkId = params.optString("networkId");
                        String origin = AdBlockRequestAction.requestOrigin(request);
                        if (frames.root().isEmpty() && !treeReady) {
                            ScheduledFuture<?> timeout = loop.schedule(() -> {
                                if (initial.remove(key) != null) {
                                    waitingForTree--;
                                    bridge.allow(id);
                                }
                            }, 150, TimeUnit.MILLISECONDS);
                            initial.put(key, new EarlyResource(frames.attachedRoot(), networkId, details, origin, timeout));
                            waitingForTree++;
                        } else if (details.optString("originURL").isEmpty()) bridge.allow(id);
                        else match(key, frames, networkId, frames.attachedRoot(), false, details, origin);
                    } catch (Exception error) { bridge.allow(id); }
                });
            } catch (RejectedExecutionException ignored) { queued.decrementAndGet(); bridge.allow(id); }
        }
        CompletableFuture<?> preparing = CompletableFuture.completedFuture(null);

        FrameTarget(ScriptDevTools client, AdBlockFrames frames, String anchorId) throws Exception {
            this.session = "";
            this.frames = frames;
            this.scripts = new AdBlockScriptlets(client, engine, configuration, AdBlockSession.this::dispatch,
                    "", AdBlockSession.this::syncNativeRoot);
            this.styles = new AdBlockCosmetics(client, frames, engine, configuration,
                    AdBlockSession.this::dispatch, saver);
            this.nativelyInherited = false;
            this.nativeFetchEnabled = false;
            this.adoptedScripts = false;
            this.anchorRegistration = anchorId;
        }

        FrameTarget(String session, AdBlockFrames parent, String frame, Map<String, String> inherited) throws Exception {
            this.session = session;
            this.frames = new AdBlockFrames(parent, frame);
            this.scripts = new AdBlockScriptlets(cdp, engine, configuration, AdBlockSession.this::dispatch, session);
            this.styles = new AdBlockCosmetics(cdp, frames, engine, configuration,
                    AdBlockSession.this::dispatch, saver, session);
            this.nativelyInherited = inherited != null && !inherited.isEmpty();
            this.nativeFetchEnabled = nativelyInherited && inherited.containsKey("__fetch__");
            this.anchorRegistration = nativelyInherited ? inherited.get("__anchor__") : null;
            FrameTarget root = rootTarget;
            this.adoptedScripts = nativelyInherited && root != null && scripts.adoptInherited(inherited, root.scripts);
        }

        boolean isRoot() { return session.isEmpty(); }

        CompletableFuture<?> step(String method, JSONObject params) {
            return stopping || closed ? AdBlockFrameTargets.failed(new CancellationException())
                    : cdp.commandAsync(session, method, params, 1500, false);
        }

        CompletableFuture<?> installStylesAsync() {
            return styles.installAsync().handle((value, error) -> {
                if (error != null) styles.unavailable(error instanceof Exception ex ? ex : new IllegalStateException(error));
                return null;
            });
        }

        CompletableFuture<?> prepareChild() {
            if (browser != null) browser.register(frames.attachedRoot(), route);
            // Child requests can start before Page.enable or the frame tree replies.
            AdBlockEngine eng = engine.get();
            responseFetchArmed = eng != null && eng.hasResponseModifiers();
            CompletableFuture<?> fetch = nativeFetchEnabled && !responseFetchArmed
                    ? CompletableFuture.completedFuture(null)
                    : step("Fetch.enable", fetchEnableParams(eng));
            CompletableFuture<?> page = step("Page.enable", new JSONObject());
            FrameTarget root = rootTarget;
            CompletableFuture<?> syncInherited = adoptedScripts && root != null
                    ? scripts.syncMissingFramesFrom(root.scripts)
                    : CompletableFuture.completedFuture(null);
            preparing = page
                    .thenComposeAsync(v -> {
                        if (stopping || closed) return AdBlockFrameTargets.failed(new CancellationException());
                        CompletableFuture<?> net = step("Network.enable", AdBlockCosmetics.object("maxTotalBufferSize", 1048576,
                                "maxResourceBufferSize", 262144, "maxPostDataSize", 1));
                        CompletableFuture<?> rt = step("Runtime.enable", new JSONObject());
                        CompletableFuture<?> tree = step("Page.getFrameTree", new JSONObject());
                        return CompletableFuture.allOf(net, rt, tree).thenApply(ignored -> tree.join());
                    }, AdBlockSession.this::dispatch)
                    .thenComposeAsync(v -> {
                        if (stopping || closed) return AdBlockFrameTargets.failed(new CancellationException());
                        frames.tree(((JSONObject) v).optJSONObject("frameTree"));
                        treeReady = true;
                        drainInitial(true);
                        CompletableFuture<?> regScripts;
                        if (adoptedScripts) {
                            regScripts = CompletableFuture.completedFuture(null);
                        } else {
                            String childUrl = frames.documentUrl(frames.root());
                            if (childUrl.isEmpty()) childUrl = frames.topUrl();
                            regScripts = scripts.refreshForUrl(childUrl);
                        }
                        return CompletableFuture.allOf(fetch, regScripts, installStylesAsync(), syncInherited);
                    }, AdBlockSession.this::dispatch);
            return preparing;
        }

        void handleNonFetchEvent(String method, JSONObject params) throws Exception {
            frames.event(method, params);
            if (isRoot()) syncPage();
            scripts.event(method, params);
            try { styles.event(method, params); }
            catch (Exception error) { styles.unavailable(error); }
        }

        void syncResponseFetch(ScriptDevTools client, AdBlockEngine currentEngine, boolean needResp) {
            if (!stopping && !gone && responseFetchArmed != needResp) {
                responseFetchArmed = needResp;
                client.commandAsync(session, "Fetch.enable", fetchEnableParams(currentEngine), 1500, false);
            }
        }

        void tickTarget() {
            scripts.tick();
            styles.tick();
        }

        boolean scriptFailed() {
            return (!scripts.failure.isEmpty() || scripts.errors > 0);
        }

        CompletableFuture<?> closeTarget(ScriptDevTools client) {
            if (browser != null && !isRoot()) browser.unregister(frames.attachedRoot(), route);
            drainInitial(false);
            stopping = true;
            forgetRequests(session);
            boolean activeClient = !gone && client != null && !client.isClosed();
            String anchorId = anchorRegistration;
            anchorRegistration = null;
            CompletableFuture<?> release = !activeClient ? CompletableFuture.completedFuture(null)
                    : client.commandAsync(session, "Fetch.disable", new JSONObject(), 1500, false)
                            .handle((v, e) -> {
                                if (e == null || (!isRoot() && AdBlockScriptlets.isAlreadyRemovedError(e))) return null;
                                throw e instanceof CompletionException ce ? ce : new CompletionException(e);
                            });
            CompletableFuture<?> removeAnchor = !activeClient || anchorId == null
                    ? CompletableFuture.completedFuture(null)
                    : client.commandAsync(session, "Page.removeScriptToEvaluateOnNewDocument",
                                    AdBlockCosmetics.object("identifier", anchorId), 1500, false)
                            .handle((v, e) -> {
                                if (e == null || (!isRoot() && AdBlockScriptlets.isAlreadyRemovedError(e))) return null;
                                throw e instanceof CompletionException ce ? ce : new CompletionException(e);
                            });
            return CompletableFuture.allOf(release, removeAnchor, scripts.close(), styles.close(),
                    preparing.handle((v, e) -> null));
        }

        void detached() {
            if (browser != null) browser.unregister(frames.attachedRoot(), route);
            drainInitial(false);
            stopping = gone = true;
            forgetRequests(session);
            scripts.detached();
            styles.detached();
        }
    }

    private final class WorkerChild {
        final String session, url;
        boolean stopping, gone;
        CompletableFuture<?> preparing = CompletableFuture.completedFuture(null);
        WorkerChild(String session, String url) { this.session = session; this.url = url == null ? "" : url; }
        CompletableFuture<?> prepare() {
            AdBlockEngine eng = engine.get();
            preparing = stopping || closed ? AdBlockFrameTargets.failed(new CancellationException())
                    : cdp.commandAsync(session, "Fetch.enable", fetchEnableParams(eng, false), 1500, false);
            return preparing;
        }
        CompletableFuture<?> close() {
            stopping = true; forgetRequests(session);
            CompletableFuture<?> release = gone ? CompletableFuture.completedFuture(null)
                    : cdp.commandAsync(session, "Fetch.disable", new JSONObject(), 1500, false).handle((v, e) -> null);
            return CompletableFuture.allOf(release, preparing.handle((v, e) -> null));
        }
        void detached() { stopping = gone = true; forgetRequests(session); }
    }

    private JSONObject fetchEnableParams(AdBlockEngine eng) {
        return fetchEnableParams(eng, true);
    }

    static JSONObject fetchEnableParams(AdBlockEngine eng, boolean allowDocumentResponse) {
        try {
            JSONArray patterns = new JSONArray().put(AdBlockCosmetics.object("urlPattern", "*", "requestStage", "Request"));
            if (allowDocumentResponse && eng != null && eng.hasResponseModifiers()) {
                patterns.put(AdBlockCosmetics.object("urlPattern", "*",
                        "resourceType", "Document", "requestStage", "Response"));
            }
            return new JSONObject().put("patterns", patterns).put("handleAuthRequests", false);
        } catch (Exception impossible) { throw new AssertionError(impossible); }
    }

    private String consumeBypassParam(String url, String host, String method) {
        if (!"GET".equalsIgnoreCase(method) || host == null || host.isEmpty()) return null;
        int q = url.indexOf('?');
        if (q < 0) return null;
        int hash = url.indexOf('#', q);
        String beforeQuery = url.substring(0, q);
        String query = hash >= 0 ? url.substring(q + 1, hash) : url.substring(q + 1);
        String frag = hash >= 0 ? url.substring(hash) : "";
        String prefix = strictBypassParam + "=";
        String matchedToken = null;
        StringBuilder kept = new StringBuilder();
        for (String pair : query.split("&", -1)) {
            if (matchedToken == null && pair.startsWith(prefix)) {
                matchedToken = pair.substring(prefix.length());
                continue;
            }
            if (kept.length() > 0) kept.append('&');
            kept.append(pair);
        }
        if (matchedToken == null || matchedToken.isEmpty()) return null;
        long now = System.currentTimeMillis();
        BypassNonce nonce = pendingBypassTokens.get(matchedToken);
        if (nonce == null || nonce.expiresAt < now || !nonce.host.equalsIgnoreCase(host)) {
            if (nonce != null && nonce.expiresAt < now) pendingBypassTokens.remove(matchedToken);
            return null;
        }
        String cleaned = beforeQuery + (kept.length() > 0 ? "?" + kept : "") + frag;
        if (!AdBlockRequestAction.queryRewrite(url, cleaned)) return null;
        pendingBypassTokens.remove(matchedToken);
        return cleaned;
    }

    private String appendBypassParam(String url, String host) {
        long now = System.currentTimeMillis();
        pendingBypassTokens.values().removeIf(n -> n.expiresAt < now);
        while (pendingBypassTokens.size() >= 32) {
            pendingBypassTokens.remove(pendingBypassTokens.keySet().iterator().next());
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        String targetHost = host == null ? "" : host.toLowerCase(Locale.ROOT);
        pendingBypassTokens.put(token, new BypassNonce(targetHost, now + 120_000L));
        String pair = strictBypassParam + "=" + token;
        int hash = url.indexOf('#');
        String base = hash >= 0 ? url.substring(0, hash) : url;
        String frag = hash >= 0 ? url.substring(hash) : "";
        return base + (base.contains("?") ? "&" : "?") + pair + frag;
    }

    private void forgetRequests(String session) {
        for (Pending item : new ArrayList<>(pending.values())) if (session.equals(item.key.session())) {
            if (item.key.browser() && !item.decided) browser.allow(item.id);
            pending.remove(item.key); if (item.timeout != null) item.timeout.cancel(false);
            AdBlockLogDetails.complete(log, item.logId, item.decision, "unknown");
        }
    }

    public CompletableFuture<Boolean> prepareReload(String url) {
        return CompletableFuture.supplyAsync(() -> rootTarget, loop).thenComposeAsync(root -> {
            if (!ready || closed || root == null) return CompletableFuture.completedFuture(false);
            return root.scripts.refreshForUrl(url).thenApplyAsync(ignored ->
                    !closed && ready && root == rootTarget && root.scripts.matchesHost(RemoteUrls.site(url)), loop);
        }, loop);
    }

    public ScriptDevTools reloadClient() { return ready && !closed ? cdp : null; }

    public boolean filteringAt(long navigationElapsedMs) {
        return ready && fetchEnabledAt > 0 && fetchEnabledAt <= navigationElapsedMs;
    }

    void connect() { connect(null); }

    long connectedAt() { return fetchEnabledAt; }
    boolean needsTargetRecheck() { return cdp != null && cdp.needsTargetRecheck(); }

    private Runnable disconnectListener;

    void connect(Runnable onDisconnected) {
        disconnectListener = onDisconnected;
        try {
            ScriptDevTools client = new ScriptDevTools(tabId, message -> {
                String method = message.optString("method");
                if (method.equals("Target.attachedToTarget") || method.equals("Target.detachedFromTarget") || method.equals("Inspector.detached")
                        || method.equals("Fetch.requestPaused") || method.startsWith("Page.frame")
                        || method.equals("Page.navigatedWithinDocument") || method.equals("Network.requestWillBeSent")
                        || method.equals("Network.loadingFinished") || method.equals("Network.loadingFailed") || method.equals("Runtime.bindingCalled") || method.equals("Runtime.executionContextCreated")
                        || method.equals("Runtime.executionContextDestroyed") || method.equals("Runtime.executionContextsCleared")
                        || (diagnosticListener != null && method.equals("Runtime.exceptionThrown"))) {
                    if (queued.incrementAndGet() > 2048) { queued.decrementAndGet(); fail("事件队列繁忙，已释放连接"); return; }
                    dispatch(() -> { queued.decrementAndGet(); event(message); });
                }
            }, this::fail);
            cdp = client;
            if (closed) { client.close(); return; }
            if (NativeDevToolsBridge.degradeReason() == NativeDevToolsBridge.DegradeReason.UNVERIFIED_BUILD) {
                try {
                    AdBlockFrameFetch bridge = AdBlockFrameFetch.acquire();
                    synchronized (this) {
                        if (closed) { bridge.release(); return; }
                        browser = bridge;
                    }
                } catch (Exception ignored) { /* Retain the ordinary per-target Fetch path. */ }
            }
            CompletableFuture<JSONObject> pageEnabled = client.commandAsync("Page.enable", new JSONObject(), 5000, false);
            CompletableFuture<JSONObject> networkEnabled = client.commandAsync("Network.enable",
                    new JSONObject().put("maxTotalBufferSize", 1024 * 1024)
                            .put("maxResourceBufferSize", 256 * 1024).put("maxPostDataSize", 1), 5000, false);
            CompletableFuture<JSONObject> runtimeEnabled = client.commandAsync("Runtime.enable", new JSONObject(), 5000, false);
            CompletableFuture.allOf(pageEnabled, networkEnabled, runtimeEnabled).get(5, TimeUnit.SECONDS);
            if (closed) { client.close(); return; }
            CompletableFuture<JSONObject> anchorFuture = client.commandAsync("Page.addScriptToEvaluateOnNewDocument",
                    new JSONObject().put("source", anchorSource()).put("worldName", "ChromeAdblock-anchor")
                            .put("runImmediately", false), 5000, false);
            CompletableFuture<JSONObject> treeFuture = client.commandAsync("Page.getFrameTree", new JSONObject(), 5000, false);
            CompletableFuture.allOf(anchorFuture, treeFuture).get(5, TimeUnit.SECONDS);
            String anchorId = anchorFuture.get().optString("identifier", null);
            JSONObject tree = treeFuture.get().getJSONObject("frameTree");
            // Seed only before enabling Fetch. Later events always run on this session's queue.
            CompletableFuture<Void> seeded = new CompletableFuture<>();
            dispatch(() -> { rootFrames.tree(tree); syncPage(); seeded.complete(null); }); seeded.get(2, TimeUnit.SECONDS);
            FrameTarget root;
            synchronized (this) {
                if (closed) { client.close(); return; }
                root = new FrameTarget(client, rootFrames, anchorId);
                rootTarget = root;
            }
            CompletableFuture<?> cosmeticsReady = root.installStylesAsync();
            CompletableFuture<Void> registered = new CompletableFuture<>();
            dispatch(() -> {
                root.scripts.refreshForUrl(rootFrames.topUrl()).whenComplete((value, error) -> registered.complete(null));
            });
            try { registered.get(10, TimeUnit.SECONDS); }
            catch (TimeoutException ignored) { }
            if (closed) { client.close(); return; }
            CompletableFuture<Void> attached = new CompletableFuture<>();
            dispatch(() -> {
                syncNativeRoot();
                frameTargets = new AdBlockFrameTargets(new AdBlockFrameTargets.Transport() {
                    public CompletableFuture<?> command(String session, String method, Map<String, Object> params) {
                        return client.commandAsync(session, method, new JSONObject(params), 1500, false);
                    }
                    public void abort() { client.close("子框架状态异常，已重置连接"); }
                }, new AdBlockFrameTargets.Registrations() {
                    public CompletableFuture<?> prepare(String session, String parent, String frame) {
                        return prepare(session, parent, frame, "iframe", "");
                    }
                    public CompletableFuture<?> prepare(String session, String parent, String frame, String type, String url) {
                        try {
                            if (!"iframe".equals(type)) {
                                WorkerChild worker = new WorkerChild(session, url);
                                workers.put(session, worker);
                                return worker.prepare();
                            }
                            AdBlockFrames parentFrames = parent.isEmpty() ? rootFrames : children.containsKey(parent) ? children.get(parent).frames : null;
                            if (parentFrames == null || frame.isEmpty()) return AdBlockFrameTargets.failed(new IllegalStateException("iframe parent unavailable"));
                            Map<String, String> inherited = NativeDevToolsBridge.takeInherited(session);
                            FrameTarget child = new FrameTarget(session, parentFrames, frame, inherited);
                            children.put(session, child);
                            return child.prepareChild();
                        } catch (Exception error) { return AdBlockFrameTargets.failed(error); }
                    }
                    public CompletableFuture<?> remove(String session) {
                        WorkerChild worker = workers.get(session);
                        if (worker != null) return worker.close().whenCompleteAsync((v, e) -> workers.remove(session, worker), AdBlockSession.this::dispatch);
                        FrameTarget child = children.get(session);
                        if (child == null) return CompletableFuture.completedFuture(null);
                        return child.closeTarget(cdp).whenCompleteAsync((v, e) -> children.remove(session, child), AdBlockSession.this::dispatch);
                    }
                    public void detached(String session) {
                        client.sessionsDetached(Set.of(session));
                        WorkerChild worker = workers.remove(session);
                        if (worker != null) { worker.detached(); return; }
                        FrameTarget child = children.remove(session);
                        if (child != null) {
                            child.detached();
                        }
                    }
                }, loop, 2500);
                if (closed) { frameTargets.close().whenComplete((v, e) -> attached.complete(null)); return; }
                frameAttachEnabled = true;
                frameTargets.enable().whenComplete((v, e) -> attached.complete(null));
            });
            attached.get(5, TimeUnit.SECONDS);
            try { cosmeticsReady.get(10, TimeUnit.SECONDS); }
            catch (Exception error) { root.styles.unavailable(error); }
            if (closed || engine.get() == null) { close(); return; }
            AdBlockEngine initialEngine = engine.get();
            root.responseFetchArmed = initialEngine != null && initialEngine.hasResponseModifiers();
            client.command("Fetch.enable", fetchEnableParams(initialEngine));
            fetchEnabledAt = android.os.SystemClock.elapsedRealtime();
            synchronized (this) {
                if (!closed) ready = true;
            }
        } catch (Exception error) {
            startupServiceUnavailable = CdpErrors.isServiceUnavailable(error);
            fail("请求入口不可用：" + AdBlockService.message(error));
        }
    }
    private synchronized void fail(String reason) {
        if (closed) return;
        Runnable notify = ready ? disconnectListener : null;
        failure = reason;
        close();
        if (notify != null) notify.run();
    }
    private void dispatch(Runnable action) {
        try { loop.execute(action); } catch (RejectedExecutionException ignored) { }
    }
    private void event(JSONObject message) {
        if (closed && !"Target.attachedToTarget".equals(message.optString("method"))
                && !"Target.detachedFromTarget".equals(message.optString("method"))
                && !"Inspector.detached".equals(message.optString("method"))) return;
        try {
            JSONObject params = message.optJSONObject("params"); if (params == null) return;
            String method = message.optString("method");
            if (method.equals("Target.attachedToTarget")) {
                CdpTargets.Attachment child = CdpTargets.attached(message.optString("sessionId"), params);
                if (frameTargets != null && child != null) frameTargets.attached(child.session(), child.parent(),
                        child.type(), child.targetId(), child.url(), child.paused());
                return;
            }
            String removed = CdpTargets.detached(method, message.optString("sessionId"), params);
            if (!removed.isEmpty()) {
                if (frameTargets != null) frameTargets.detached(removed);
                return;
            }
            if (method.equals("Runtime.exceptionThrown")) {
                java.util.function.Consumer<String> diag = diagnosticListener;
                if (diag != null) {
                    JSONObject details = params.optJSONObject("exceptionDetails");
                    if (details != null) diag.accept(CdpErrors.formatJsException(message.optString("sessionId"), details));
                }
                return;
            }
            String session = message.optString("sessionId");
            FrameTarget target = session.isEmpty() ? rootTarget : children.get(session);
            WorkerChild worker = session.isEmpty() ? null : workers.get(session);
            if (!session.isEmpty() && (target == null || target.stopping) && (worker == null || worker.stopping)) {
                if (method.equals("Fetch.requestPaused")) {
                    boolean hasRespCode = params.has("responseStatusCode");
                    if (params.has("responseErrorReason") && !hasRespCode) {
                        release(session, "Fetch.failRequest",
                                new JSONObject().put("requestId", params.optString("requestId"))
                                        .put("errorReason", params.optString("responseErrorReason", "Failed")),
                                1500, false);
                    } else {
                        String cmd = hasRespCode ? "Fetch.continueResponse" : "Fetch.continueRequest";
                        release(session, cmd, AdBlockCosmetics.object("requestId", params.optString("requestId")), 1500, false);
                    }
                }
                return;
            }
            AdBlockFrames context = target != null ? target.frames : rootFrames;
            if (!method.equals("Fetch.requestPaused")) {
                if (worker != null) return;
                if (target != null) {
                    target.handleNonFetchEvent(method, params);
                } else {
                    rootFrames.event(method, params);
                    syncPage();
                }
                if (session.isEmpty() && !earlyResources.isEmpty()
                        && (method.equals("Page.frameNavigated") || method.equals("Network.requestWillBeSent")
                        || (method.equals("Network.loadingFailed") && "Document".equals(params.optString("type"))))) {
                    resumeEarlyResources();
                }
                if ((method.startsWith("Page.frame") || method.equals("Page.navigatedWithinDocument")))
                    for (FrameTarget nested : children.values()) if (nested != target && !nested.stopping) nested.styles.tick();
                return;
            }
            String id = params.getString("requestId");
            String networkId = params.optString("networkId");
            // Response-stage pause: handle network failures cleanly and apply recorded response modifiers.
            if (params.has("responseStatusCode") || params.has("responseErrorReason")) {
                AdBlockDecision saved = networkId.isEmpty() ? null : responseModifiers.remove(session + ":" + networkId);
                if (params.has("responseErrorReason") && !params.has("responseStatusCode")) {
                    release(session, "Fetch.failRequest",
                            new JSONObject().put("requestId", id)
                                    .put("errorReason", params.optString("responseErrorReason", "Failed")),
                            1500, false);
                } else {
                    AdBlockRequestAction mod = null;
                    if (saved != null) {
                        try {
                            mod = AdBlockRequestAction.responseModify(id, params.optInt("responseStatusCode", 200),
                                    params.optString("responseStatusText", ""), params.optJSONArray("responseHeaders"),
                                    saved);
                        } catch (Exception ignored) { /* Nothing was sent; continue unmodified. */ }
                    }
                    if (mod == null) release(session, "Fetch.continueResponse", AdBlockCosmetics.object("requestId", id), 3000, false);
                    else release(session, mod.method, mod.params, 3000, true);
                }
                return;
            }
            observedRequests++;
            JSONObject rawRequest = params.optJSONObject("request");
            String rawUrl = rawRequest == null ? "" : rawRequest.optString("url");
            if (!(rawUrl.startsWith("http://") || rawUrl.startsWith("https://")
                    || rawUrl.startsWith("ws://") || rawUrl.startsWith("wss://"))) {
                release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
                return;
            }
            if (browser != null && target != null && !target.isRoot()
                    && browser.owns(params.optString("frameId"), target.route)
                    && AdBlockFrameFetch.covers(params.optString("resourceType"))) {
                // The browser interceptor handles this frame exactly once.
                release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
                return;
            }
            RequestKey key = new RequestKey(session, id, false);
            if (pending.containsKey(key) || earlyResources.containsKey(key)) return;
            // Per-session concurrency cap fails open locally without breaking sibling tabs or the shared isolate.
            if (pending.size() + earlyResources.size() + waitingForTree >= 64) {
                failOpenRequests++;
                release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
                return;
            }
            JSONObject details;
            if (worker != null) {
                JSONObject reqObj = params.getJSONObject("request");
                String topUrl = rootFrames.topUrl();
                String workerOrigin = !worker.url.isEmpty() ? worker.url : topUrl;
                details = new JSONObject().put("url", reqObj.getString("url"))
                        .put("method", reqObj.optString("method", "GET"))
                        .put("originURL", workerOrigin)
                        .put("topURL", topUrl)
                        .put("type", AdBlockFrames.subresourceType(params.optString("resourceType"), "other"));
            } else {
                details = context.request(params);
            }
            details.put("range", AdBlockRequestAction.responseControl(params.getJSONObject("request"), "Range"))
                    .put("ifRange", AdBlockRequestAction.responseControl(params.getJSONObject("request"), "If-Range"));
            String frameId = params.optString("frameId");
            boolean document = "Document".equals(params.optString("resourceType"));
            String origin = AdBlockRequestAction.requestOrigin(params.getJSONObject("request"));
            if (!document && session.isEmpty() && context.awaitingRootCommit(frameId, networkId)) {
                // Keep only the normal matching inputs. Never retain raw CDP headers or bodies.
                ScheduledFuture<?> timeout = loop.schedule(() -> {
                    if (earlyResources.remove(key) == null || closed) return;
                    failOpenRequests++;
                    release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
                }, 150, TimeUnit.MILLISECONDS);
                earlyResources.put(key, new EarlyResource(frameId, networkId, details, origin, timeout));
                return;
            }
            match(key, context, networkId, frameId, document, details, origin);
        } catch (Exception error) {
            fail("请求上下文异常，已关闭拦截连接");
        }
    }

    private void resumeEarlyResources() throws Exception {
        var iterator = earlyResources.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            EarlyResource resource = entry.getValue();
            String url = rootFrames.committedRootUrl(resource.frameId(), resource.networkId());
            if (url.isEmpty()) continue;
            RequestKey key = entry.getKey();
            iterator.remove();
            resource.timeout().cancel(false);
            JSONObject details = resource.details().put("originURL", url).put("topURL", url);
            match(key, rootFrames, resource.networkId(), resource.frameId(), false, details, resource.origin());
        }
    }

    private void match(RequestKey key, AdBlockFrames context, String networkId, String frameId,
                       boolean document, JSONObject details, String origin) {
        try {
            long logId = log.begin(tabId, details.optString("url"), details.optString("originURL"),
                    details.optString("topURL"), details.optString("type"));
            Pending item = new Pending(key, context, key.id(), networkId, frameId, document, logId,
                    details, origin, rootFrames.documentId());
            pending.put(key, item);
            AdBlockEngine selected = engine.get();
            item.timeout = loop.schedule(() -> {
                if (selected != null && selected == engine.get()) selected.recordTimeout();
                decide(item, AdBlockDecision.allow("match-timeout"));
            }, 1200, TimeUnit.MILLISECONDS);
            JSONObject config = configuration.get();
            if (config == null || !config.optBoolean("enabled")) { decide(item, AdBlockDecision.allow("disabled")); return; }
            String top = details.optString("topURL");
            String host = RemoteUrls.site(details.optString("topURL"));
            if (isSiteDisabled(config, host)) { decide(item, AdBlockDecision.allow("site-exception")); return; }
            if ("main_frame".equals(details.optString("type"))) {
                String reqUrl = details.optString("url");
                String reqMethod = details.optString("method", "GET");
                String cleaned = consumeBypassParam(reqUrl, host, reqMethod);
                if (cleaned != null) {
                    strictBypass.put(host.toLowerCase(Locale.ROOT), System.currentTimeMillis() + 600_000L);
                    decide(item, AdBlockDecision.from(new JSONObject().put("action", "rewrite").put("reason", "strict-bypass").put("rewriteURL", cleaned)));
                    return;
                }
                Long expiry = strictBypass.get(host.toLowerCase(Locale.ROOT));
                if (expiry != null && expiry > System.currentTimeMillis()) {
                    decide(item, AdBlockDecision.allow("strict-bypass"));
                    return;
                }
            }
            if (selected == null || selected.failed) { decide(item, AdBlockDecision.allow("not-ready")); return; }
            selected.match(details, item.logId != 0).whenComplete((decision, error) -> dispatch(() -> {
                // Configuration changes invalidate in-flight decisions, even if the engine is unchanged.
                if (selected != engine.get() || config != configuration.get()) decide(item, AdBlockDecision.allow("configuration-changed"));
                else decide(item, error == null ? AdBlockDecision.from(decision) : AdBlockDecision.allow("match-failed"));
            }));
        } catch (Exception error) {
            // A malformed pause still must be released. Detach is the bounded fallback.
            fail("请求上下文异常，已关闭拦截连接");
        }
    }
    private void decide(Pending item, AdBlockDecision decision) {
        if (closed || item.decided || pending.get(item.key) != item) return;
        boolean mainFrame = "main_frame".equals(item.request.optString("type"));
        if (!item.document.equals(rootFrames.documentId()) || (!mainFrame && item.context.topUrl().isEmpty())) decision = AdBlockDecision.allow("document-changed");
        item.decided = true; item.timeout.cancel(false); item.decision = decision;
        if (Set.of("match-timeout", "match-failed", "not-ready").contains(decision.reason())) failOpenRequests++;
        try {
            AdBlockRequestAction action = mainFrame && decision.action() == AdBlockDecision.Action.BLOCK
                    ? AdBlockRequestAction.strictBlock(item.id, item.request.optString("url"),
                            appendBypassParam(item.request.optString("url"), RemoteUrls.site(item.request.optString("url"))), decision)
                    : AdBlockRequestAction.create(item.id, item.request, decision, item.origin);
            item.decision = action.decision;
            AdBlockDecision.Response respMods = decision.response();
            boolean isDocument = mainFrame || "sub_frame".equals(item.request.optString("type"));
            if (isDocument && respMods != null && !item.networkId.isEmpty() && !"blocked".equals(action.outcome) && !"substituted".equals(action.outcome)) {
                while (responseModifiers.size() >= 256) responseModifiers.remove(responseModifiers.keySet().iterator().next());
                responseModifiers.put(item.key.session() + ":" + item.networkId, decision);
            }
            Runnable sendAction = () -> {
                // Scriptlet registration can outlive the paused request.
                if (closed || pending.get(item.key) != item) return;
                ScriptDevTools transport = item.key.browser() ? browser.client : cdp;
                transport.commandAsync(item.key.browser() ? "" : item.key.session(), action.method, action.params, 3000, item.key.browser())
                        .whenComplete((response, error) -> dispatch(() -> {
                    if (!pending.remove(item.key, item)) return;
                    String outcome = error == null ? action.outcome : "failed";
                    if (error == null) confirmedRequests++;
                    counts.completed(outcome);
                    AdBlockLogDetails.complete(log, item.logId, action.decision, outcome);
                    if ("blocked".equals(outcome)) {
                        pageLog.blocked(item.document, item.request.optString("url"), item.request.optString("type"),
                                AdBlockLogDetails.primaryRule(action.decision),
                                AdBlockLogDetails.primarySource(action.decision),
                                AdBlockLogDetails.blockedDetails(action.decision));
                    }
                    if (error != null && item.key.browser()) {
                        if (!CdpErrors.isStaleRequest(error)) browser.allow(item.id);
                    } else if (error != null) releaseFailed(item.key.session(), action.method, error);
                }));
            };
            AdBlockEngine selectedEngine = engine.get();
            FrameTarget root = rootTarget;
            if ((isDocument || item.isDocumentResource) && action.decision.action() != AdBlockDecision.Action.BLOCK
                    && root != null && selectedEngine != null) {
                String reqUrl = item.request.optString("url");
                String reqHost = RemoteUrls.site(reqUrl);
                FrameTarget rawLocal = item.key.session().isEmpty() ? root : children.get(item.key.session());
                FrameTarget local = rawLocal != null ? rawLocal : root;
                if (!reqHost.isEmpty()) {
                    boolean needPrep = mainFrame
                            ? !local.scripts.matchesHost(reqHost)
                            : needsSubframePrep(root, local, item.frameId, reqHost);
                    if (needPrep) {
                        java.util.concurrent.atomic.AtomicBoolean sent = new java.util.concurrent.atomic.AtomicBoolean();
                        Runnable dispatchOnce = () -> { if (sent.compareAndSet(false, true)) dispatch(sendAction); };
                        ScheduledFuture<?> guard = loop.schedule(dispatchOnce, 400, TimeUnit.MILLISECONDS);
                        CompletableFuture<Void> registration = mainFrame
                                ? root.scripts.refreshForUrl(reqUrl, local == root ? dispatchOnce : null)
                                : prepareSubframeScriptlets(root, local, item.frameId, reqUrl, reqHost);
                        registration.whenComplete((v, e) -> {
                            guard.cancel(false);
                            dispatchOnce.run();
                        });
                        return;
                    }
                }
            }
            sendAction.run();
        } catch (Exception error) { fail("请求动作失败：" + AdBlockService.message(error)); }
    }

    private boolean needsSubframePrep(FrameTarget root, FrameTarget local, String frameId, String reqHost) {
        if (!root.scripts.hasFrameHost(reqHost) || !local.scripts.hasFrameHost(reqHost)) return true;
        if (!frameId.isEmpty()) {
            for (FrameTarget child : children.values()) {
                if (!child.stopping && !child.gone && frameId.equals(child.frames.attachedRoot())
                        && !child.scripts.hasFrameHost(reqHost)) {
                    return true;
                }
            }
        }
        return false;
    }

    private CompletableFuture<Void> prepareSubframeScriptlets(FrameTarget root, FrameTarget local,
                                                            String frameId, String reqUrl, String reqHost) {
        return root.scripts.prepareFrame(reqUrl).thenComposeAsync(ignored -> {
            if (closed || root != rootTarget) return CompletableFuture.completedFuture(null);
            List<CompletableFuture<?>> pendingTargets = new ArrayList<>();
            List<FrameTarget> targets = new ArrayList<>();
            if (local != root && !local.stopping && !local.gone) targets.add(local);
            for (FrameTarget child : children.values()) {
                if (!child.stopping && !child.gone && child != local
                        && (frameId.isEmpty() || frameId.equals(child.frames.attachedRoot()))) {
                    targets.add(child);
                }
            }
            for (FrameTarget target : targets) {
                if (target.scripts.hasFrameHost(reqHost)) continue;
                pendingTargets.add(target.scripts.prepareFrameFrom(root.scripts, reqUrl, reqHost));
            }
            return pendingTargets.isEmpty()
                    ? CompletableFuture.completedFuture(null)
                    : CompletableFuture.allOf(pendingTargets.toArray(new CompletableFuture<?>[0]));
        }, AdBlockSession.this::dispatch);
    }
    private JSONObject cachedDisabledConfig;
    private Set<String> cachedDisabledSites = Set.of();

    private boolean isSiteDisabled(JSONObject settings, String host) {
        if (settings == null || host == null || host.isEmpty()) return false;
        if (settings != cachedDisabledConfig) {
            JSONArray sites = settings.optJSONArray("disabledSites");
            if (sites == null || sites.length() == 0) {
                cachedDisabledSites = Set.of();
            } else {
                Set<String> set = new HashSet<>(sites.length() * 2);
                for (int i = 0; i < sites.length(); i++) {
                    String s = sites.optString(i);
                    if (!s.isEmpty()) set.add(s.toLowerCase(Locale.ROOT));
                }
                cachedDisabledSites = set;
            }
            cachedDisabledConfig = settings;
        }
        return cachedDisabledSites.contains(host.toLowerCase(Locale.ROOT));
    }

    private void release(String session, String method, JSONObject params, int timeoutMs, boolean modified) {
        cdp.commandAsync(session, method, params, timeoutMs, false).whenComplete((response, error) -> {
            if (error == null) return;
            dispatch(() -> {
                if (closed || CdpErrors.isStaleRequest(error)) return;
                // A timeout is not a rejection: Chrome may already have continued this response.
                if (modified && CdpErrors.unwrap(error) instanceof CdpErrors.ProtocolException pe && pe.code == -32602
                        && !cdp.isClosed() && (session.isEmpty() || children.containsKey(session) || workers.containsKey(session))) {
                    release(session, method, AdBlockCosmetics.object("requestId", params.optString("requestId")), timeoutMs, false);
                } else releaseFailed(session, method, error);
            });
        });
    }
    private void releaseFailed(String session, String method, Throwable error) {
        if (closed || CdpErrors.isStaleRequest(error)) return;
        if (!session.isEmpty() && frameTargets != null && !cdp.isClosed()) frameTargets.retire(session);
        else fail(method + " 未获确认：" + AdBlockService.message(error));
    }
    private void syncPage() {
        if (!closed) pageLog.navigate(rootFrames.documentId(), rootFrames.topUrl());
    }
    static JSONObject allow(String reason) {
        try { return new JSONObject().put("action", "allow").put("reason", reason); }
        catch (Exception impossible) { throw new AssertionError(impossible); }
    }
    void tick() { dispatch(() -> {
        if (closed) return;
        FrameTarget root = rootTarget;
        if (root != null) {
            root.tickTarget();
            JSONObject settings = configuration.get();
            AdBlockEngine currentEngine = engine.get();
            boolean needResp = currentEngine != null && currentEngine.hasResponseModifiers();
            ScriptDevTools client = cdp;
            if (client != null && !client.isClosed() && ready) {
                root.syncResponseFetch(client, currentEngine, needResp);
                for (FrameTarget child : children.values()) child.syncResponseFetch(client, currentEngine, needResp);
            }
            boolean required = settings != null && settings.optBoolean("enabled") && currentEngine != null;
            if (frameTargets != null && frameAttachEnabled != required) {
                frameAttachEnabled = required;
                if (required) frameTargets.enable(); else frameTargets.disable();
            }
        }
        boolean scriptFailure = false;
        StringBuilder styleStatus = new StringBuilder();
        for (FrameTarget child : new ArrayList<>(children.values())) if (!child.stopping) {
            child.tickTarget();
            scriptFailure |= child.scriptFailed();
            styleStatus.append("\n框架 ").append(child.frames.root()).append("：").append(child.styles.status);
        }
        childScriptletFailure = scriptFailure; childStyleStatus = styleStatus.toString();
    }); }
    boolean scriptletsReady() { FrameTarget root = rootTarget; return root != null && root.scripts.ready; }
    String scriptletStatus() {
        FrameTarget root = rootTarget;
        AdBlockFrameTargets targets = frameTargets;
        return (root == null ? "尚未注册" : root.scripts.status) + (targets == null ? "" :
                "；跨进程框架 " + targets.connected + " · 等待 " + targets.waiting + " · 异常 " + targets.failures);
    }
    boolean scriptletsFailed() {
        FrameTarget root = rootTarget;
        return root != null && root.scriptFailed()
                || childScriptletFailure || frameTargets != null && frameTargets.failures > 0;
    }
    String cosmeticStatus() {
        FrameTarget root = rootTarget;
        return (root == null ? "元素隐藏尚未连接" : root.styles.status)
                + (frameTargets == null ? "" : "；跨进程框架 " + frameTargets.connected + " · 异常 " + frameTargets.failures) + childStyleStatus;
    }
    String diagnosticSummary() {
        String bridge = (NativeDevToolsBridge.isActive() ? "原生已激活" : "降级/未激活") + "(" + NativeDevToolsBridge.status() + ")";
        return "桥接=" + bridge + "；子框架=" + children.size() + "；请求=" + observedRequests + "/" + confirmedRequests
                + "；" + scriptletStatus() + "；" + cosmeticStatus();
    }
    public CompletableFuture<JSONObject> picker(String action, String selector, java.util.function.Consumer<JSONObject> listener) {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        if (closed) { result.completeExceptionally(new IllegalStateException("广告连接已关闭")); return result; }
        dispatch(() -> {
            FrameTarget root = rootTarget;
            if (closed || root == null) { result.completeExceptionally(new IllegalStateException("元素隐藏入口尚未就绪")); return; }
            root.styles.picker(action, selector, listener).whenComplete((value, error) -> {
                if (error == null) result.complete(value); else result.completeExceptionally(error);
            });
        });
        return result;
    }
    public void cancelPicker() {
        FrameTarget root = rootTarget;
        if (root != null) root.styles.revokePicker();
        dispatch(() -> { FrameTarget current = rootTarget; if (current != null) current.styles.cancelPicker(); });
    }
    boolean terminated() { return loop.isTerminated(); }
    void awaitClosed() {
        if (!awaitClosed(TimeUnit.SECONDS.toNanos(5))) android.util.Log.w("Chromix", "Adblock session still closing");
    }
    boolean awaitClosed(long remainingNanos) {
        try {
            return loop.awaitTermination(remainingNanos, TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
    @Override public synchronized void close() {
        if (closed) return;
        closed = true; ready = false;
        disconnectListener = null;
        NativeDevToolsBridge.removeRoot(inheritSecret);
        FrameTarget root = rootTarget;
        if (root != null) root.styles.revokePicker();
        ScriptDevTools client = cdp;
        dispatch(() -> {
            CompletableFuture<?> frameCleanup = frameTargets == null ? CompletableFuture.completedFuture(null) : frameTargets.close();
            for (Pending item : pending.values()) {
                if (item.key.browser() && !item.decided) browser.allow(item.id);
                if (item.timeout != null) item.timeout.cancel(false);
                AdBlockLogDetails.complete(log, item.logId, item.decision, "unknown");
            }
            pending.clear();
            for (EarlyResource resource : earlyResources.values()) resource.timeout().cancel(false);
            earlyResources.clear();
            CompletableFuture<?> rootCleanup = root == null ? CompletableFuture.completedFuture(null) : root.closeTarget(client);
            CompletableFuture.allOf(rootCleanup, frameCleanup).whenComplete((value, error) -> {
                if (browser != null) browser.release();
                if (client != null && !client.isClosed()) {
                    if (error != null && failure == null) failure = "页面清理未全部确认，请刷新网页";
                    client.close();
                }
                loop.shutdown();
            });
        });
    }
}
