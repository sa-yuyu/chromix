// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import java.util.ArrayList;
import java.util.Map;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import org.json.JSONObject;

/** Target identity is scoped to a single flattened CDP connection. */
public final class CdpTargets {
    private static final java.util.concurrent.atomic.AtomicLong pausedFrames = new java.util.concurrent.atomic.AtomicLong();
    public static long pausedFrameCount() { return pausedFrames.get(); }
    private CdpTargets() {}

    public interface Link {
        String session();
        String parent();
    }

    public record Attachment(String session, String parent, String type, String targetId,
                             String url, boolean paused) implements Link {
        public boolean iframe() { return "iframe".equals(type); }
    }

    public static Attachment attached(String parent, JSONObject params) {
        String session = params.optString("sessionId");
        if (session.isEmpty()) return null;
        JSONObject info = params.optJSONObject("targetInfo");
        if (info != null && "iframe".equals(info.optString("type")) && params.optBoolean("waitingForDebugger"))
            pausedFrames.incrementAndGet();
        // An unknown target can still need an immediate resume.
        return new Attachment(session, parent, info == null ? "" : info.optString("type"),
                info == null ? "" : info.optString("targetId"), info == null ? "" : info.optString("url"),
                params.optBoolean("waitingForDebugger"));
    }

    public static String detached(String method, String session, JSONObject params) {
        return switch (method) {
            case "Target.detachedFromTarget" -> params.optString("sessionId");
            case "Inspector.detached" -> session;
            default -> "";
        };
    }

    /** Detach the whole branch before callbacks can attach replacements. A missing parent
     * still has a key so its owner can cancel outstanding commands and clear frame state. */
    public static <T extends Link> Map<String, T> detachSubtree(String session, Map<String, T> targets) {
        Map<String, T> detached = new LinkedHashMap<>();
        for (String id : subtree(session, targets.values())) detached.put(id, targets.remove(id));
        return detached;
    }

    public static Set<String> subtree(String session, Collection<? extends Link> targets) {
        if (session.isEmpty()) return Set.of();
        Set<String> removed = new LinkedHashSet<>();
        removed.add(session);
        var snapshot = new ArrayList<>(targets);
        boolean changed;
        do {
            changed = false;
            for (Link target : snapshot) {
                if (!target.session().isEmpty() && removed.contains(target.parent())) {
                    changed |= removed.add(target.session());
                }
            }
        } while (changed);
        return removed;
    }
}
