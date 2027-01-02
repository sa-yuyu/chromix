// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockRequests.Pending;
import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import io.github.chromix.adblock.AdBlockSession.FrameTarget;
import io.github.chromix.adblock.AdBlockSession.WorkerChild;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.RemoteUrls;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;

/** Runs on the session loop. Page and browser Fetch share one request budget and one completion path. */
final class AdBlockFiltering {
    private final AdBlockSession owner;
    private final AdBlockRequestPolicy policy = new AdBlockRequestPolicy();
    private final AdBlockRequests requests = new AdBlockRequests();
    private record Waiting(FrameTarget child, String loader, EarlyResource resource) {}
    private final Map<RequestKey, Waiting> earlyResources = new LinkedHashMap<>();
    private record EarlyResource(String frameId, String networkId, JSONObject details, String origin,
                                 ScheduledFuture<?> timeout) {}
    final AdBlockInitialRequests initial;

    AdBlockFiltering(AdBlockSession owner) {
        this.owner = owner;
        initial = new AdBlockInitialRequests(owner.loop);
    }

    boolean full() {
        return requests.full(earlyResources.size() + initial.size());
    }

    boolean contains(RequestKey key) {
        return requests.contains(key) || initial.contains(key);
    }

    void close() {
        initial.close();
        for (Waiting wait : earlyResources.values()) wait.resource.timeout().cancel(false);
        earlyResources.clear();
    }

    void forgetRequests(String session) {
        earlyResources.entrySet().removeIf(entry -> {
            if (session != null && !session.equals(entry.getKey().session())) return false;
            entry.getValue().resource.timeout().cancel(false);
            traceWait(entry.getValue(), "discarded", "detached");
            return true;
        });
        requests.drain(session, item -> {
            if (item.needsRelease()) item.key.browser().allow(item.id);
            AdBlockLogDetails.complete(owner.log, item.logId, item.decision, "unknown");
        });
    }

    void paused(String session, JSONObject params, FrameTarget target, WorkerChild worker) throws Exception {
        AdBlockFrames context = target != null ? target.frames : owner.rootFrames;
        String id = params.getString("requestId");
        String networkId = params.optString("networkId");
        if (params.has("responseStatusCode") || params.has("responseErrorReason")) {
            response(session, id, networkId, params);
            return;
        }
        owner.observedRequests++;
        JSONObject rawRequest = params.optJSONObject("request");
        String rawUrl = rawRequest == null ? "" : rawRequest.optString("url");
        if (!(rawUrl.startsWith("http://") || rawUrl.startsWith("https://")
                || rawUrl.startsWith("ws://") || rawUrl.startsWith("wss://"))) {
            owner.release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
            return;
        }
        if (owner.browser != null && target != null && !target.isRoot()
                && owner.browser.owns(params.optString("frameId"), target.route)
                && AdBlockFrameFetch.covers(params.optString("resourceType"))) {
            // The browser interceptor handles this frame exactly once.
            owner.release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
            return;
        }
        RequestKey key = new RequestKey(session, id, null);
        if (requests.contains(key) || earlyResources.containsKey(key)) return;
        // Per-session concurrency cap fails open locally without breaking sibling tabs or the shared isolate.
        if (full()) {
            owner.failOpen("queue_full", "inflight=" + requests.inFlight() + " sent=" + requests.sent()
                    + " early=" + earlyResources.size() + " tree=" + initial.size());
            owner.release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
            return;
        }
        JSONObject details;
        if (worker != null) {
            JSONObject reqObj = params.getJSONObject("request");
            String topUrl = owner.rootFrames.topUrl();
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
        if (io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active())
            DebugFilterRules.request(session, rawUrl, "paused", !context.root().isEmpty(),
                    !details.optString("originURL").isEmpty(), !details.optString("topURL").isEmpty(), "", "pending");
        String frameId = params.optString("frameId");
        boolean document = "Document".equals(params.optString("resourceType"));
        String origin = AdBlockRequestAction.requestOrigin(params.getJSONObject("request"));
        boolean supported = !document && worker == null && !"unsupported".equals(details.optString("type"));
        boolean rootWait = supported && context == owner.rootFrames && (context.awaitingRootCommit(frameId, networkId)
                || (owner.initialUrl != null && context.root().isEmpty() && !frameId.isEmpty()));
        boolean childWait = supported && target != null && !target.isRoot() && !target.stopping
                && owner.children.get(session) == target && details.optString("originURL").isEmpty()
                && (rawUrl.startsWith("http://") || rawUrl.startsWith("https://"))
                && !(target.treeReady && context.root().isEmpty());
        String loader = childWait ? params.optString("loaderId") : "";
        if (childWait) {
            if (loader.isEmpty()) loader = context.requestLoader(networkId);
            switch (context.initialResource(frameId, networkId, loader)) {
                case STALE -> childWait = false;
                case READY -> {
                    childWait = false;
                    details.put("originURL", context.documentUrl(frameId)).put("topURL", context.topUrl());
                }
            }
        }
        if (rootWait || childWait) {
            // Keep only the normal matching inputs. Never retain raw CDP headers or bodies.
            ScheduledFuture<?> timeout = owner.loop.schedule(() -> {
                Waiting wait = earlyResources.get(key);
                if (wait == null || wait.resource.details() != details) return;
                earlyResources.remove(key);
                if (!live(wait)) return;
                traceWait(wait, "timeout", "release");
                owner.failOpen("document_timeout", timeoutFields(wait));
                owner.release(session, "Fetch.continueRequest", AdBlockCosmetics.object("requestId", id), 1500, false);
            }, AdBlockFrames.EARLY_RESOURCE_MS, TimeUnit.MILLISECONDS);
            Waiting wait = new Waiting(childWait ? target : null, loader,
                    new EarlyResource(frameId, networkId, details, origin, timeout));
            earlyResources.put(key, wait);
            traceWait(wait, "queued", "pending");
            return;
        }
        match(key, context, networkId, frameId, document, details, origin);
    }

    private void response(String session, String id, String networkId, JSONObject params) throws Exception {
        AdBlockDecision saved = networkId.isEmpty() ? null : requests.response(session, networkId);
        if (params.has("responseErrorReason") && !params.has("responseStatusCode")) {
            owner.release(session, "Fetch.failRequest",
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
            if (mod == null) owner.release(session, "Fetch.continueResponse", AdBlockCosmetics.object("requestId", id), 3000, false);
            else owner.release(session, mod.method, mod.params, 3000, true);
        }
    }

    private boolean live(Waiting wait) {
        FrameTarget child = wait.child;
        return !owner.closed && (child == null || !child.stopping && !child.gone
                && owner.children.get(child.session) == child);
    }

    private String timeoutFields(Waiting wait) {
        boolean hasNet = (wait.child != null ? wait.child.frames : owner.rootFrames)
                .hasNetwork(wait.resource.networkId());
        if (wait.child != null) {
            return "target=child wait=" + (wait.child.treeReady ? "parent" : "tree")
                    + " network=" + hasNet;
        }
        return "target=root wait=" + owner.rootFrames.rootWaitState(owner.initialUrl != null)
                + " network=" + hasNet;
    }

    private void traceWait(Waiting wait, String event, String result) {
        if (!io.github.chromix.BuildConfig.DEBUG || wait.child == null || !DebugFilterRules.active()) return;
        AdBlockFrames frames = wait.child.frames;
        DebugFilterRules.request(wait.child.session, wait.resource.details().optString("url"), event,
                !frames.root().isEmpty(), !frames.documentUrl(wait.resource.frameId()).isEmpty(),
                !frames.topUrl().isEmpty(), "", result);
    }

    void onNetworkEnded(String session, String networkId) {
        if (earlyResources.isEmpty() || networkId == null || networkId.isEmpty()) return;
        var iterator = earlyResources.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Waiting wait = entry.getValue();
            RequestKey key = entry.getKey();
            if (!key.session().equals(session) || !networkId.equals(wait.resource.networkId())) continue;
            iterator.remove();
            wait.resource.timeout().cancel(false);
            if (!live(wait)) continue;
            traceWait(wait, "ended", "release");
            owner.release(key.session(), "Fetch.continueRequest",
                    AdBlockCosmetics.object("requestId", key.id()), 1500, false);
        }
    }

    void resumeEarlyResources(String trigger) throws Exception {
        if (earlyResources.isEmpty()) return;
        var iterator = earlyResources.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Waiting wait = entry.getValue();
            EarlyResource resource = wait.resource;
            RequestKey key = entry.getKey();
            if (!live(wait)) {
                iterator.remove();
                resource.timeout().cancel(false);
                continue;
            }
            if (wait.child != null) {
                AdBlockFrames frames = wait.child.frames;
                var state = frames.initialResource(resource.frameId(), resource.networkId(), wait.loader);
                if (state == AdBlockFrames.InitialState.WAIT && !(wait.child.treeReady && frames.root().isEmpty())) {
                    String loader = frames.requestLoader(resource.networkId());
                    if (wait.loader.isEmpty() && !loader.isEmpty())
                        entry.setValue(new Waiting(wait.child, loader, resource));
                    continue;
                }
                iterator.remove();
                resource.timeout().cancel(false);
                if (state != AdBlockFrames.InitialState.READY) {
                    traceWait(wait, "stale", "release");
                    owner.failOpen("stale");
                    owner.release(key.session(), "Fetch.continueRequest",
                            AdBlockCosmetics.object("requestId", key.id()), 1500, false);
                    continue;
                }
                traceWait(wait, "resumed", trigger);
                JSONObject details = resource.details().put("originURL", frames.documentUrl(resource.frameId()))
                        .put("topURL", frames.topUrl());
                match(key, frames, resource.networkId(), resource.frameId(), false, details, resource.origin());
                continue;
            }
            String url = owner.rootFrames.committedRootUrl(resource.frameId(), resource.networkId());
            if (url.isEmpty() && resource.networkId().isEmpty())
                url = owner.rootFrames.openingDocument(resource.frameId(), owner.initialUrl);
            if (url.isEmpty()) {
                if (owner.rootFrames.staleRootResource(resource.frameId(), resource.networkId())) {
                    iterator.remove();
                    resource.timeout().cancel(false);
                    owner.release(key.session(), "Fetch.continueRequest",
                            AdBlockCosmetics.object("requestId", key.id()), 1500, false);
                }
                continue;
            }
            iterator.remove();
            resource.timeout().cancel(false);
            JSONObject details = resource.details().put("originURL", url).put("topURL", url);
            match(key, owner.rootFrames, resource.networkId(), resource.frameId(), false, details, resource.origin());
        }
    }

    static AdBlockDecision skipMatch(JSONObject details) {
        if ("unsupported".equals(details.optString("type"))) return AdBlockDecision.allow("unsupported");
        if (details.optString("originURL").isEmpty()) return AdBlockDecision.allow("no-origin");
        return null;
    }

    void match(RequestKey key, AdBlockFrames context, String networkId, String frameId,
                       boolean document, JSONObject details, String origin) {
        try {
            long logId = owner.log.begin(owner.tabId, details.optString("url"), details.optString("originURL"),
                    details.optString("topURL"), details.optString("type"));
            Pending item = new Pending(key, context, key.id(), networkId, frameId, document, logId,
                    details, origin, owner.rootFrames.requestDocument(), owner.rootFrames.documentId());
            if (!requests.begin(item)) return;
            AdBlockEngine selected = owner.engine.get();
            JSONObject config = owner.configuration.get();
            AdBlockDecision exception = policy.exception(config, details);
            if (exception != null) {
                decide(item, exception);
                return;
            }
            AdBlockDecision skipped = skipMatch(details);
            if (skipped != null) {
                decide(item, skipped);
                return;
            }
            if (selected == null || selected.failed) { decide(item, AdBlockDecision.allow("not-ready")); return; }
            requests.arm(item, owner.loop.schedule(() -> {
                if (owner.closed || !requests.matching(item)) return;
                if (selected == owner.engine.get()) selected.recordTimeout();
                decide(item, AdBlockDecision.allow("match-timeout"));
            }, 1200, TimeUnit.MILLISECONDS));
            selected.match(details, item.logId != 0).whenComplete((decision, error) -> owner.dispatch(() -> {
                // Configuration changes invalidate in-flight decisions, even if the engine is unchanged.
                if (selected != owner.engine.get() || config != owner.configuration.get()) decide(item, AdBlockDecision.allow("configuration-changed"));
                else decide(item, error == null ? decision : AdBlockDecision.allow("match-failed"));
            }));
        } catch (Exception error) {
            // A malformed pause still must be released. Detach is the bounded fallback.
            owner.fail("请求上下文异常，已关闭拦截连接\n" + CdpErrors.diagnostic(error),
                    "cause=context " + CdpErrors.fields(error));
        }
    }
    private void decide(Pending item, AdBlockDecision decision) {
        if (owner.closed || !requests.decide(item)) return;
        boolean trace = io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active();
        String originalReason = trace ? decision.reason() : "";
        boolean mainFrame = "main_frame".equals(item.request.optString("type"));
        boolean topUnavailable = !mainFrame
                && (item.context == owner.rootFrames
                        ? owner.rootFrames.rootUrl().isEmpty()
                        : item.context.topUrl().isEmpty());
        if (!item.document.equals(owner.rootFrames.requestDocument()) || topUnavailable)
            decision = AdBlockDecision.allow("document-changed");
        item.decision = decision;
        if (Set.of("match-timeout", "match-failed", "not-ready").contains(decision.reason())) {
            owner.failOpen(decision.reason());
        }
        try {
            AdBlockRequestAction action = mainFrame && decision.action() == AdBlockDecision.Action.BLOCK
                    ? AdBlockRequestAction.strictBlock(item.id, item.request.optString("url"),
                            policy.appendBypassParam(item.request.optString("url"), RemoteUrls.site(item.request.optString("url"))), decision)
                    : AdBlockRequestAction.create(item.id, item.request, decision, item.origin);
            item.decision = action.decision;
            if (trace) {
                boolean rootKnown = !item.context.root().isEmpty();
                boolean originKnown = !item.request.optString("originURL").isEmpty();
                boolean topKnown = !item.context.topUrl().isEmpty();
                DebugFilterRules.request(item.key.session(), item.request.optString("url"), "match",
                        rootKnown, originKnown, topKnown, originalReason, action.outcome);
                DebugFilterRules.request(item.key.session(), item.request.optString("url"), "decide",
                        rootKnown, originKnown, topKnown, decision.reason(), action.outcome);
            }
            AdBlockDecision.Response respMods = decision.response();
            boolean isDocument = mainFrame || "sub_frame".equals(item.request.optString("type"));
            if (isDocument && respMods != null && !item.networkId.isEmpty() && !"blocked".equals(action.outcome) && !"substituted".equals(action.outcome)) {
                requests.remember(item, decision);
            }
            Runnable sendAction = () -> {
                // Scriptlet registration can outlive the paused request.
                if (owner.closed || !requests.send(item)) return;
                AdBlockBrowser.Connection browser = item.key.browser();
                var sent = browser == null
                        ? owner.cdp.commandAsync(item.key.session(), action.method, action.params, 3000, false)
                        : browser.send(action.method, action.params, 3000);
                sent.whenComplete((response, error) -> owner.dispatch(() -> {
                    if (!requests.finish(item)) return;
                    String outcome = error == null ? action.outcome : "failed";
                    if (error == null) owner.confirmedRequests++;
                    if (trace) DebugFilterRules.request(item.key.session(), item.request.optString("url"), "ack",
                            !item.context.root().isEmpty(), !item.request.optString("originURL").isEmpty(),
                            !item.context.topUrl().isEmpty(), action.decision.reason(), outcome);
                    owner.counts.completed(outcome);
                    AdBlockLogDetails.complete(owner.log, item.logId, action.decision, outcome);
                    if ("blocked".equals(outcome)) {
                        owner.pageLog.blocked(item.logDocument, item.request.optString("url"), item.request.optString("type"),
                                AdBlockLogDetails.primaryRule(action.decision),
                                AdBlockLogDetails.primarySource(action.decision),
                                AdBlockLogDetails.blockedDetails(action.decision));
                    }
                    if (error != null && browser != null) {
                        if (!CdpErrors.isStaleRequest(error)) browser.allow(item.id);
                    } else if (error != null) owner.releaseFailed(item.key.session(), action.method, error);
                }));
            };
            AdBlockEngine selectedEngine = owner.engine.get();
            FrameTarget root = owner.rootTarget;
            if ((isDocument || item.isDocumentResource) && action.decision.action() != AdBlockDecision.Action.BLOCK
                    && root != null && selectedEngine != null) {
                String reqUrl = item.request.optString("url");
                String reqHost = RemoteUrls.site(reqUrl);
                FrameTarget rawLocal = item.context == owner.rootFrames ? root : owner.children.get(item.key.session());
                FrameTarget local = rawLocal != null ? rawLocal : root;
                if (!reqHost.isEmpty()) {
                    boolean needPrep = mainFrame
                            ? !local.scripts.matchesHost(reqHost)
                            : needsSubframePrep(root, local, item.frameId, reqHost);
                    if (needPrep) {
                        java.util.concurrent.atomic.AtomicBoolean sent = new java.util.concurrent.atomic.AtomicBoolean();
                        Runnable dispatchOnce = () -> { if (sent.compareAndSet(false, true)) owner.dispatch(sendAction); };
                        requests.arm(item, owner.loop.schedule(dispatchOnce, 400, TimeUnit.MILLISECONDS));
                        CompletableFuture<Void> registration = mainFrame
                                ? root.scripts.refreshForUrl(reqUrl, local == root ? dispatchOnce : null)
                                : prepareSubframeScriptlets(root, local, item.frameId, reqUrl, reqHost);
                        registration.whenComplete((v, e) -> dispatchOnce.run());
                        return;
                    }
                }
            }
            sendAction.run();
        } catch (Exception error) {
            owner.fail("请求动作失败：" + CdpErrors.diagnostic(error), "cause=action " + CdpErrors.fields(error));
        }
    }

    private boolean needsSubframePrep(FrameTarget root, FrameTarget local, String frameId, String reqHost) {
        if (!root.scripts.hasFrameHost(reqHost) || !local.scripts.hasFrameHost(reqHost)) return true;
        if (!frameId.isEmpty()) {
            for (FrameTarget child : owner.children.values()) {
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
            if (owner.closed || root != owner.rootTarget) return CompletableFuture.completedFuture(null);
            List<CompletableFuture<?>> pendingTargets = new ArrayList<>();
            List<FrameTarget> targets = new ArrayList<>();
            if (local != root && !local.stopping && !local.gone) targets.add(local);
            for (FrameTarget child : owner.children.values()) {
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
        }, owner::dispatch);
    }
}
