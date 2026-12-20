// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpTargets;
import java.util.Collection;

/** Main-thread checks for one loopback fixture in this Debug process. */
public final class DebugFrames {
    private final AdBlockService service;
    private AdBlockSession observed;
    private String owner;

    public DebugFrames(AdBlockService service) { this.service = service; }

    private static Object field(Object object, String name) throws ReflectiveOperationException {
        var f = object.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(object);
    }

    public String shared(String key, int port, boolean drop) {
        String root = "http://127.0.0.1:" + port + "/" + key + "/";
        if (!DebugFilterRules.matchesFixture(root)) return "invalid";
        try {
            AdBlockSession session = null;
            for (Object tab : (Collection<?>) field(service, "tabs")) {
                var log = (AdBlockPageLog) field(tab, "pageLog");
                if (!log.matches(root + "reconnect/a") && !log.matches(root + "renew/a")) continue;
                if (session != null) return "ambiguous";
                session = (AdBlockSession) field(tab, "session");
            }
            if (session == null || session.closed || !session.ready || session.browser == null) return "absent";
            if (!drop) {
                if (session != observed || !root.equals(owner)) return "replaced";
                if (!session.browser.connected()) return "pending";
                observed = null;
                return "restored";
            }
            if (owner != null || !session.browser.connected()) return "invalid";
            observed = session;
            owner = root;
            ((AdBlockBrowser.Connection) field(session.browser, "current")).close();
            return "dropped";
        } catch (ReflectiveOperationException | RuntimeException error) { return "invalid"; }
    }

    public String read(String key, int port) {
        String url = "http://127.0.0.1:" + port + "/" + key + "/scriptlet-frame?case=top";
        if (owner != null && !owner.equals(url)) return "invalid";
        try {
            AdBlockSession current = null;
            for (Object tab : (Collection<?>) field(service, "tabs")) {
                if (!((AdBlockPageLog) field(tab, "pageLog")).matches(url)) continue;
                if (current != null) return "ambiguous";
                current = (AdBlockSession) field(tab, "session");
            }
            long pauses = CdpTargets.pausedFrameCount();
            if (current == null) {
                if (observed == null) return "absent:" + pauses;
                if (!observed.closed || !observed.terminated()) return "closing";
                observed = null;
                return "released:" + pauses;
            }
            if (observed != null && current != observed) return "replaced";
            observed = current;
            owner = url;
            var targets = (AdBlockFrameTargets) field(current, "frameTargets");
            return "live:" + pauses + ":" + (current.ready && !current.closed ? 1 : 0) + ":"
                    + current.fetchEnabledAt + ":" + (targets == null ? 0 : targets.connected) + ":"
                    + (targets == null ? 0 : targets.waiting) + ":" + (targets == null ? 0 : targets.failures);
        } catch (ReflectiveOperationException | RuntimeException error) { return "invalid"; }
    }
}
