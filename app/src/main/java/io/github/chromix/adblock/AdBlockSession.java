// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpTargets;

import io.github.chromix.core.RemoteUrls;
import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import io.github.chromix.adblock.AdBlockFiltering.EarlyResource;

import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.CdpClient;
import io.github.chromix.core.CdpPrerender;
import io.github.chromix.core.CdpFrame;
import io.github.chromix.core.CdpScriptRegistry;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One page connection, independently owned from userscripts and Cookie requests. */
public final class AdBlockSession implements AutoCloseable {
    final ScheduledExecutorService loop = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = ReloadWorkers.thread(task, "Adblock-page"); thread.setDaemon(true); return thread;
    });
    final AdBlockFrames rootFrames = new AdBlockFrames();
    private final AdBlockFiltering filtering = new AdBlockFiltering(this);
    final Supplier<AdBlockEngine> engine;
    final Supplier<JSONObject> configuration;
    final ModuleLog log;
    final AdBlockPageLog pageLog;
    final AdBlockCounts.Tab counts;
    private final AdBlockCosmetics.RuleSaver saver;
    // The native implementation is compiled only into opt-in Debug builds.
    volatile FrameTarget rootTarget;
    private final String inheritSecret = UUID.randomUUID().toString().replace("-", "");
    final Map<String, FrameTarget> children = new HashMap<>();
    private final Map<String, WorkerChild> workers = new HashMap<>();
    private volatile AdBlockFrameTargets frameTargets;
    private volatile boolean childScriptletFailure;
    private volatile String childStyleStatus = "";
    private boolean frameAttachEnabled;
    volatile long observedRequests, confirmedRequests, failOpenRequests;
    final int tabId;
    String initialUrl;
    private volatile AdBlockScriptlets.Popup popup;

    public String popupScript(String url) {
        var current = popup;
        return closed || !ready || current == null ? null : current.forTarget(url, engine.get(), configuration.get());
    }

    private void preparePopup() {
        FrameTarget root = rootTarget;
        popup = closed || root == null ? null : root.scripts.popup(rootFrames.topUrl());
    }

    public volatile boolean ready, closed;
    volatile long fetchEnabledAt;
    boolean startupServiceUnavailable;
    volatile String failure;
    long generation;
    private volatile String stage = "open";
    private String failureEvidence;
    private long allowTrace;
    private long responseTrace;

    String failureFields() {
        return (failureEvidence == null ? "stage=" + stage + " cause=unknown" : failureEvidence)
                + " ready=" + (fetchEnabledAt > 0)
                + " count=" + failOpenRequests;
    }

    void failOpen(String reason) {
        failOpen(reason, "");
    }

    void failOpen(String reason, String extra) {
        failOpenRequests++;
        if (generation == 0) return;
        if (allowTrace == 0) allowTrace = log.nextTrace();
        String suffix = extra == null || extra.isEmpty() ? "" : " " + extra;
        log.trace(ModuleLog.Source.ADBLOCK, ModuleLog.Level.WARN, "AD-ALLOW", allowTrace, tabId,
                "请求过滤降级", "已放行", "generation=" + generation + " reason=" + reason
                        + " action=allow count=" + failOpenRequests + suffix);
    }

    volatile CdpClient cdp;
    private final java.util.concurrent.atomic.AtomicInteger queued = new java.util.concurrent.atomic.AtomicInteger();
    volatile AdBlockBrowser browser;
    // Called on a setup thread. No request matching or CDP command waits on the reader.
    AdBlockSession(int tabId, Supplier<AdBlockEngine> engine, Supplier<JSONObject> configuration,
                   ModuleLog log, AdBlockCounts.Tab counts, AdBlockPageLog pageLog, AdBlockCosmetics.RuleSaver saver) {
        this.counts = counts; this.pageLog = pageLog;
        this.tabId = tabId; this.engine = engine; this.configuration = configuration; this.log = log; this.saver = saver;
    }
    public boolean reloadPage() {
        CdpClient client = cdp;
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

    private NativeDevToolsBridge.ScriptSpec anchorSpec() {
        return new NativeDevToolsBridge.ScriptSpec("__anchor__", anchorSource(), "ChromeAdblock-anchor");
    }

    private void syncNativeRoot() {
        if (closed) return;
        JSONObject settings = configuration.get();
        if (settings == null || !settings.optBoolean("enabled") || engine.get() == null) {
            try { NativeDevToolsBridge.removeRoot(inheritSecret); }
        catch (RuntimeException | LinkageError error) { failure = "页面清理未全部确认，请刷新网页"; }
            return;
        }
        List<NativeDevToolsBridge.ScriptSpec> specs = new ArrayList<>();
        specs.add(anchorSpec());
        FrameTarget root = rootTarget;
        if (root != null) {
            List<NativeDevToolsBridge.ScriptSpec> current = root.scripts.currentSpecs();
            specs.addAll(current);
        }
        synchronized (this) {
            if (!closed) NativeDevToolsBridge.updateRoot(inheritSecret, specs, inheritanceFlags(
                    specs.size() > 1, !(io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.degraded())));
        }
    }

    static int inheritanceFlags(boolean hasScriptlets, boolean allowRestore) {
        int flags = NativeDevToolsBridge.FLAG_ENABLE_FETCH | NativeDevToolsBridge.FLAG_ATTACH_WORKERS;
        return hasScriptlets && allowRestore ? flags | NativeDevToolsBridge.FLAG_PAGE_RESTORE : flags;
    }

    /** Unified lifecycle for both the main document target (session="") and OOPIF child targets. */
    final class FrameTarget {
        final String session;
        final AdBlockFrames frames;
        final AdBlockScriptlets scripts;
        final AdBlockCosmetics styles;
        final boolean nativelyInherited, nativeFetchEnabled, adoptedScripts;
        volatile String anchorRegistration;
        boolean stopping, gone, treeReady;
        final ResponseFetch responseFetch = new ResponseFetch();
        final java.util.function.BiConsumer<AdBlockBrowser.Connection, JSONObject> route = this::browserRequest;

        // Browser Fetch may beat this session's initial frame tree. Queue only matching
        // inputs, never complete CDP requests, until that first document is known.
        final Map<RequestKey, EarlyResource> initial = new HashMap<>();

        void drainInitial(boolean attached) {
            for (var entry : initial.entrySet()) {
                RequestKey key = entry.getKey();
                EarlyResource resource = entry.getValue();
                resource.timeout().cancel(false);
                filtering.waitingForTree--;
                String origin = frames.documentUrl(resource.frameId());
                if (!attached || closed || origin.isEmpty() || frames.topUrl().isEmpty()) {
                    key.browser().allow(key.id());
                    continue;
                }
                JSONObject details = resource.details();
                try {
                    details.put("originURL", origin).put("topURL", frames.topUrl());
                    filtering.match(key, frames, resource.networkId(), resource.frameId(), false, details, resource.origin());
                } catch (Exception error) { key.browser().allow(key.id()); }
            }
            initial.clear();
        }

        void browserRequest(AdBlockBrowser.Connection bridge, JSONObject params) {
            String id = params.optString("requestId");
            if (queued.incrementAndGet() > 2048) {
                queued.decrementAndGet();
                bridge.allow(id);
                return;
            }
            try {
                loop.execute(() -> {
                    queued.decrementAndGet();
                    RequestKey key = new RequestKey(session, id, bridge);
                    if (initial.containsKey(key) || filtering.contains(key)) return;
                    if (closed || stopping || children.get(session) != this
                            || bridge.isClosed() || !browser.owns(frames.attachedRoot(), route)
                            || filtering.full()) {
                        bridge.allow(id);
                        return;
                    }
                    try {
                        JSONObject details = frames.request(params);
                        JSONObject request = params.getJSONObject("request");
                        details.put("range", AdBlockRequestAction.responseControl(request, "Range"))
                                .put("ifRange", AdBlockRequestAction.responseControl(request, "If-Range"));
                        observedRequests++;
                        String networkId = params.optString("networkId");
                        String origin = AdBlockRequestAction.requestOrigin(request);
                        if (frames.root().isEmpty() && !treeReady) {
                            ScheduledFuture<?> timeout = loop.schedule(() -> {
                                if (initial.remove(key) != null) {
                                    filtering.waitingForTree--;
                                    bridge.allow(id);
                                }
                            }, 150, TimeUnit.MILLISECONDS);
                            initial.put(key, new EarlyResource(frames.attachedRoot(), networkId, details, origin, timeout));
                            filtering.waitingForTree++;
                        } else if (details.optString("originURL").isEmpty()) bridge.allow(id);
                        else filtering.match(key, frames, networkId, frames.attachedRoot(), false, details, origin);
                    } catch (Exception error) { bridge.allow(id); }
                });
            } catch (RejectedExecutionException ignored) { queued.decrementAndGet(); bridge.allow(id); }
        }
        CompletableFuture<?> preparing = CompletableFuture.completedFuture(null);

        FrameTarget(CdpClient client, AdBlockFrames frames, String anchorId) throws Exception {
            this.session = previewSession;
            this.frames = frames;
            this.scripts = new AdBlockScriptlets(client, engine, configuration, AdBlockSession.this::dispatch,
                    session, session.isEmpty() ? () -> { syncNativeRoot(); preparePopup(); } : null);
            this.styles = new AdBlockCosmetics(client, frames, engine, configuration,
                    AdBlockSession.this::dispatch, saver, session);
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

        boolean isRoot() { return session.equals(previewSession); }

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
            if (browser != null && browser.fallback) browser.routes.put(frames.attachedRoot(), route);
            // Child requests can start before Page.enable or the frame tree replies.
            AdBlockEngine eng = engine.get();
            boolean initial = eng != null && eng.hasResponseModifiers();
            CompletableFuture<?> fetch = nativeFetchEnabled && !initial
                    ? CompletableFuture.completedFuture(null)
                    : step("Fetch.enable", fetchEnableParams(eng));
            if (io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active()) {
                traceFrame("attach_" + (nativeFetchEnabled ? "native" : "java") + (initial ? "_response" : ""));
            }
            CompletableFuture<?> confirmed = fetch.thenRunAsync(() -> responseFetch.initialized(initial), loop);
            // Pipeline in FIFO order: Page.enable precedes Page.getFrameTree so no navigation event is missed,
            // and Page.getFrameTree precedes Runtime.enable so V8 context enumeration cannot stall early resources.
            CompletableFuture<?> page = step("Page.enable", new JSONObject());
            CompletableFuture<?> net = step("Network.enable", AdBlockCosmetics.object("maxTotalBufferSize", 1048576,
                    "maxResourceBufferSize", 262144, "maxPostDataSize", 1));
            CompletableFuture<?> tree = step("Page.getFrameTree", new JSONObject());
            CompletableFuture<?> rt = step("Runtime.enable", new JSONObject());
            FrameTarget root = rootTarget;
            CompletableFuture<?> syncInherited = adoptedScripts && root != null
                    ? scripts.syncMissingFramesFrom(root.scripts)
                    : CompletableFuture.completedFuture(null);
            preparing = tree
                    .thenComposeAsync(v -> {
                        if (stopping || closed) return AdBlockFrameTargets.failed(new CancellationException());
                        frames.tree(((JSONObject) v).optJSONObject("frameTree"));
                        treeReady = true;
                        if (io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active()) traceFrame("tree");
                        try { filtering.resumeEarlyResources("tree"); }
                        catch (Exception error) { return AdBlockFrameTargets.failed(error); }
                        drainInitial(true);
                        CompletableFuture<?> regScripts;
                        if (adoptedScripts) {
                            regScripts = CompletableFuture.completedFuture(null);
                        } else {
                            String childUrl = frames.documentUrl(frames.root());
                            if (childUrl.isEmpty()) childUrl = frames.topUrl();
                            regScripts = scripts.refreshForUrl(childUrl);
                        }
                        return CompletableFuture.allOf(confirmed, page, net, rt, regScripts, installStylesAsync(), syncInherited);
                    }, AdBlockSession.this::dispatch);
            return preparing;
        }

        private void traceFrame(String event) {
            DebugFilterRules.frame(session, event, !frames.root().isEmpty(), !frames.topUrl().isEmpty(), treeReady);
        }

        void handleNonFetchEvent(String method, JSONObject params) throws Exception {
            frames.event(method, params);
            if (method.equals("Page.frameDetached") && !"swap".equals(params.optString("reason"))) {
                for (FrameTarget child : children.values()) child.frames.parentRemoved(frames, params.optString("frameId"));
            }
            if (io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active() && !isRoot()
                    && method.equals("Page.frameNavigated")) traceFrame("navigated");
            if (isRoot()) {
                syncPage();
                if (method.equals("Page.frameNavigated") && !params.getJSONObject("frame").has("parentId")) preparePopup();
            }
            scripts.event(method, params);
            try { styles.event(method, params); }
            catch (Exception error) { styles.unavailable(error); }
        }

        void syncResponseFetch(CdpClient client, AdBlockEngine currentEngine, boolean needResp) {
            if (closed || stopping || gone || !responseFetch.start(needResp, System.nanoTime())) return;
            client.commandAsync(session, "Fetch.enable", fetchEnableParams(currentEngine), 1500, false)
                    .whenComplete((ignored, error) -> dispatch(() -> {
                        if (closed || stopping || gone || client != cdp
                                || (isRoot() ? rootTarget : children.get(session)) != this) return;
                        if (responseFetch.finish(error == null, System.nanoTime()) && generation != 0) {
                            if (responseTrace == 0) responseTrace = log.nextTrace();
                            log.trace(ModuleLog.Source.ADBLOCK, ModuleLog.Level.WARN, "AD-RESPONSE", responseTrace,
                                    tabId, "响应过滤配置同步失败", "已暂停重试", "generation=" + generation
                                            + " method=Fetch.enable " + CdpErrors.fields(error));
                        }
                        AdBlockEngine latest = engine.get();
                        syncResponseFetch(client, latest, latest != null && latest.hasResponseModifiers());
                    }));
        }

        void tickTarget() {
            scripts.tick();
            styles.tick();
        }

        boolean scriptFailed() {
            return (!scripts.failure.isEmpty() || scripts.errors > 0);
        }

        CompletableFuture<?> closeTarget(CdpClient client) {
            if (browser != null && !isRoot()) browser.routes.remove(frames.attachedRoot(), route);
            drainInitial(false);
            stopping = true;
            frames.endAttachment();
            filtering.forgetRequests(session);
            boolean activeClient = !gone && client != null && !client.isClosed();
            String anchorId = anchorRegistration;
            anchorRegistration = null;
            CompletableFuture<?> release = !activeClient ? CompletableFuture.completedFuture(null)
                    : client.commandAsync(session, "Fetch.disable", new JSONObject(), 1500, false)
                            .handle((v, e) -> {
                                if (e == null || (!isRoot() && CdpErrors.isAlreadyRemoved(e))) return null;
                                throw e instanceof CompletionException ce ? ce : new CompletionException(e);
                            });
            CompletableFuture<?> removeAnchor = !activeClient || anchorId == null || anchorId.isEmpty()
                    ? CompletableFuture.completedFuture(null)
                    : client.scripts(session).removeAsync(anchorId, 1500, false)
                            .handle((v, e) -> {
                                if (e == null || (!isRoot() && CdpErrors.isAlreadyRemoved(e))) return null;
                                throw e instanceof CompletionException ce ? ce : new CompletionException(e);
                            });
            return CompletableFuture.allOf(release, removeAnchor, scripts.close(), styles.close(),
                    preparing.handle((v, e) -> null));
        }

        void detached() {
            if (browser != null) browser.routes.remove(frames.attachedRoot(), route);
            drainInitial(false);
            stopping = gone = true;
            frames.endAttachment();
            filtering.forgetRequests(session);
            scripts.detached();
            styles.detached();
        }
    }

    final class WorkerChild {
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
            stopping = true; filtering.forgetRequests(session);
            CompletableFuture<?> release = gone ? CompletableFuture.completedFuture(null)
                    : cdp.commandAsync(session, "Fetch.disable", new JSONObject(), 1500, false).handle((v, e) -> null);
            return CompletableFuture.allOf(release, preparing.handle((v, e) -> null));
        }
        void detached() { stopping = gone = true; filtering.forgetRequests(session); }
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

    public CompletableFuture<Boolean> prepareReload(String url) {
        return CompletableFuture.supplyAsync(() -> rootTarget, loop).thenComposeAsync(root -> {
            if (!ready || closed || root == null) return CompletableFuture.completedFuture(false);
            return root.scripts.refreshForUrl(url).thenApplyAsync(ignored ->
                    !closed && ready && root == rootTarget && root.scripts.matchesHost(RemoteUrls.site(url)), loop);
        }, loop);
    }

    public CdpClient reloadClient() { return ready && !closed ? cdp : null; }

    public boolean filteringAt(long navigationElapsedMs) {
        return ready && fetchEnabledAt > 0 && fetchEnabledAt <= navigationElapsedMs;
    }

    void connect() { connect(null); }

    long connectedAt() { return fetchEnabledAt; }
    boolean needsTargetRecheck() { return cdp != null && cdp.needsTargetRecheck(); }
    boolean mayBeClosingTab() {
        if (cdp == null) return false;
        if (cdp.needsTargetRecheck()) return true;
        String fields = cdp.closeFields();
        return fields.startsWith("cause=write") || fields.equals("cause=eof") || fields.startsWith("cause=read");
    }

    private Runnable disconnectListener;
    private String previewSession = "";
    AdBlockSession replacing;

    // Keep the speculative Fetch handler alive until Chrome acknowledges its successor.
    private void releasePrevious() {
        AdBlockSession old;
        synchronized (this) { old = replacing; replacing = null; }
        if (old != null) {
            old.close();
            old.cdp.close();
        }
    }

    void connect(Runnable onDisconnected) { connect(onDisconnected, null); }

    void connect(Runnable onDisconnected, String promoted) {
        disconnectListener = onDisconnected;
        String operation = "打开标签页调试连接";
        try {
            NativeDevToolsBridge.requestPageDetection();
            Consumer<JSONObject> events = message -> {
                String method = message.optString("method");
                if (method.equals("Target.attachedToTarget") || method.equals("Target.detachedFromTarget") || method.equals("Inspector.detached")
                        || method.equals("Fetch.requestPaused") || method.startsWith("Page.frame")
                        || method.equals("Page.navigatedWithinDocument") || method.equals("Network.requestWillBeSent")
                        || method.equals("Network.loadingFinished") || method.equals("Network.loadingFailed") || method.equals("Runtime.bindingCalled") || method.equals("Runtime.executionContextCreated")
                        || method.equals("Runtime.executionContextDestroyed") || method.equals("Runtime.executionContextsCleared")) {
                    if (queued.incrementAndGet() > 2048) { queued.decrementAndGet(); fail("事件队列繁忙，已释放连接", "cause=queue_full"); return; }
                    dispatch(() -> { queued.decrementAndGet(); event(message); });
                }
            };
            CdpClient client = promoted == null ? new CdpClient(tabId, events, this::fail)
                    : CdpClient.target(promoted, events, this::fail);
            cdp = client;
            if (closed) { client.close(); return; }
            stage = "domains";
            operation = "Page.enable / Network.enable / Runtime.enable";
            boolean fallback = NativeDevToolsBridge.degradeReason() == NativeDevToolsBridge.DegradeReason.UNVERIFIED_BUILD;
            var target = client.commandAsync("Target.getTargetInfo", new JSONObject(), 1500, false);
            boolean popup = initialUrl != null || promoted != null;
            CompletableFuture<JSONObject> networkEnabled = client.commandAsync("Network.enable",
                    new JSONObject().put("maxTotalBufferSize", 1024 * 1024)
                            .put("maxResourceBufferSize", 256 * 1024).put("maxPostDataSize", 1), 5000, false);
            AdBlockEngine openingEngine = popup ? engine.get() : null;
            var earlyFetch = popup ? client.commandAsync("Fetch.enable", fetchEnableParams(openingEngine), 3000) : null;
            if (promoted != null) earlyFetch.whenComplete((result, error) -> releasePrevious());
            if (fallback) connectBrowser(target, true);
            // Bind both samples to this connection. The writer preserves command order.
            synchronized (this) {
                if (closed) return;
                NativeDevToolsBridge.updateRoot(inheritSecret, List.of(anchorSpec()), inheritanceFlags(false, false));
            }
            CompletableFuture<JSONObject> anchorFuture = client.scripts("").addAsync(
                    CdpScriptRegistry.parameters(anchorSource(), "ChromeAdblock-anchor", false), 5000, false, null);
            CompletableFuture<JSONObject> pageEnabled = client.commandAsync("Page.enable", new JSONObject(), 5000, false);
            CompletableFuture<JSONObject> runtimeEnabled = client.commandAsync("Runtime.enable", new JSONObject(), 5000, false);
            CompletableFuture.allOf(pageEnabled, networkEnabled, runtimeEnabled).get(5, TimeUnit.SECONDS);
            if (closed) { client.close(); return; }
            stage = "frame_tree";
            operation = "Page.addScriptToEvaluateOnNewDocument / Page.getFrameTree";
            CompletableFuture<JSONObject> treeFuture = client.commandAsync("Page.getFrameTree", new JSONObject(), 5000, false);
            CompletableFuture.allOf(anchorFuture, treeFuture).get(5, TimeUnit.SECONDS);
            String anchorId = CdpScriptRegistry.optionalIdentifier(anchorFuture.get());
            JSONObject tree = treeFuture.get().getJSONObject("frameTree");
            // Popup Fetch can precede the initial tree. Resolve its pending resources on the session loop.
            CompletableFuture<Void> seeded = new CompletableFuture<>();
            dispatchFuture(seeded, () -> {
                rootFrames.tree(tree);
                syncPage();
                try { filtering.resumeEarlyResources("root_tree"); }
                catch (Exception failure) { seeded.completeExceptionally(failure); return; }
                seeded.complete(null);
            });
            seeded.get(2, TimeUnit.SECONDS);
            FrameTarget root;
            synchronized (this) {
                if (closed) { client.close(); return; }
                root = new FrameTarget(client, rootFrames, anchorId);
                rootTarget = root;
            }
            CompletableFuture<Void> cosmeticsReady = new CompletableFuture<>();
            CompletableFuture<Void> registered = new CompletableFuture<>();
            if (!tryDispatch(() -> {
                if (closed) {
                    CancellationException cancelled = new CancellationException();
                    cosmeticsReady.completeExceptionally(cancelled);
                    registered.completeExceptionally(cancelled);
                    return;
                }
                root.installStylesAsync().whenComplete((value, error) -> {
                    if (error == null) cosmeticsReady.complete(null);
                    else cosmeticsReady.completeExceptionally(error);
                });
                String address = rootFrames.topUrl();
                if (address.isEmpty() && initialUrl != null) address = initialUrl;
                initialUrl = null;
                root.scripts.refreshForUrl(address).whenComplete((value, error) -> registered.complete(null));
            })) {
                CancellationException cancelled = new CancellationException();
                cosmeticsReady.completeExceptionally(cancelled);
                registered.completeExceptionally(cancelled);
            }
            try { registered.get(10, TimeUnit.SECONDS); }
            catch (TimeoutException | ExecutionException | CancellationException ignored) { }
            if (closed) { client.close(); return; }
            stage = "attach";
            operation = "Target.setAutoAttach";
            CompletableFuture<Void> attached = new CompletableFuture<>();
            dispatchFuture(attached, () -> {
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
            try { attached.get(5, TimeUnit.SECONDS); }
            catch (ExecutionException | CancellationException ignored) { }
            if (closed) { client.close(); return; }
            try { cosmeticsReady.get(10, TimeUnit.SECONDS); }
            catch (Exception error) { if (!closed) root.styles.unavailable(error); }
            if (closed || engine.get() == null) { close(); return; }
            AdBlockEngine initialEngine = engine.get();
            stage = "fetch";
            operation = "Fetch.enable";
            if (earlyFetch != null) earlyFetch.get(3, TimeUnit.SECONDS);
            if (earlyFetch == null || initialEngine != openingEngine)
                client.command("Fetch.enable", fetchEnableParams(initialEngine));
            root.responseFetch.initialized(initialEngine != null && initialEngine.hasResponseModifiers());
            fetchEnabledAt = android.os.SystemClock.elapsedRealtime();
            if (!fallback && !closed) connectBrowser(target, false);
            synchronized (this) {
                if (!closed) {
                    stage = "running";
                    ready = true;
                }
            }
        } catch (Exception error) {
            if (closed) { CdpClient c = cdp; if (c != null) c.close(); return; }
            startupServiceUnavailable = CdpErrors.isServiceUnavailable(error);
            fail("请求入口不可用：" + operation + "\n" + CdpErrors.diagnostic(error), CdpErrors.fields(error));
        }
    }
    void watchPrerenders(Executor executor, Consumer<String> activated) {
        if (closed || !ready) return;
        cdp.watchPrerenders(executor, false, new CdpPrerender.Listener() {
            // Each speculative document needs its own navigation, request IDs and page log.
            private final Map<String, AdBlockSession> previews = new HashMap<>();

            @Override public void attached(CdpClient tab, String session, String id, Runnable resume) {
                resume.run();
                if (closed || engine.get() == null) return;
                AdBlockSession preview = new AdBlockSession(tabId, engine, configuration, log, counts,
                        new AdBlockPageLog(), saver);
                preview.previewSession = session;
                preview.cdp = tab;
                previews.put(session, preview);
                preview.dispatch(() -> preview.startPreview(id));
            }

            @Override public void event(JSONObject message) {
                AdBlockSession preview = previews.get(message.optString("sessionId"));
                if (preview == null) return;
                String method = message.optString("method");
                if (!method.startsWith("Page.frame") && !method.equals("Page.navigatedWithinDocument")
                        && !method.equals("Fetch.requestPaused") && !method.equals("Network.requestWillBeSent")
                        && !method.equals("Network.loadingFinished") && !method.equals("Network.loadingFailed")) return;
                if (preview.queued.incrementAndGet() > 2048 || !preview.tryDispatch(() -> {
                    preview.queued.decrementAndGet();
                    preview.event(message);
                })) preview.cdp.close();
            }

            @Override public void detached(String session) {
                AdBlockSession preview = previews.remove(session);
                if (preview != null) preview.close();
            }

            @Override public void activated(String page) {
                if (!closed) activated.accept(page);
            }
        });
    }

    private void startPreview(String id) {
        if (closed) return;
        try {
            // Fetch may precede the frame tree. The tab session supplied the top frame ID.
            rootFrames.frameNavigated("", new CdpFrame(id, "", "", "", ""));
            FrameTarget root = new FrameTarget(cdp, rootFrames, null);
            rootTarget = root;
            root.step("Fetch.enable", fetchEnableParams(engine.get())).whenComplete((v, error) -> {
                if (error != null && !closed && !CdpErrors.isGoneTarget(error)) cdp.close();
            });
            root.step("Page.enable", new JSONObject());
            root.step("Network.enable", AdBlockCosmetics.object("maxTotalBufferSize", 1048576,
                    "maxResourceBufferSize", 262144, "maxPostDataSize", 1));
            root.step("Page.getFrameTree", new JSONObject()).thenAcceptAsync(reply -> {
                if (closed || !rootFrames.rootUrl().isEmpty()) return;
                JSONObject tree = ((JSONObject) reply).optJSONObject("frameTree");
                JSONObject frame = tree == null ? null : tree.optJSONObject("frame");
                if (frame != null && id.equals(frame.optString("id")) && RemoteUrls.webUri(frame.optString("url")) != null) {
                    rootFrames.tree(tree);
                    root.scripts.refreshForUrl(frame.optString("url"));
                }
            }, this::dispatch);
        } catch (Exception error) {
            cdp.close();
        }
    }

    private void connectBrowser(CompletableFuture<JSONObject> target, boolean fallback) {
        try {
            String profile = "";
            try { profile = target.get(1200, TimeUnit.MILLISECONDS).getJSONObject("targetInfo").optString("browserContextId"); }
            catch (Exception ignored) { /* Remote frame fallback does not need a profile. */ }
            if (closed || (!fallback && profile.isEmpty())) return;
            AdBlockBrowser bridge = AdBlockBrowser.acquire(this, profile, fallback);
            synchronized (this) {
                if (closed) { bridge.release(this); return; }
                browser = bridge;
            }
        } catch (Exception ignored) { /* Retain the ordinary per-target Fetch path. */ }
    }

    private void fail(String reason) {
        fail(reason, "cause=unknown");
    }

    synchronized void fail(String reason, String evidence) {
        if (closed) return;
        Runnable notify = ready ? disconnectListener : null;
        failure = reason;
        CdpClient client = cdp;
        failureEvidence = "stage=" + stage + " " + (client != null && client.isClosed() ? client.closeFields() : evidence);
        close();
        if (notify != null) notify.run();
    }
    boolean tryDispatch(Runnable action) {
        try { loop.execute(action); return true; }
        catch (RejectedExecutionException ignored) { return false; }
    }
    void dispatch(Runnable action) {
        tryDispatch(action);
    }
    <T> void dispatchFuture(CompletableFuture<T> future, Runnable action) {
        if (!tryDispatch(() -> {
            if (closed) { future.completeExceptionally(new CancellationException()); return; }
            action.run();
        })) {
            future.completeExceptionally(new CancellationException());
        }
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
            String session = message.optString("sessionId");
            FrameTarget target = session.equals(previewSession) ? rootTarget : children.get(session);
            WorkerChild worker = session.isEmpty() ? null : workers.get(session);
            if (!session.isEmpty() && (target == null || target.stopping) && (worker == null || worker.stopping)) {
                if (method.equals("Fetch.requestPaused")) {
                    if (io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active() && params.optJSONObject("request") != null)
                        DebugFilterRules.request(session, params.optJSONObject("request").optString("url"), "unowned",
                                false, false, false, "", "release");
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
            if (!method.equals("Fetch.requestPaused")) {
                if (worker != null) return;
                if (target != null) {
                    target.handleNonFetchEvent(method, params);
                } else {
                    rootFrames.event(method, params);
                    syncPage();
                }
                switch (method) {
                    case "Page.frameNavigated" -> filtering.resumeEarlyResources("navigation");
                    case "Page.frameAttached", "Page.frameDetached", "Page.navigatedWithinDocument" ->
                            filtering.resumeEarlyResources("frame");
                    case "Network.requestWillBeSent" -> filtering.resumeEarlyResources("network");
                    case "Network.loadingFailed" -> {
                        filtering.onNetworkEnded(session, params.optString("requestId"));
                        filtering.resumeEarlyResources("network");
                    }
                    case "Network.loadingFinished" -> filtering.onNetworkEnded(session, params.optString("requestId"));
                }
                if ((method.startsWith("Page.frame") || method.equals("Page.navigatedWithinDocument")))
                    for (FrameTarget nested : children.values()) if (nested != target && !nested.stopping) nested.styles.tick();
                return;
            }
            filtering.paused(session, params, target, worker);
        } catch (Exception error) {
            fail("请求上下文异常，已关闭拦截连接\n" + CdpErrors.diagnostic(error), "cause=context " + CdpErrors.fields(error));
        }
    }

    void release(String session, String method, JSONObject params, int timeoutMs, boolean modified) {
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
    void releaseFailed(String session, String method, Throwable error) {
        if (closed || CdpErrors.isStaleRequest(error)) return;
        if (!session.isEmpty() && frameTargets != null && !cdp.isClosed()) frameTargets.retire(session);
        else fail(method + " 未获确认：" + CdpErrors.diagnostic(error), "cause=unconfirmed " + CdpErrors.fields(error));
    }
    private void syncPage() {
        if (!closed) pageLog.navigate(rootFrames.documentId(), rootFrames.topUrl());
    }
    void tick() { dispatch(() -> {
        if (closed) return;
        FrameTarget root = rootTarget;
        if (root != null) {
            root.tickTarget();
            JSONObject settings = configuration.get();
            AdBlockEngine currentEngine = engine.get();
            boolean needResp = currentEngine != null && currentEngine.hasResponseModifiers();
            CdpClient client = cdp;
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
        try { if (root != null) root.styles.revokePicker(); }
        catch (RuntimeException error) { failure = "页面清理未全部确认，请刷新网页"; }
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
        closed = true; ready = false; popup = null;
        disconnectListener = null;
        releasePrevious();
        if (!previewSession.isEmpty()) {
            // The tab observer owns the socket and releases Fetch on detach.
            dispatch(() -> {
                try {
                    if (rootTarget != null) rootTarget.detached();
                    filtering.forgetRequests(null);
                    filtering.close();
                } finally { loop.shutdown(); }
            });
            if (failure != null) cdp.close();
            return;
        }
        try { NativeDevToolsBridge.removeRoot(inheritSecret); }
        catch (RuntimeException | LinkageError error) { failure = "页面清理未全部确认，请刷新网页"; }
        FrameTarget root = rootTarget;
        try { if (root != null) root.styles.revokePicker(); }
        catch (RuntimeException error) { failure = "页面清理未全部确认，请刷新网页"; }
        CdpClient client = cdp;
        dispatch(() -> {
            CompletableFuture<?> frames = cleanup(() -> frameTargets == null ? null : frameTargets.close());
            CompletableFuture<?> requests = cleanup(() -> { filtering.forgetRequests(null); return null; });
            CompletableFuture<?> filters = cleanup(() -> { filtering.close(); return null; });
            CompletableFuture<?> page = cleanup(() -> root == null ? null : root.closeTarget(client));
            CompletableFuture.allOf(frames, requests, filters, page).whenComplete((value, error) -> {
                if (error != null && failure == null) failure = "页面清理未全部确认，请刷新网页";
                try { if (browser != null) browser.release(this); }
                finally {
                    try { if (client != null) client.close(); }
                    finally { loop.shutdown(); }
                }
            });
        });
    }

    private static CompletableFuture<?> cleanup(Supplier<CompletableFuture<?>> action) {
        try {
            CompletableFuture<?> done = action.get();
            return done == null ? CompletableFuture.completedFuture(null) : done;
        } catch (RuntimeException | LinkageError error) {
            CompletableFuture<Void> failed = new CompletableFuture<>();
            failed.completeExceptionally(error);
            return failed;
        }
    }
}
