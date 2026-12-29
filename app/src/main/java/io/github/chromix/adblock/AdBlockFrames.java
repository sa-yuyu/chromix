// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpFrame;
import io.github.chromix.core.CdpFrameEvents;
import org.json.JSONObject;
import java.util.*;

/** One CDP session's local frame map, with a verified parent link for remote roots. */
final class AdBlockFrames implements CdpFrameEvents {
    private final AdBlockFrames parent;
    private final String attachedRoot;
    private final long parentDocument;
    private final Set<String> remote = new HashSet<>();
    private final Map<String, CdpFrame> frames = new HashMap<>();
    private final Map<String, JSONObject> network = new LinkedHashMap<>();
    private record Navigation(String request, String loader) {}
    private final Map<String, Navigation> navigating = new HashMap<>();
    private String root = "", documentId = "", requestDocument = "";
    private boolean seededParent, attachmentEnded, childStructureChanged;
    private boolean historyNavigation;
    private long historyStoppedAt;
    static final long EARLY_RESOURCE_MS = 150;
    private final String connectionId = UUID.randomUUID().toString();
    private long documentSequence;
    AdBlockFrames() { this(null, ""); }
    AdBlockFrames(AdBlockFrames parent, String attachedRoot) {
        this.parent = parent;
        this.attachedRoot = attachedRoot;
        parentDocument = parent == null ? 0 : Math.max(1, parent.documentSequence);
    }
    String attachedRoot() { return attachedRoot; }
    String requestDocument() { return requestDocument; }
    String documentId() { return documentId; }
    private void updateDocumentId() {
        CdpFrame frame = frames.get(root);
        if (frame == null) { requestDocument = documentId = ""; return; }
        String loader = frame.loader();
        requestDocument = root + "\n" + (loader.isEmpty() ? connectionId + ":" + documentSequence : loader);
        String identity = requestDocument + "\n" + frame.url();
        try {
            documentId = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-256").digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    void tree(JSONObject tree) {
        // A child snapshot can arrive after live Page events while Network/Runtime start.
        // Never replay an older document or count the first commit twice.
        if (parent != null && attachmentEnded) return;
        if (parent != null && documentSequence != 0) {
            JSONObject snapshot = tree == null ? null : tree.optJSONObject("frame");
            if (snapshot == null || childStructureChanged || !root.equals(snapshot.optString("id"))
                    || loader(root).isEmpty() || !loader(root).equals(snapshot.optString("loaderId"))) return;
            // Keep the live root (including same-document changes), fill only unseen local children.
            CdpFrame.walk(tree, "", frame -> {
                if (!frames.containsKey(frame.id()) && !remote.contains(frame.id())
                        && frames.containsKey(frame.parent()) && !remote.contains(frame.parent()))
                    frames.put(frame.id(), frame);
            });
            return;
        }
        CdpFrame.walk(tree, "", this::navigated);
    }

    private boolean seedRemote(CdpFrame child) {
        String id = child.id(), parentId = child.parent();
        // A live child's CDP frame tree supplies the edge missing from a late parent snapshot.
        // Require a known local parent; never infer ancestry from a URL or replace an existing edge.
        if (id.isEmpty() || id.equals(parentId) || documentUrl(parentId).isEmpty()) return false;
        CdpFrame known = frames.get(id);
        if (known != null && !parentId.equals(known.parent())) return false;
        if (known == null) frames.put(id, new CdpFrame(id, parentId, "", "", ""));
        remote.add(id);
        return true;
    }
    private void navigated(CdpFrame frame) {
        String id = frame.id();
        if (parent != null && attachedRoot.equals(id) && documentSequence == 0 && !attachmentEnded
                && parent.documentSequence == parentDocument) seededParent = parent.seedRemote(frame);
        detach(id); frames.put(id, frame); navigating.remove(id); remote.remove(id);
        if (parent == null ? frame.parent().isEmpty() : id.equals(attachedRoot)) {
            root = id; documentSequence++; updateDocumentId();
        }
    }
    private void detach(String id) {
        frames.remove(id); navigating.remove(id); remote.remove(id);
        for (CdpFrame frame : new ArrayList<>(frames.values())) if (id.equals(frame.parent())) detach(frame.id());
        if (root.equals(id)) { root = ""; requestDocument = documentId = ""; historyNavigation = false; }
    }

    @Override public void frameAttached(String session, String id, String parentId) {
        childStructureChanged = true;
        frames.putIfAbsent(id, new CdpFrame(id, parentId, "", "", ""));
    }
    @Override public void frameNavigated(String session, CdpFrame frame) {
        if (!attachedRoot.equals(frame.id())) childStructureChanged = true;
        navigated(frame);
    }
    @Override public void frameDetached(String session, String id, boolean swap) {
        childStructureChanged = true;
        if (parent != null && attachedRoot.equals(id)) attachmentEnded = true;
        if (swap) {
            for (CdpFrame frame : new ArrayList<>(frames.values()))
                if (id.equals(frame.parent())) detach(frame.id());
            remote.add(id);
            navigating.remove(id);
        } else detach(id);
    }
    @Override public void withinDocument(String session, String id, String url) {
        CdpFrame frame = frames.get(id);
        if (frame != null) {
            frames.put(id, frame.withUrl(url));
            if (root.equals(id)) updateDocumentId();
        }
    }

    void event(String method, JSONObject p) throws Exception {
        // Each AdBlockFrames instance already belongs to one session.
        if (dispatchFrame("", method, p)) return;
        switch (method) {
            // Cache restores skip the main document request. Loading can even stop
            // before the restored renderer reports its frame and loader.
            case "Page.frameStartedNavigating" -> {
                if (parent == null && !root.isEmpty() && root.equals(p.optString("frameId"))) {
                    historyNavigation = "historyDifferentDocument".equals(p.optString("navigationType"));
                    historyStoppedAt = 0;
                }
            }
            case "Page.frameStoppedLoading" -> {
                if (historyNavigation && root.equals(p.optString("frameId"))) historyStoppedAt = System.nanoTime();
            }
            case "Network.requestWillBeSent" -> {
                String id = p.optString("requestId");
                JSONObject context = new JSONObject().put("frameId", p.optString("frameId"))
                        .put("loaderId", p.optString("loaderId")).put("type", p.optString("type"));
                network.put(id, context); // Never retain headers, cookies or request bodies.
                while (network.size() > 1024) network.remove(network.keySet().iterator().next());
                CdpFrame frame = frames.get(p.optString("frameId"));
                String loader = p.optString("loaderId");
                if ("Document".equals(p.optString("type")) && (frame == null
                        || loader.isEmpty() || !loader.equals(frame.loader())))
                    navigating.put(p.optString("frameId"), new Navigation(id, loader));
            }
            case "Network.loadingFinished", "Network.loadingFailed" -> {
                String id = p.optString("requestId");
                JSONObject request = network.remove(id);
                if ("Network.loadingFailed".equals(method) && !id.isEmpty()) {
                    if (request != null) {
                        if ("Document".equals(request.optString("type"))) {
                            String frameId = request.optString("frameId");
                            Navigation current = navigating.get(frameId);
                            if (current != null && id.equals(current.request())) navigating.remove(frameId);
                        }
                    } else {
                        navigating.values().removeIf(nav -> id.equals(nav.request()));
                    }
                }
            }
        }
    }
    private String url(String id) {
        CdpFrame frame = frames.get(id);
        if (remote.contains(id) || frame == null || "null".equals(frame.securityOrigin()) || "://".equals(frame.securityOrigin())) return "";
        return frame.url();
    }
    private boolean stable(String id) {
        Set<String> seen = new HashSet<>();
        while (!id.isEmpty() && seen.add(id)) {
            CdpFrame frame = frames.get(id);
            if (frame == null || remote.contains(id) || navigating.containsKey(id)) return false;
            if (parent != null && id.equals(root)) return !parent.attachmentOrigin(root).isEmpty();
            id = frame.parent();
        }
        return id.isEmpty();
    }
    String root() { return root; }
    Set<String> ids() { Set<String> ids = new HashSet<>(frames.keySet()); ids.removeAll(remote); return ids; }
    String loader(String id) { CdpFrame frame = frames.get(id); return frame == null ? "" : frame.loader(); }
    String documentUrl(String id) { return stable(id) ? url(id) : ""; }
    String rootUrl() { return parent == null ? url(root) : ""; }
    boolean hasNetwork(String networkId) { return networkId != null && !networkId.isEmpty() && network.containsKey(networkId); }
    String rootWaitState(boolean opening) {
        if (navigating.containsKey(root)) return "navigating";
        if (historyNavigation) return "history";
        if (opening && root.isEmpty()) return "opening";
        return "other";
    }
    String topUrl() { return parent == null ? documentUrl(root)
            : parent.attachmentOrigin(attachedRoot).isEmpty() ? "" : parent.topUrl(); }

    void endAttachment() { attachmentEnded = true; }
    void parentRemoved(AdBlockFrames source, String id) {
        if (parent == source && attachedRoot.equals(id)) endAttachment();
    }

    // Only the initial remote document can supply a missing origin without a Network event.
    // An ancestor may still be waiting for its own first snapshot.
    enum InitialState { WAIT, READY, STALE }

    String requestLoader(String networkId) {
        JSONObject sent = networkId.isEmpty() ? null : network.get(networkId);
        return sent == null ? "" : sent.optString("loaderId");
    }

    InitialState initialResource(String id, String networkId, String expectedLoader) {
        if (parent == null || id.isEmpty() || !id.equals(attachedRoot) || documentSequence > 1
                || navigating.containsKey(id)) return InitialState.STALE;
        JSONObject sent = networkId.isEmpty() ? null : network.get(networkId);
        String loader = requestLoader(networkId);
        if (sent != null && (!id.equals(sent.optString("frameId")) || "Document".equals(sent.optString("type"))))
            return InitialState.STALE;
        if (!loader.isEmpty() && !expectedLoader.isEmpty() && !loader.equals(expectedLoader))
            return InitialState.STALE;
        if (loader.isEmpty()) loader = expectedLoader;
        if (documentSequence != 0 && (!id.equals(root) || !loader.isEmpty() && !loader.equals(loader(id))
                || url(id).isEmpty())) return InitialState.STALE;
        return initialAncestry();
    }

    private InitialState initialAncestry() {
        if (attachmentEnded || navigating.containsKey(root) || documentSequence > 0 && root.isEmpty())
            return InitialState.STALE;
        if (parent == null)
            return !topUrl().isEmpty() ? InitialState.READY
                    : documentSequence > 0 ? InitialState.STALE : InitialState.WAIT;
        if (parent.documentSequence > parentDocument) return InitialState.STALE;
        InitialState ancestor = parent.initialAncestry();
        if (ancestor != InitialState.READY) return ancestor;
        CdpFrame frame = frames.get(root);
        if (frame == null) return InitialState.WAIT;
        CdpFrame edge = parent.frames.get(attachedRoot);
        if (edge != null && !frame.parent().isEmpty() && !edge.parent().equals(frame.parent()))
            return InitialState.STALE;
        if (!seededParent && documentSequence == 1) seededParent = parent.seedRemote(frame);
        if (!seededParent && documentSequence == 1 && parent.frames.get(attachedRoot) == null) {
            if (frame.parent().isEmpty()) return InitialState.STALE;
            CdpFrame pf = parent.frames.get(frame.parent());
            if (pf != null && ("null".equals(pf.securityOrigin()) || "://".equals(pf.securityOrigin()))
                    && !parent.navigating.containsKey(frame.parent()))
                return InitialState.STALE;
        }
        if (seededParent && !parent.remote.contains(attachedRoot)) return InitialState.STALE;
        if (documentSequence > 0 && url(root).isEmpty()) return InitialState.STALE;
        return documentUrl(root).isEmpty() || topUrl().isEmpty() ? InitialState.WAIT : InitialState.READY;
    }
    private boolean matchesCurrentRootLoader(String frameId, String networkId) {
        if (parent != null || root.isEmpty() || !root.equals(frameId) || networkId.isEmpty()) return false;
        JSONObject sent = network.get(networkId);
        if (sent == null || !frameId.equals(sent.optString("frameId")) || "Document".equals(sent.optString("type"))) return false;
        String loader = sent.optString("loaderId");
        if (loader.isEmpty() || !loader.equals(loader(root))) return false;
        Navigation pending = navigating.get(root);
        return pending == null || !loader.equals(pending.loader());
    }
    boolean awaitingRootCommit(String frameId, String networkId) {
        if (parent != null || networkId.isEmpty() || root.isEmpty() || !root.equals(frameId)) return false;
        if (navigating.containsKey(root)) return !matchesCurrentRootLoader(frameId, networkId);
        if (!historyNavigation) return false;
        // An aborted traversal may never commit. Bound the hint without suspending the outgoing page.
        if (historyStoppedAt != 0 && System.nanoTime() - historyStoppedAt >=
                java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(EARLY_RESOURCE_MS)) return false;
        return !matchesCurrentRootLoader(frameId, networkId);
    }
    // Fetch can precede both Network.requestWillBeSent and Page.frameNavigated.
    // A later commit alone is not proof that a paused subresource belongs to it.
    String committedRootUrl(String frameId, String networkId) {
        return matchesCurrentRootLoader(frameId, networkId) ? url(root) : "";
    }
    // Once a root navigation settles, a waiting subresource whose recorded loader belongs to an
    // older document can never match the new root document and can be released immediately.
    // Also release immediately if a late Network event proves the paused request belongs to an opaque root.
    boolean staleRootResource(String frameId, String networkId) {
        if (parent != null || root.isEmpty() || !root.equals(frameId) || networkId.isEmpty()) return false;
        if (matchesCurrentRootLoader(frameId, networkId) && url(root).isEmpty()) return true;
        if (navigating.containsKey(root) || historyNavigation) return false;
        if (url(root).isEmpty()) return true;
        JSONObject sent = network.get(networkId);
        if (sent == null) return false;
        if (!frameId.equals(sent.optString("frameId")) || "Document".equals(sent.optString("type"))) return true;
        String currentLoader = loader(root);
        String reqLoader = sent.optString("loaderId");
        return !currentLoader.isEmpty() && !reqLoader.isEmpty() && !reqLoader.equals(currentLoader);
    }
    // A new popup can report Fetch before Network.enable, without a networkId.
    // Only its first main document can use the URL supplied by addNewContents.
    String openingDocument(String frameId, String expected) {
        if (parent != null || root.isEmpty() || !root.equals(frameId) || documentSequence != 1
                || expected == null || expected.isEmpty() || !expected.equals(topUrl())) return "";
        return expected;
    }
    private String attachmentOrigin(String id) {
        CdpFrame frame = frames.get(id);
        if (frame == null) return "";
        return documentUrl(frame.parent());
    }
    static String subresourceType(String type, String fallback) {
        return switch (type) {
            case "Stylesheet" -> "stylesheet";
            case "Script" -> "script";
            case "Image" -> "image";
            case "Font" -> "font";
            case "Media" -> "media";
            case "XHR", "Fetch" -> "xmlhttprequest";
            case "Ping" -> "ping";
            case "WebSocket" -> "websocket";
            case "Object" -> "object";
            default -> fallback;
        };
    }

    JSONObject request(JSONObject paused) throws Exception {
        JSONObject request = paused.getJSONObject("request");
        String id = paused.optString("frameId"), type = paused.optString("resourceType"), origin = url(id), top = topUrl();
        boolean remoteNavigation = parent != null && id.equals(attachedRoot) && "Document".equals(type);
        CdpFrame frame = frames.get(id);
        JSONObject sent = network.get(paused.optString("networkId"));
        String mapped = switch (type) {
            case "Document" -> remoteNavigation ? "sub_frame" : id.equals(root) ? "main_frame" : frame == null ? "unsupported" : "sub_frame";
            default -> subresourceType(type, "unsupported");
        };
        if ("main_frame".equals(mapped)) {
            String dest = request.getString("url");
            origin = dest;
            top = dest;
        } else if ("sub_frame".equals(mapped)) {
            origin = remoteNavigation ? parent.attachmentOrigin(attachedRoot) : url(frame.parent());
        }
        // Network.requestWillBeSent/networkId are optional: a document pause itself
        // is enough to stop attributing subsequent requests to the previous document.
        if ("Document".equals(type)) {
            String networkId = paused.optString("networkId");
            // Network may have already announced a newer request on the same frame.
            if (sent == null && !networkId.isEmpty()) navigating.put(id, new Navigation(networkId, ""));
            else navigating.putIfAbsent(id, new Navigation(networkId, sent == null ? "" : sent.optString("loaderId")));
        }
        // Until a provisional document commits, do not attribute requests to the old site.
        String originFrame = "sub_frame".equals(mapped) && !remoteNavigation ? frame.parent() : id;
        if (!"main_frame".equals(mapped) && (!remoteNavigation && (!stable(root) || !stable(originFrame)) || top.isEmpty())) origin = "";
        if (sent != null && frame != null && !"Document".equals(type)) {
            String loader = sent.optString("loaderId");
            if (!loader.isEmpty() && !loader.equals(frame.loader())) origin = "";
        }
        if (!"Document".equals(type) && origin.isEmpty()) {
            String verified = committedRootUrl(id, paused.optString("networkId"));
            if (!verified.isEmpty()) {
                origin = verified;
                top = verified;
            }
        }
        return new JSONObject().put("url", request.getString("url")).put("method", request.optString("method", "GET"))
                .put("originURL", origin).put("topURL", top).put("type", mapped);
    }
}
