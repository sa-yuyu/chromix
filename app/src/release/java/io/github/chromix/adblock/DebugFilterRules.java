package io.github.chromix.adblock;

import org.json.JSONObject;

public final class DebugFilterRules {
    public static void start(String ignored) {}
    static String instrument(String template) { return template; }
    static boolean active() { return false; }

    static void frame(String session, String event, boolean root, boolean top, boolean tree) {}
    static void request(String session, String rawUrl, String event, boolean root, boolean origin,
                        boolean top, String reason, String outcome) {}

    static boolean degraded() { return false; }
    static void apply(JSONObject ignored) {}
}
