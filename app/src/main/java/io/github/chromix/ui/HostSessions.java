package io.github.chromix.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Main thread only. Saved state carries an opaque ID, never the payload or an Activity. */
final class HostSessions<H, T> {
    private final Map<H, String> hosts = new WeakHashMap<>();
    private final Map<String, T> requests = new HashMap<>();

    String token(H host) { return hosts.get(host); }

    T get(H host) { return requests.get(token(host)); }

    boolean contains(String token) { return requests.containsKey(token); }

    H owner(String token) {
        for (var entry : hosts.entrySet()) {
            if (token.equals(entry.getValue())) return entry.getKey();
        }
        return null;
    }

    void start(H host, String token, T request) {
        if (hosts.containsKey(host) || requests.containsKey(token))
            throw new IllegalStateException("Duplicate host session");
        requests.put(token, request);
        hosts.put(host, token);
    }

    void attach(H host, String token) {
        if (token == null || !requests.containsKey(token) || hosts.containsKey(host)) return;
        hosts.values().remove(token);
        hosts.put(host, token);
    }

    T take(H host, String resultToken) {
        String token = hosts.get(host);
        if (token == null || !token.equals(resultToken)) return null;
        hosts.remove(host);
        return requests.remove(token);
    }

    T detach(H host, boolean finishing) {
        String token = hosts.remove(host);
        return finishing && token != null ? requests.remove(token) : null;
    }

    void close(java.util.function.Consumer<T> discard) {
        requests.values().forEach(discard);
        requests.clear();
        hosts.clear();
    }
}
