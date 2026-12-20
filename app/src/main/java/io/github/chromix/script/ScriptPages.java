// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.core.RemoteUrls;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.script.ScriptEngine.Session;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Main-thread index. A WebContents has one active Page but can retain several BFCache documents. */
final class ScriptPages {
    private final ScriptEngine engine;
    private final Map<Object, Session> sessions = new WeakHashMap<>();
    private final Map<Object, Session> documents = new WeakHashMap<>();
    private final Map<Object, WeakReference<Object>> primaryPages = new WeakHashMap<>();
    private final Map<Object, String> downloadUserAgents = new WeakHashMap<>();

    String downloadUserAgent(Object contents) {
        WeakReference<Object> primary = primaryPages.get(contents);
        return primary == null ? null : downloadUserAgents.get(primary.get());
    }

    ScriptPages(ScriptEngine engine) { this.engine = engine; }

    Session active(Object contents) { return sessions.get(contents); }
    Session cached(Object page) { return documents.get(page); }
    ArrayList<Session> activeSnapshot() { return new ArrayList<>(sessions.values()); }
    ArrayList<Session> snapshot() { return new ArrayList<>(documents.values()); }

    Object primary(Object contents) {
        WeakReference<Object> primary = primaryPages.get(contents);
        return primary == null ? null : primary.get();
    }

    boolean hasUserAgent(Object page) { return downloadUserAgents.containsKey(page); }
    void userAgent(Object page, String ua) { downloadUserAgents.put(page, ua); }

    void select(Object contents, Object page, boolean enabled) {
        primaryPages.put(contents, new WeakReference<>(page));
        Session previous = sessions.get(contents), restored = documents.get(page);
        if (!enabled) {
            if (previous != null) engine.stopPage(previous);
            if (restored != null && restored != previous) engine.stopPage(restored);
            sessions.remove(contents);
            return;
        }
        if (previous == restored) return;
        if (previous != null) engine.suspendPage(previous);
        sessions.remove(contents);
        if (restored == null || restored.stopped || restored.contents.get() != contents) return;
        sessions.put(contents, restored);
        engine.resumePage(restored);
    }

    Session document(Object contents, Object page, Object frame, String url) {
        Session existing = documents.get(page);
        if (existing != null) return existing;
        Session session = new Session(contents, page, frame, url);
        documents.put(page, session); sessions.put(contents, session);
        engine.readTimeOrigin(session);
        return session;
    }

    boolean current(Session session) {
        if (session == null || session.stopped || session.suspended) return false;
        try {
            Object contents = session.contents.get(), frame = session.frame.get();
            WeakReference<Object> primary = primaryPages.get(contents);
            if (contents == null || frame == null || session.page.get() == null || primary == null
                    || primary.get() != session.page.get() || sessions.get(contents) != session
                    || ChromeHost.destroyed(contents)
                    || (ChromeHost.incognito(contents) && !engine.incognitoScriptsAllowed())
                    || ChromeHost.mainFrame(contents) != frame
                    || ChromeHost.nativePointer(frame) == 0
                    || !ChromeHost.active(frame)) return false;
            String address = ChromeHost.frameUrl(frame);
            if (!RemoteUrls.sameOrigin(session.initialUrl, address)) return false;
            session.url = address;
            return true;
        } catch (Throwable failure) { return false; }
    }

    void stop(Object contents) {
        if (contents == null) return;
        Session active = sessions.remove(contents);
        if (active != null) engine.stopPage(active);
        java.util.Iterator<Session> it = documents.values().iterator();
        while (it.hasNext()) {
            Session cached = it.next();
            if (cached.contents.get() != contents) continue;
            if (cached != active) engine.stopPage(cached);
            it.remove();
        }
    }

    void close() {
        for (Session session : snapshot()) engine.stopPage(session);
        documents.clear();
        sessions.clear();
        primaryPages.clear();
        downloadUserAgents.clear();
    }
}
