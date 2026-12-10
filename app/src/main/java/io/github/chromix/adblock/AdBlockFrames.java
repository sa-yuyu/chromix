// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** One CDP session's local frame map, with a verified parent link for remote roots. */
final class AdBlockFrames {
    private final AdBlockFrames parent;
    private final String attachedRoot;
    private final Set<String> remote = new HashSet<>();
    private final Map<String, JSONObject> frames = new HashMap<>();
    private final Map<String, JSONObject> network = new LinkedHashMap<>();
    private final Set<String> navigating = new HashSet<>();
    private String root = "", documentId = "";
    private boolean seededParent;
    private final String connectionId = UUID.randomUUID().toString();
    private long documentSequence;
    AdBlockFrames() { this(null, ""); }
    AdBlockFrames(AdBlockFrames parent, String attachedRoot) { this.parent = parent; this.attachedRoot = attachedRoot; }
    String documentId() { return documentId; }
    private void updateDocumentId() {
        JSONObject frame = frames.get(root);
        if (frame == null) { documentId = ""; return; }
        String loader = frame.optString("loaderId");
        String identity = root + "\n" + (loader.isEmpty() ? connectionId + ":" + documentSequence : loader)
                + "\n" + address(frame);
        try {
            documentId = Base64.getUrlEncoder().withoutPadding().encodeToString(
                    java.security.MessageDigest.getInstance("SHA-256").digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    void tree(JSONObject tree) {
        if (tree == null) return;
        JSONObject frame = tree.optJSONObject("frame"); if (frame == null) return;
        if (!seededParent && parent != null && attachedRoot.equals(frame.optString("id"))) {
            seededParent = true;
            parent.seedRemote(frame);
        }
        navigated(frame);
        JSONArray children = tree.optJSONArray("childFrames");
        if (children != null) for (int i = 0; i < children.length(); i++) tree(children.optJSONObject(i));
    }
    private void seedRemote(JSONObject child) {
        String id = child.optString("id"), parentId = child.optString("parentId");
        // A live child's CDP frame tree supplies the edge missing from a late parent snapshot.
        // Require a known local parent; never infer ancestry from a URL or replace an existing edge.
        if (id.isEmpty() || id.equals(parentId) || documentUrl(parentId).isEmpty()) return;
        JSONObject known = frames.get(id);
        if (known != null && !parentId.equals(known.optString("parentId"))) return;
        if (known == null) try {
            frames.put(id, new JSONObject().put("id", id).put("parentId", parentId).put("url", ""));
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
        remote.add(id);
    }
    private void navigated(JSONObject frame) {
        String id = frame.optString("id");
        if (!seededParent && parent != null && attachedRoot.equals(id)) {
            seededParent = true;
            parent.seedRemote(frame);
        }
        detach(id); frames.put(id, frame); navigating.remove(id); remote.remove(id);
        if (parent == null ? !frame.has("parentId") : id.equals(attachedRoot)) {
            root = id; documentSequence++; updateDocumentId();
        }
    }
    private void detach(String id) {
        for (JSONObject frame : new ArrayList<>(frames.values())) if (id.equals(frame.optString("parentId"))) detach(frame.optString("id"));
        frames.remove(id); navigating.remove(id); remote.remove(id);
        if (root.equals(id)) { root = ""; documentId = ""; }
    }
    void event(String method, JSONObject p) throws Exception {
        switch (method) {
            case "Page.frameNavigated" -> navigated(p.getJSONObject("frame"));
            case "Page.frameAttached" -> frames.putIfAbsent(p.getString("frameId"), new JSONObject()
                    .put("id", p.getString("frameId")).put("parentId", p.getString("parentFrameId")).put("url", ""));
            case "Page.frameDetached" -> {
                String id = p.getString("frameId");
                if ("swap".equals(p.optString("reason"))) {
                    for (JSONObject frame : new ArrayList<>(frames.values()))
                        if (id.equals(frame.optString("parentId"))) detach(frame.optString("id"));
                    remote.add(id); navigating.remove(id);
                } else detach(id);
            }
            case "Page.navigatedWithinDocument" -> {
                JSONObject frame = frames.get(p.optString("frameId"));
                if (frame != null) {
                    frame.put("url", p.getString("url"));
                    frame.remove("urlFragment"); // This event carries the full URL, unlike Page.Frame.
                    if (root.equals(p.optString("frameId"))) updateDocumentId();
                }
            }
            case "Network.requestWillBeSent" -> {
                String id = p.optString("requestId");
                JSONObject context = new JSONObject().put("frameId", p.optString("frameId"))
                        .put("loaderId", p.optString("loaderId")).put("type", p.optString("type"));
                network.put(id, context); // Never retain headers, cookies or request bodies.
                while (network.size() > 1024) network.remove(network.keySet().iterator().next());
                JSONObject frame = frames.get(p.optString("frameId"));
                if ("Document".equals(p.optString("type")) && (frame == null
                        || !p.optString("loaderId").equals(frame.optString("loaderId")))) navigating.add(p.optString("frameId"));
            }
            case "Network.loadingFinished", "Network.loadingFailed" -> {
                JSONObject request = network.remove(p.optString("requestId"));
                if ("Network.loadingFailed".equals(method) && request != null && "Document".equals(request.optString("type"))) {
                    navigating.remove(request.optString("frameId"));
                }
            }
        }
    }
    private static String address(JSONObject frame) {
        String url = frame.optString("url");
        return url.indexOf('#') < 0 ? url + frame.optString("urlFragment") : url;
    }
    private String url(String id) {
        JSONObject frame = frames.get(id);
        if (remote.contains(id) || frame == null || "null".equals(frame.optString("securityOrigin")) || "://".equals(frame.optString("securityOrigin"))) return "";
        return address(frame);
    }
    private boolean stable(String id) {
        Set<String> seen = new HashSet<>();
        while (!id.isEmpty() && seen.add(id)) {
            JSONObject frame = frames.get(id);
            if (frame == null || remote.contains(id) || navigating.contains(id)) return false;
            if (parent != null && id.equals(root)) return !parent.attachmentOrigin(root).isEmpty();
            id = frame.optString("parentId");
        }
        return id.isEmpty();
    }
    String root() { return root; }
    Set<String> ids() { Set<String> ids = new HashSet<>(frames.keySet()); ids.removeAll(remote); return ids; }
    String loader(String id) { JSONObject frame = frames.get(id); return frame == null ? "" : frame.optString("loaderId"); }
    String documentUrl(String id) { return stable(id) ? url(id) : ""; }
    String topUrl() { return parent == null ? documentUrl(root)
            : parent.attachmentOrigin(attachedRoot).isEmpty() ? "" : parent.topUrl(); }
    private String attachmentOrigin(String id) {
        JSONObject frame = frames.get(id);
        if (frame == null) return "";
        return documentUrl(frame.optString("parentId"));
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
        JSONObject frame = frames.get(id), sent = network.get(paused.optString("networkId"));
        String mapped = switch (type) {
            case "Document" -> remoteNavigation ? "sub_frame" : id.equals(root) ? "main_frame" : frame == null ? "unsupported" : "sub_frame";
            default -> subresourceType(type, "unsupported");
        };
        if ("main_frame".equals(mapped)) {
            String dest = request.getString("url");
            origin = dest;
            top = dest;
        } else if ("sub_frame".equals(mapped)) {
            origin = remoteNavigation ? parent.attachmentOrigin(attachedRoot) : url(frame.optString("parentId"));
        }
        // Network.requestWillBeSent/networkId are optional: a document pause itself
        // is enough to stop attributing subsequent requests to the previous document.
        if ("Document".equals(type)) navigating.add(id);
        // Until a provisional document commits, do not attribute requests to the old site.
        String originFrame = "sub_frame".equals(mapped) && !remoteNavigation ? frame.optString("parentId") : id;
        if (!"main_frame".equals(mapped) && (!remoteNavigation && (!stable(root) || !stable(originFrame)) || top.isEmpty())) origin = "";
        if (sent != null && frame != null && !"Document".equals(type)) {
            String loader = sent.optString("loaderId");
            if (!loader.isEmpty() && !loader.equals(frame.optString("loaderId"))) origin = "";
        }
        return new JSONObject().put("url", request.getString("url")).put("method", request.optString("method", "GET"))
                .put("originURL", origin).put("topURL", top).put("type", mapped);
    }
}
