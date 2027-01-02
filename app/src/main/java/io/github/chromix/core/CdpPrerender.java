// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Observe pages below the verified tab. A direct page client on a speculative host
 * prevents Chromium from promoting its DevTools agent during WillSwapFrameTreeNode. */
public final class CdpPrerender implements AutoCloseable {
    public interface Listener {
        void attached(CdpClient tab, String session, String id, Runnable resume);
        default void event(JSONObject message) {}
        default void detached(String session) {}
        void activated(String page);
    }

    private static final List<Map<String, Object>> PAGES = filter("page");
    private static List<Map<String, Object>> filter(String type) {
        return List.of(Map.of("type", type), Map.of("exclude", true));
    }

    // URL narrows the candidate set only. Multiple new tabs may have identical URLs.
    static List<String> candidates(JSONObject page, JSONArray all) {
        String profile = page.optString("browserContextId");
        if (profile.isEmpty() || !"page".equals(page.optString("type"))
                || !page.optString("subtype").isEmpty() || page.optString("targetId").isEmpty()) return List.of();
        List<String> matches = new ArrayList<>();
        for (int i = 0; i < all.length(); i++) {
            JSONObject tab = all.optJSONObject(i);
            if (tab != null && "tab".equals(tab.optString("type"))
                    && profile.equals(tab.optString("browserContextId"))
                    && page.optString("url").equals(tab.optString("url"))
                    && validId(tab.optString("targetId"))) matches.add(tab.optString("targetId"));
        }
        return matches;
    }

    static boolean validId(String id) { return id != null && id.matches("[A-Fa-f0-9]{32}"); }

    private final String pageId, profile;
    private final Listener listener;
    private final Map<String, String> pending = new LinkedHashMap<>();
    private String primary = "";
    private boolean verified, activated, closed;
    private CdpClient tab;

    CdpPrerender(JSONObject page, Listener listener) {
        pageId = page.optString("targetId");
        profile = page.optString("browserContextId");
        this.listener = listener;
    }

    /** Run off the reader. Only the matching primary page can arm the observer. */
    static CdpPrerender watch(CdpClient owner, boolean early, Listener listener) {
        try {
            var self = owner.commandAsync("Target.getTargetInfo", new JSONObject(), 1500, false);
            var tabs = owner.commandAsync("Target.getTargets", new JSONObject(Map.of("filter", filter("tab"))), 1500, false);
            JSONObject page = self.get(2, TimeUnit.SECONDS).getJSONObject("targetInfo");
            JSONArray all = tabs.get(2, TimeUnit.SECONDS).getJSONArray("targetInfos");
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
            for (String id : candidates(page, all)) {
                if (owner.isClosed() || System.nanoTime() >= deadline) break;
                CdpPrerender observer = new CdpPrerender(page, listener);
                try {
                    observer.tab = CdpClient.target(id, observer::receive, ignored -> observer.close());
                    observer.discover(false);
                    if (!observer.verify()) { observer.close(); continue; }
                    if (early) observer.discover(true);
                    return observer;
                } catch (Exception unavailable) { observer.close(); }
            }
        } catch (Exception unavailable) {
            // Older builds can expose only the Android page proxy. Leave that route intact.
        }
        return null;
    }

    private void discover(boolean early) throws Exception {
        tab.commandAsync("Target.setAutoAttach", new JSONObject(Map.of("autoAttach", true,
                "waitForDebuggerOnStart", early, "flatten", true, "filter", PAGES)), 1500).get(2, TimeUnit.SECONDS);
    }

    synchronized boolean verify() {
        if (closed || primary.isEmpty()) return false;
        if (verified) return true;
        verified = true;
        for (String session : pending.keySet()) listener.attached(tab, session, pending.get(session), () -> {});
        return true;
    }

    synchronized void receive(JSONObject message) {
        if (closed) return;
        String session = message.optString("sessionId");
        if (!session.isEmpty()) {
            if (verified && pending.containsKey(session)) listener.event(message);
            return;
        }
        JSONObject params = message.optJSONObject("params");
        if (params == null) return;
        String child = params.optString("sessionId");
        String method = message.optString("method");
        if ("Target.detachedFromTarget".equals(method)) {
            if (child.equals(primary)) primary = "";
            if (pending.remove(child) != null && verified) listener.detached(child);
            if (tab != null) tab.sessionsDetached(Set.of(child));
            return;
        }
        JSONObject info = params.optJSONObject("targetInfo");
        boolean page = info != null && "page".equals(info.optString("type"))
                && profile.equals(info.optString("browserContextId"));
        String id = page ? info.optString("targetId") : "";
        String subtype = page ? info.optString("subtype") : "";
        if ("Target.attachedToTarget".equals(method) && !child.isEmpty()) {
            Runnable resume = params.optBoolean("waitingForDebugger") ? resumeOnce(child) : () -> {};
            if (page && !activated && "prerender".equals(subtype) && validId(id)
                    && !pageId.equals(id) && !pending.containsKey(child) && !pending.containsValue(id)) {
                pending.put(child, id);
                if (verified) {
                    try { listener.attached(tab, child, id, resume); }
                    catch (RuntimeException rejected) { resume.run(); }
                    return;
                }
            } else if (page && pageId.equals(id) && subtype.isEmpty()) primary = child;
            resume.run();
        } else if ("Target.targetInfoChanged".equals(method) && verified && !activated
                && page && subtype.isEmpty() && pending.containsValue(id)) {
            activated = true;
            listener.activated(id);
        }
    }

    private Runnable resumeOnce(String child) {
        var claimed = new java.util.concurrent.atomic.AtomicBoolean();
        Runnable resume = () -> {
            if (!claimed.compareAndSet(false, true)) return;
            tab.commandAsync(child, "Runtime.runIfWaitingForDebugger", new JSONObject(), 1500, false)
                    .whenComplete((v, error) -> {
                        if (error != null && !CdpErrors.isGoneTarget(error)) tab.close();
                    });
        };
        CdpClient.schedule(resume, 500);
        return resume;
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        if (tab != null) tab.close();
        if (verified) pending.keySet().forEach(listener::detached);
        pending.clear();
    }
}
