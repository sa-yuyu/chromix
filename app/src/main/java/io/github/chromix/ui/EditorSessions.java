package io.github.chromix.ui;

import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;

/** Only the small draft identifier follows a host through recreation. */
final class EditorSessions<H, T> {
    private final Map<H, String> hosts = new WeakHashMap<>();
    private final Map<String, T> requests = new HashMap<>();

    String token(H host) { return hosts.get(host); }

    void start(H host, String token, T request) {
        if (hosts.containsKey(host) || requests.containsKey(token))
            throw new IllegalStateException("脚本正在编辑中");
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
