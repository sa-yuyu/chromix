package io.github.chromix.adblock;

import org.json.JSONObject;

/** One run per Debug browser process. Only synthetic localhost rules, never imported or saved. */
public final class DebugFilterRules {
    private static volatile String rules;
    private static volatile boolean degraded;
    private static volatile String fixtureRoot;

    // Count entries after the bootstrap's duplicate guard, before the actual program.
    static String instrument(String template) {
        String root = fixtureRoot;
        if (root == null) return template;
        String remote = root.replace("127.0.0.1", "localhost");
        template = template.replace("__PROGRAM__", "if ((config.popupOrigin && window.opener.location.href === '"
                + root + "popup/a') || url.href === '" + root + "popup/b') "
                + "globalThis.cxPopupRuns=(globalThis.cxPopupRuns||0)+1;\n__PROGRAM__");
        return template.replace("__PROGRAM__", "if ((url.href.startsWith('" + root
                + "') || url.href.startsWith('" + remote + "')) && url.pathname.endsWith('/scriptlet-frame')) "
                + "globalThis.cxProgramRuns=(globalThis.cxProgramRuns||0)+1;\n__PROGRAM__");
    }


    public static void start(String key) {
        if (key == null || !key.matches("[a-f0-9]{32}_[0-9]{1,5}_(normal|degraded)") || active())
            throw new IllegalArgumentException("Invalid or active fixture");
        String[] parts = key.split("_");
        int port = Integer.parseInt(parts[1]);
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Invalid port");
        String id = parts[0];
        String sites = "127.0.0.1,localhost";
        StringBuilder text = new StringBuilder();
        for (String host : sites.split(",")) {
            String root = "|http://" + host + ":" + port + "/" + id + "/*/";
            text.append(root).append("blocked.js$script\n")
                .append(root).append("allow.js$script\n@@").append(root).append("allow.js$script\n")
                .append(root).append("rewrite?$removeparam=track\n");
        }
        text.append("|https://raw.githubusercontent.com/sa-yuyu/chromix/main/README.md?cx=").append(id).append("-deny\n")
            .append(sites).append("##+js(json-prune, cxRemove").append(id).append(")\n")
            .append(sites).append("##+js(abort-on-property-read, cxAbort").append(id).append(")\n");
        for (String kind : new String[]{"Static", "Dynamic", "Keep"})
            text.append(sites).append("##.cx").append(kind).append(id).append('\n');
        text.append(sites).append("#@#.cxKeep").append(id).append('\n')
            .append(sites).append("##+js(set, cxEarly").append(id).append(", true)\n")
            .append(sites).append("##+js(set-constant, cxExcept").append(id).append(", true)\n")
            .append(sites).append("#@#+js(set-constant, cxExcept").append(id).append(", true)\n");
        degraded = parts[2].equals("degraded");
        fixtureRoot = "http://127.0.0.1:" + port + "/" + id + "/";
        rules = text.toString();
    }

    static void subscription(String nonce) {
        if (active()) throw new IllegalStateException();
        rules = "! temporary subscription " + nonce;
    }
    static boolean active() { return rules != null; }
    static boolean matchesFixture(String root) { return root.equals(fixtureRoot); }
    static boolean degraded() { return degraded; }
    static void apply(JSONObject config) throws Exception {
        if (active()) config.put("customRules", rules);
    }
}
