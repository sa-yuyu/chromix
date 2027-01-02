// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockFrames.InitialState;
import io.github.chromix.adblock.AdBlockRequests.RequestKey;
import io.github.chromix.adblock.AdBlockSession.FrameTarget;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Page and child Fetch pauses awaiting document attribution on the session loop. */
final class AdBlockEarlyResources {
    // Keep the same identity and deadline when Network supplies a missing loader.
    private static final class Waiting {
        final RequestKey key;
        final FrameTarget child;
        final String frameId, networkId, origin;
        final JSONObject details;
        String loader;
        ScheduledFuture<?> timeout;

        Waiting(RequestKey key, FrameTarget child, String frameId, String networkId,
                String loader, JSONObject details, String origin) {
            this.key = key;
            this.child = child;
            this.frameId = frameId;
            this.networkId = networkId;
            this.loader = loader;
            this.details = details;
            this.origin = origin;
        }
    }

    private final AdBlockSession owner;
    private final ScheduledExecutorService loop;
    private final Map<RequestKey, Waiting> waiting = new LinkedHashMap<>();

    AdBlockEarlyResources(AdBlockSession owner, ScheduledExecutorService loop) {
        this.owner = owner;
        this.loop = loop;
    }

    int size() { return waiting.size(); }
    boolean contains(RequestKey key) { return waiting.containsKey(key); }

    // Only supported subresources reach here. Never retain raw CDP headers or bodies.
    boolean defer(RequestKey key, FrameTarget target, String frameId, String networkId,
                  String loader, JSONObject details, String origin) throws Exception {
        AdBlockFrames frames = target == null ? owner.rootFrames : target.frames;
        boolean root = frames == owner.rootFrames;
        if (root) {
            if (!frames.awaitingRootCommit(frameId, networkId)
                    && !(owner.initialUrl != null && frames.root().isEmpty() && !frameId.isEmpty())) return false;
        } else {
            String url = details.optString("url");
            if (target.isRoot() || target.stopping || owner.children.get(key.session()) != target
                    || !details.optString("originURL").isEmpty()
                    || !(url.startsWith("http://") || url.startsWith("https://"))
                    || target.treeReady && frames.root().isEmpty()) return false;
            if (loader.isEmpty()) loader = frames.requestLoader(networkId);
            switch (frames.initialResource(frameId, networkId, loader)) {
                case STALE -> { return false; }
                case READY -> {
                    details.put("originURL", frames.documentUrl(frameId)).put("topURL", frames.topUrl());
                    return false;
                }
            }
        }
        if (waiting.containsKey(key)) return true;
        Waiting item = new Waiting(key, root ? null : target, frameId, networkId,
                root ? "" : loader, details, origin);
        item.timeout = loop.schedule(() -> timeout(item), AdBlockFrames.EARLY_RESOURCE_MS, TimeUnit.MILLISECONDS);
        waiting.put(key, item);
        trace(item, "queued", "pending");
        return true;
    }

    private boolean live(Waiting item) {
        FrameTarget child = item.child;
        return !owner.closed && (child == null || !child.stopping && !child.gone
                && owner.children.get(child.session) == child);
    }

    private void timeout(Waiting item) {
        if (!waiting.remove(item.key, item) || !live(item)) return;
        trace(item, "timeout", "release");
        FrameTarget child = item.child;
        boolean hasNet = (child == null ? owner.rootFrames : child.frames).hasNetwork(item.networkId);
        String fields = child == null
                ? "target=root wait=" + owner.rootFrames.rootWaitState(owner.initialUrl != null)
                : "target=child wait=" + (child.treeReady ? "parent" : "tree");
        owner.failOpen("document_timeout", fields + " network=" + hasNet);
        release(item.key);
    }

    private static void trace(Waiting item, String event, String result) {
        if (!io.github.chromix.BuildConfig.DEBUG || item.child == null || !DebugFilterRules.active()) return;
        AdBlockFrames frames = item.child.frames;
        DebugFilterRules.request(item.child.session, item.details.optString("url"), event,
                !frames.root().isEmpty(), !frames.documentUrl(item.frameId).isEmpty(),
                !frames.topUrl().isEmpty(), "", result);
    }

    private void release(RequestKey key) {
        owner.release(key.session(), "Fetch.continueRequest",
                AdBlockCosmetics.object("requestId", key.id()), 1500, false);
    }

    private static void remove(Iterator<Waiting> iterator, Waiting item) {
        iterator.remove();
        item.timeout.cancel(false);
    }

    void forget(String session) {
        var iterator = waiting.values().iterator();
        while (iterator.hasNext()) {
            Waiting item = iterator.next();
            if (session != null && !session.equals(item.key.session())) continue;
            remove(iterator, item);
            trace(item, "discarded", "detached");
        }
    }

    void close() {
        for (Waiting item : waiting.values()) item.timeout.cancel(false);
        waiting.clear();
    }

    void onNetworkEnded(String session, String networkId) {
        if (waiting.isEmpty() || networkId == null || networkId.isEmpty()) return;
        var iterator = waiting.values().iterator();
        while (iterator.hasNext()) {
            Waiting item = iterator.next();
            if (!item.key.session().equals(session) || !networkId.equals(item.networkId)) continue;
            remove(iterator, item);
            if (!live(item)) continue;
            trace(item, "ended", "release");
            release(item.key);
        }
    }

    void resume(String trigger, AdBlockFiltering filtering) throws Exception {
        if (waiting.isEmpty()) return;
        var iterator = waiting.values().iterator();
        while (iterator.hasNext()) {
            Waiting item = iterator.next();
            if (!live(item)) {
                remove(iterator, item);
                continue;
            }
            AdBlockFrames frames = item.child == null ? owner.rootFrames : item.child.frames;
            InitialState state = resolve(item, frames);
            if (state == InitialState.WAIT) continue;
            remove(iterator, item);
            if (state == InitialState.STALE) {
                if (item.child != null) {
                    trace(item, "stale", "release");
                    owner.failOpen("stale");
                }
                release(item.key);
                continue;
            }
            trace(item, "resumed", trigger);
            filtering.match(item.key, frames, item.networkId, item.frameId, false, item.details, item.origin);
        }
    }

    private InitialState resolve(Waiting item, AdBlockFrames frames) throws Exception {
        if (item.child == null) {
            String url = frames.committedRootUrl(item.frameId, item.networkId);
            if (url.isEmpty() && item.networkId.isEmpty())
                url = frames.openingDocument(item.frameId, owner.initialUrl);
            if (url.isEmpty()) return frames.staleRootResource(item.frameId, item.networkId)
                    ? InitialState.STALE : InitialState.WAIT;
            item.details.put("originURL", url).put("topURL", url);
            return InitialState.READY;
        }
        InitialState state = frames.initialResource(item.frameId, item.networkId, item.loader);
        if (state == InitialState.WAIT) {
            if (item.child.treeReady && frames.root().isEmpty()) return InitialState.STALE;
            if (item.loader.isEmpty()) item.loader = frames.requestLoader(item.networkId);
        } else if (state == InitialState.READY) {
            item.details.put("originURL", frames.documentUrl(item.frameId)).put("topURL", frames.topUrl());
        }
        return state;
    }
}
