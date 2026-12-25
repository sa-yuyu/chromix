package io.github.chromix.script;

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** CDP frame/document identities. Context IDs are only unique inside their target session. */
final class ScriptFrames {
    private static final int MAX_UNATTACHED_PLACEHOLDERS = 64;

    static final class Document {
        // Main thread only. Distinct script runtimes must not see each other's data.
        ScriptBodyPort bodyPort;
        final String id;
        volatile String parent;
        volatile String loader;
        volatile String session;
        volatile boolean attached;
        volatile Document top;
        Document parentDocument;
        volatile String url;
        volatile Double timeOrigin;
        volatile String fallbackFailure;
        // Includes pending page announcements and the original auto fallback, before
        // the main thread has attached a handle. Keep this with the document across BFCache.
        final Set<String> announced = java.util.concurrent.ConcurrentHashMap.newKeySet();

        Document(String id, String parent, String loader, String url, Document parentDocument,
                boolean root, String session, boolean attached) {
            this.id = id;
            this.parent = parent;
            this.loader = loader;
            this.url = url;
            this.parentDocument = parentDocument;
            this.session = session == null ? "" : session;
            this.attached = attached;
            this.top = root ? this : parentDocument == null ? null : parentDocument.top;
        }
    }

    static final class Context {
        final String session, uniqueId;
        final int id;
        final Document document;
        final boolean isDefault;

        Context(String session, int id, String uniqueId, Document document) {
            this(session, id, uniqueId, document, false);
        }

        Context(String session, int id, String uniqueId, Document document, boolean isDefault) {
            this.session = session; this.id = id; this.uniqueId = uniqueId; this.document = document;
            this.isDefault = isDefault;
        }
    }

    private static final class ArchivedRoot {
        final Document document;
        final Map<String, Document> documents;
        final Map<String, Context> contexts;

        ArchivedRoot(Document document, Map<String, Document> documents, Map<String, Context> contexts) {
            this.document = document; this.documents = documents; this.contexts = contexts;
        }
    }

    private final Map<String, Document> documents = new HashMap<>();
    private final Map<String, Context> contexts = new HashMap<>();
    private final Map<String, ArchivedRoot> bfcache = new LinkedHashMap<>(8, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, ArchivedRoot> eldest) { return size() > 4; }
    };
    private Document top;

    private static String key(String session, int id) { return session + ":" + id; }
    private static String archiveKey(String frameId, String loaderId) { return frameId + ":" + loaderId; }

    private int unattachedCount() {
        int count = 0;
        for (Document doc : documents.values()) if (!doc.attached) count++;
        return count;
    }

    private void archiveTop() {
        if (top == null || top.loader.isEmpty()) return;
        String k = archiveKey(top.id, top.loader);
        ArchivedRoot existing = bfcache.get(k);
        // Chrome can replay the incoming renderer's contexts after the outgoing
        // target is cleared but before frameNavigated. Numeric IDs overlap, so
        // never merge this transient state into the outgoing document's snapshot.
        if (existing != null && existing.document == top) return;
        Map<String, Document> savedDocs = new HashMap<>();
        for (Map.Entry<String, Document> entry : documents.entrySet()) {
            if (entry.getValue().top == top) savedDocs.put(entry.getKey(), entry.getValue());
        }
        Map<String, Context> savedContexts = new HashMap<>();
        for (Map.Entry<String, Context> entry : contexts.entrySet()) {
            if (entry.getValue().document.top == top) savedContexts.put(entry.getKey(), entry.getValue());
        }
        if (!savedContexts.isEmpty() || existing == null) {
            bfcache.put(k, new ArchivedRoot(top, savedDocs, savedContexts));
        }
    }

    private void linkOrphans() {
        boolean linked;
        do {
            linked = false;
            for (Document candidate : documents.values()) {
                if (candidate.attached && candidate.top == null && !candidate.parent.isEmpty()) {
                    Document resolved = documents.get(candidate.parent);
                    if (resolved != null && resolved.top != null && !descendant(resolved, candidate.id)) {
                        if (candidate.parentDocument == null || candidate.parentDocument == resolved) {
                            candidate.parentDocument = resolved;
                            candidate.top = resolved.top;
                            linked = true;
                        }
                    }
                }
            }
        } while (linked);
    }

    private void attachPlaceholder(Document placeholder, String parent, String session) {
        placeholder.attached = true;
        if (placeholder.parent.isEmpty() && !parent.isEmpty()) placeholder.parent = parent;
        if (placeholder.session.isEmpty() && !session.isEmpty()) placeholder.session = session;
        Document parentDoc = documents.get(placeholder.parent);
        if (placeholder.parentDocument == null && parentDoc != null && !descendant(parentDoc, placeholder.id)) {
            placeholder.parentDocument = parentDoc;
            placeholder.top = parentDoc.top;
        }
    }

    // A parent target's getFrameTree reply can still contain a local about:blank
    // after the child's own session has already committed its cross-site navigation.
    synchronized void seedChild(String session, String id, String parent, String loader, String url) {
        Document current = documents.get(id);
        if (current != null && !current.session.isEmpty() && !current.session.equals(session)) return;
        navigate(session, id, parent, loader, url, false);
    }

    synchronized boolean navigate(String id, String parent, String loader, String url, boolean root) {
        return navigate("", id, parent, loader, url, root);
    }

    synchronized boolean navigate(String session, String id, String parent, String loader, String url, boolean root) {
        String ownerSession = session == null ? "" : session;
        Document old = documents.get(id);
        if (!root && parent.isEmpty() && old != null) parent = old.parent;
        if (old != null && old.attached && old.loader.equals(loader)
                && (root ? old == top : old.parentDocument == documents.get(parent) && (old.top == null || old.top == top))) {
            old.url = url;
            if (!ownerSession.isEmpty()) old.session = ownerSession;
            if (old.top != null) linkOrphans();
            return false;
        }
        // Promote an unnavigated placeholder (from Page.frameAttached or early OOPIF executionContextCreated)
        // in place so early contexts and anchor timeOrigin stay bound to the same Document identity.
        if (!root && old != null && old.loader.isEmpty()) {
            attachPlaceholder(old, parent, ownerSession);
            Document parentDoc = documents.get(old.parent);
            if (old.parentDocument == parentDoc && (old.top == null || old.top == top)) {
                old.loader = loader;
                old.url = url;
                old.session = ownerSession;
                if (old.top != null) linkOrphans();
                return false;
            }
        }
        if (root && old != null && old == top && !old.loader.isEmpty() && !old.loader.equals(loader)) {
            archiveTop();
        }
        if (root && !loader.isEmpty()) {
            ArchivedRoot restored = bfcache.remove(archiveKey(id, loader));
            if (restored != null) {
                restored.document.url = url;
                top = restored.document;
                documents.clear();
                documents.putAll(restored.documents);
                documents.put(id, restored.document);
                contexts.clear();
                contexts.putAll(restored.contexts);
                contexts.values().removeIf(context -> !live(context));
                return true;
            }
        }
        Document document = new Document(id, parent, loader, url, root ? null : documents.get(parent), root, ownerSession, true);
        if (root) {
            top = document;
            documents.values().removeIf(d -> d != top && d.top != top);
        }
        documents.put(id, document);
        // Only link previously-orphaned children when this frame appears for the first time
        // (never when replacing an existing parent document on navigation).
        if ((old == null || !old.attached) && document.top != null) linkOrphans();
        if (root) contexts.values().removeIf(context -> !live(context));
        else contexts.values().removeIf(context -> !tracked(context));
        return false;
    }

    synchronized void attached(String id, String parent) { attached("", id, parent); }

    synchronized void attached(String session, String id, String parent) {
        String ownerSession = session == null ? "" : session;
        Document existing = documents.get(id);
        if (existing == null) {
            Document doc = new Document(id, parent, "", "", documents.get(parent), false, ownerSession, true);
            documents.put(id, doc);
            if (doc.top != null) linkOrphans();
        } else if (!existing.attached) {
            attachPlaceholder(existing, parent, ownerSession);
            if (existing.top != null) linkOrphans();
        }
    }

    synchronized void withinDocument(String id, String url) {
        Document document = documents.get(id);
        if (document != null && document.attached) document.url = url;
    }

    synchronized void detached(String id, boolean removed) { detached(null, id, removed); }

    synchronized void detached(String session, String id, boolean removed) {
        if (removed) {
            contexts.values().removeIf(context -> descendant(context.document, id));
            Set<String> ids = new HashSet<>();
            for (Document document : documents.values()) if (descendant(document, id)) ids.add(document.id);
            ids.add(id);
            for (String child : ids) documents.remove(child);
            return;
        }
        if (session == null) {
            contexts.values().removeIf(context -> descendant(context.document, id));
            return;
        }
        Document doc = documents.get(id);
        if (doc == null) return;
        boolean ownerSwappingNavigated = doc.session.equals(session) && !doc.loader.isEmpty();
        contexts.values().removeIf(context -> {
            if (!descendant(context.document, id)) return false;
            if (context.session.equals(session)) return true;
            // A cross-process swap detaches the old session's local contexts and any
            // descendants of a previously navigated document owned by that session, while
            // preserving contexts already created by the new OOPIF session.
            return ownerSwappingNavigated && context.document != doc;
        });
    }

    private boolean descendant(Document document, String id) {
        Set<String> seen = new HashSet<>();
        while (document != null && seen.add(document.id)) {
            if (document.id.equals(id)) return true;
            document = document.parentDocument;
        }
        return false;
    }

    synchronized void created(String session, int id, String frame) { created(session, id, frame, "", false); }

    synchronized void created(String session, int id, String frame, String uniqueId) {
        created(session, id, frame, uniqueId, false);
    }

    synchronized Document created(String session, int id, String frame, String uniqueId, boolean isDefault) {
        if (frame == null || frame.isEmpty()) return null;
        Document document = documents.get(frame);
        if (document == null) {
            if (unattachedCount() >= MAX_UNATTACHED_PLACEHOLDERS) return null;
            // Record the early OOPIF context on an unattached placeholder; context() and live()
            // continue to withhold authority until attached()/navigate() links it into the frame tree.
            document = new Document(frame, "", "", "", null, false, session, false);
            documents.put(frame, document);
        }
        // Replayed contexts can deliver console announcements (including the time
        // origin) before frameNavigated. They must not mutate the outgoing page.
        // Its archived counterpart becomes live when the loader is restored.
        if (document == top && session.isEmpty() && !top.loader.isEmpty()) {
            ArchivedRoot outgoing = bfcache.get(archiveKey(top.id, top.loader));
            if (outgoing != null && outgoing.document == top) return null;
        }
        contexts.put(key(session, id), new Context(session, id, uniqueId, document, isDefault));
        return document;
    }

    /** Returns a context only once its frame has been reported by the Page domain. */
    synchronized Context context(String session, int id) {
        Context ctx = contexts.get(key(session, id));
        return ctx != null && ctx.document.attached ? ctx : null;
    }

    /** Internal lookup for early console announcements that may precede Page.frameAttached. */
    synchronized Context observedContext(String session, int id) {
        return contexts.get(key(session, id));
    }

    synchronized void destroyed(String session, int id) { destroyed(session, id, ""); }

    synchronized void destroyed(String session, int id, String uniqueId) {
        // A late destruction of an old world must not remove a replacement with a reused numeric ID.
        if (!uniqueId.isEmpty()) {
            contexts.values().removeIf(context -> context.session.equals(session) && context.uniqueId.equals(uniqueId));
            for (ArchivedRoot entry : bfcache.values()) {
                entry.contexts.values().removeIf(context -> context.session.equals(session) && context.uniqueId.equals(uniqueId));
            }
        } else {
            contexts.remove(key(session, id)); // Older CDP versions expose only the numeric identity.
            for (ArchivedRoot entry : bfcache.values()) entry.contexts.remove(key(session, id));
        }
    }

    synchronized void clearSession(String session) {
        if (session.isEmpty()) archiveTop();
        contexts.values().removeIf(context -> context.session.equals(session));
    }

    synchronized void clear() { contexts.clear(); documents.clear(); bfcache.clear(); top = null; }

    synchronized boolean archived(Context context) {
        if (context == null) return false;
        for (ArchivedRoot entry : bfcache.values()) {
            if (entry.contexts.get(key(context.session, context.id)) == context) return true;
        }
        return false;
    }

    /** True while the context still belongs to a non-replaced current or pending OOPIF document. */
    synchronized boolean tracked(Context context) {
        if (context == null || contexts.get(key(context.session, context.id)) != context) return false;
        Document document = context.document;
        if (document.top != null && document.top != top) return false;
        Set<String> seen = new HashSet<>();
        while (document != null) {
            if (!seen.add(document.id) || documents.get(document.id) != document) return false;
            if (document == top) return true;
            document = document.parentDocument;
        }
        return context.document.top == null;
    }

    synchronized boolean live(Context context) {
        if (context == null || contexts.get(key(context.session, context.id)) != context) return false;
        Document document = context.document;
        if (!document.attached || top == null || document.top != top) return false;
        while (document != null) {
            if (!document.attached || documents.get(document.id) != document) return false;
            if (document == top) return true;
            document = document.parentDocument;
        }
        return false;
    }

    synchronized Document mainDocument() { return top; }

    synchronized Document document(String frameId) {
        Document doc = documents.get(frameId);
        return liveDocument(doc) ? doc : null;
    }

    synchronized boolean liveDocument(Document document) {
        if (document == null || !document.attached || top == null || document.top != top) return false;
        Set<String> seen = new HashSet<>();
        while (document != null) {
            if (!seen.add(document.id) || !document.attached || documents.get(document.id) != document) return false;
            if (document == top) return true;
            document = document.parentDocument;
        }
        return false;
    }

    synchronized boolean archivedDocument(Document document) {
        if (document == null) return false;
        for (ArchivedRoot entry : bfcache.values()) {
            if (entry.documents.get(document.id) == document) return true;
        }
        return false;
    }

    synchronized Context defaultContext(Document document) {
        if (!liveDocument(document)) return null;
        for (Context ctx : contexts.values()) {
            if (ctx.document == document && ctx.isDefault && live(ctx)) return ctx;
        }
        return null;
    }

    synchronized java.util.List<Document> sessionDocuments(String session) {
        String target = session == null ? "" : session;
        java.util.List<Document> out = new java.util.ArrayList<>();
        for (Document doc : documents.values()) {
            if (doc.session.equals(target) && liveDocument(doc)) out.add(doc);
        }
        return out;
    }

    synchronized boolean assignTopTimeOrigin(double timeOrigin) {
        if (top == null) return false;
        if (top.timeOrigin == null) { top.timeOrigin = timeOrigin; return true; }
        return top.timeOrigin == timeOrigin;
    }

    synchronized boolean belongs(Context context, double topTimeOrigin) {
        return live(context) && context.document.top.timeOrigin != null
                && context.document.top.timeOrigin == topTimeOrigin;
    }
}
