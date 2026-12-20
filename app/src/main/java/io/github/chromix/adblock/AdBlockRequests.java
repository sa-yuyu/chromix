// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Owned by the page event loop. A reused CDP identifier never owns an older callback. */
final class AdBlockRequests {
    private enum Phase { MATCHING, DECIDED, SENT }
    private final Map<RequestKey, Pending> active = new HashMap<>();
    private record ResponseKey(String session, String networkId) {}
    private final Map<ResponseKey, AdBlockDecision> responses = new LinkedHashMap<>();

    record RequestKey(String session, String id, AdBlockBrowser.Connection browser) {}
    static final class Pending {
        final RequestKey key;
        final AdBlockFrames context;
        final String id, networkId, frameId;
        final boolean isDocumentResource;
        final long logId;
        final JSONObject request;
        final String origin, document, logDocument;
        private Future<?> timeout;
        private Phase phase = Phase.MATCHING;
        boolean needsRelease() { return key.browser() != null && phase != Phase.SENT; }
        AdBlockDecision decision = AdBlockDecision.allow("disconnected");
        Pending(RequestKey key, AdBlockFrames context, String id, String networkId, String frameId,
                boolean isDocumentResource, long logId, JSONObject request, String origin, String document, String logDocument) {
            this.key = key; this.context = context;
            this.id = id; this.networkId = networkId == null ? "" : networkId;
            this.frameId = frameId == null ? "" : frameId;
            this.isDocumentResource = isDocumentResource;
            this.logId = logId; this.request = request; this.origin = origin; this.document = document;
            this.logDocument = logDocument;
        }
    }

    boolean full(int waiting) { return active.size() + waiting >= 64; }
    boolean contains(RequestKey key) { return active.containsKey(key); }
    boolean begin(Pending item) { return active.putIfAbsent(item.key, item) == null; }

    boolean matching(Pending item) {
        return active.get(item.key) == item && item.phase == Phase.MATCHING;
    }

    void arm(Pending item, Future<?> timeout) {
        if (item.timeout != null) item.timeout.cancel(false);
        item.timeout = timeout;
    }

    boolean decide(Pending item) {
        if (!matching(item)) return false;
        item.phase = Phase.DECIDED;
        cancel(item);
        return true;
    }

    boolean send(Pending item) {
        if (active.get(item.key) != item || item.phase != Phase.DECIDED) return false;
        item.phase = Phase.SENT;
        cancel(item);
        return true;
    }

    boolean finish(Pending item) {
        return item.phase == Phase.SENT && active.remove(item.key, item);
    }

    void remember(Pending item, AdBlockDecision decision) {
        ResponseKey key = new ResponseKey(item.key.session(), item.networkId);
        responses.put(key, decision);
        if (responses.size() > 256) responses.remove(responses.keySet().iterator().next());
    }

    AdBlockDecision response(String session, String networkId) {
        return responses.remove(new ResponseKey(session, networkId));
    }

    private static void cancel(Pending item) {
        if (item.timeout != null) item.timeout.cancel(false);
        item.timeout = null;
    }

    void drain(String session, Consumer<Pending> release) {
        responses.keySet().removeIf(key -> session == null || session.equals(key.session()));
        var it = active.values().iterator();
        while (it.hasNext()) {
            Pending item = it.next();
            if (session != null && !session.equals(item.key.session())) continue;
            it.remove();
            cancel(item);
            release.accept(item);
        }
    }
}
