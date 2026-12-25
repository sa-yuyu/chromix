// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.script.ScriptEarlyRuntime.Prepared;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** One connection's registration identities and events waiting for their document.
 * No CDP calls or script execution while holding the queue lock. */
final class ScriptAnnouncements {
    record Match(Prepared item, boolean fallback) {}
    record Pending(Prepared item, String objectId, String url, ScriptFrames.Context context,
                   double timeOrigin, boolean fallback) {}

    private final ScriptFrames frames;
    private final Map<String, Prepared> active = new ConcurrentHashMap<>();
    private final Map<String, Prepared> retired = bounded(64, true);
    private final Map<String, Prepared> onDemand = bounded(128, false);
    private final List<Pending> pending = new ArrayList<>();

    ScriptAnnouncements(ScriptFrames frames) { this.frames = frames; }

    private static Map<String, Prepared> bounded(int limit, boolean accessOrder) {
        return Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, accessOrder) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, Prepared> eldest) {
                return size() > limit;
            }
        });
    }

    Collection<Prepared> active() { return active.values(); }
    boolean registered(String key) { return active.containsKey(key); }
    boolean owns(String key) {
        return registered(key) || active.values().stream().anyMatch(item -> item.hasBasePart() && item.key.equals(key));
    }

    boolean sharedBase(Prepared removing) {
        return active.values().stream().anyMatch(other -> other != removing && removing.sharesBase(other));
    }

    void install(Prepared item) { active.put(item.announce, item); }
    void remove(Prepared item) { active.remove(item.announce, item); }
    void retire(Prepared item) { retired.put(item.announce, item); }
    void onDemand(Prepared item) { onDemand.put(item.announce, item); }

    void purge(String scriptId) {
        synchronized (retired) { retired.values().removeIf(item -> item.entry.id.equals(scriptId)); }
        synchronized (onDemand) { onDemand.values().removeIf(item -> item.entry.id.equals(scriptId)); }
        synchronized (pending) { pending.removeIf(event -> event.item.entry.id.equals(scriptId)); }
    }

    Match find(String announcement) {
        Prepared item = active.get(announcement);
        if (item == null) item = onDemand.get(announcement);
        if (item == null) item = retired.get(announcement);
        if (item != null) return new Match(item, false);
        for (Prepared candidate : active.values()) {
            if (candidate.fallbackAnnounce.equals(announcement)) return new Match(candidate, true);
        }
        synchronized (onDemand) {
            for (Prepared candidate : onDemand.values()) {
                if (candidate.fallbackAnnounce.equals(announcement)) return new Match(candidate, true);
            }
        }
        synchronized (retired) {
            for (Prepared candidate : retired.values()) {
                if (candidate.fallbackAnnounce.equals(announcement)) return new Match(candidate, true);
            }
        }
        return null;
    }

    private boolean ready(Pending event) {
        if (!frames.live(event.context)) return false;
        ScriptFrames.Document doc = event.context.document;
        return !doc.url.isEmpty() && !("about:blank".equals(doc.url) && doc.loader.isEmpty()
                && !"about:blank".equals(event.url));
    }

    boolean defer(Pending event) {
        synchronized (pending) {
            if (ready(event)) return false;
            if (pending.size() < 256 && frames.tracked(event.context)) pending.add(event);
            return true;
        }
    }

    List<Pending> ready() {
        synchronized (pending) {
            if (pending.isEmpty()) return List.of();
            List<Pending> result = new ArrayList<>();
            var iterator = pending.iterator();
            while (iterator.hasNext()) {
                Pending event = iterator.next();
                if (!frames.tracked(event.context)) iterator.remove();
                else if (ready(event)) {
                    iterator.remove();
                    result.add(event);
                }
            }
            return result;
        }
    }

    void prune() {
        synchronized (pending) { pending.removeIf(event -> !frames.tracked(event.context)); }
    }

    void clear() {
        active.clear();
        retired.clear();
        onDemand.clear();
        synchronized (pending) { pending.clear(); }
    }
}
