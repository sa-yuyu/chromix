package io.github.chromix;

import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.core.ScriptDevTools;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.script.ScriptEngine;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.HashSet;
import java.util.Set;

/** Debug-only inspection of our own services on the receiver's main thread. No host hooks. */
final class DebugRecoveryProbe {
    private final ScriptEngine engine;
    private final AdBlockService filter;
    private final Set<String> used = new HashSet<>();

    DebugRecoveryProbe(ScriptEngine engine, AdBlockService filter) {
        this.engine = engine;
        this.filter = filter;
    }

    // Keep private test seams out of both production services. A field rename fails the probe.
    private static Object field(Object target, String name) throws ReflectiveOperationException {
        var f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    private static Object contents(Object row) throws ReflectiveOperationException {
        return ((WeakReference<?>) field(row, "contents")).get();
    }

    private static int live(ScriptDevTools client) {
        return client == null || client.isClosed() ? 0 : System.identityHashCode(client);
    }

    String popupState(String url) {
        try {
            var connections = (Collection<?>) field(field(engine, "early"), "connections");
            for (Object row : connections) {
                Object page = contents(row);
                if (page == null || ChromeHost.incognito(page)
                        || !url.equals(ChromeHost.frameUrl(ChromeHost.mainFrame(page)))) continue;
                var sent = (java.util.Map<?, ?>) field(row, "onDemandSent");
                int count = sent.values().stream().mapToInt(ids -> ((Set<?>) ids).size()).sum();
                var script = (ScriptDevTools) field(row, "client");
                return Integer.toUnsignedString(live(script)) + ":" + count;
            }
            return "pending";
        } catch (Exception ignored) {
            return "invalid";
        }
    }

    String check(String url, String action) {
        try {
            var connections = (Collection<?>) field(field(engine, "early"), "connections");
            var tabs = (Collection<?>) field(filter, "tabs");
            Object owner = null, connection = null;
            for (Object row : connections) {
                Object page = contents(row);
                if (page == null) continue;
                var session = engine.session(page);
                if (session == null || !url.equals(session.initialUrl)) continue;
                if (owner != null || ChromeHost.incognito(page)
                        || !url.equals(ChromeHost.frameUrl(ChromeHost.mainFrame(page)))) return "invalid";
                owner = page;
                connection = row;
            }
            if (owner == null) return "pending";
            for (Object tab : tabs) {
                if (contents(tab) != owner) continue;
                boolean hidden = ScriptBrowser.hiddenTab(owner);
                var script = (ScriptDevTools) field(connection, "client");
                Object session = field(tab, "session");
                var ads = session == null || !(boolean) field(session, "ready") ? null
                        : (ScriptDevTools) field(session, "cdp");
                if (!action.equals("state")) {
                    if (!hidden || live(script) == 0 || live(ads) == 0 || used.size() >= 64 || !used.add(url))
                        return "invalid";
                    if (action.equals("script") || action.equals("both")) script.close();
                    if (action.equals("filter") || action.equals("both")) ads.close();
                }
                return connections.size() + ":" + tabs.size() + ":" + (hidden ? 1 : 0) + ":"
                        + Integer.toUnsignedString(live(script)) + ":" + Integer.toUnsignedString(live(ads));
            }
            return "pending";
        } catch (Exception ignored) {
            return "invalid";
        }
    }
}
