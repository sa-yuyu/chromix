// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

/** Closed set of messages accepted from a live, authenticated document.
 * Resource ownership, URL scope and quotas are checked by the host performing the operation. */
enum ScriptOperation {
    COOKIE("cookie", "GM_cookie", "GM.cookie"),
    VALUES("values", "GM_setValue", "GM.setValue", "GM_setValues", "GM.setValues",
            "GM_deleteValue", "GM.deleteValue", "GM_deleteValues", "GM.deleteValues"),
    XHR("xhr", "GM_xmlhttpRequest", "GM.xmlHttpRequest", "GM.xmlhttpRequest"),
    DOWNLOAD("download", "GM_download", "GM.download"),
    DOWNLOAD_CHUNK("downloadChunk", DOWNLOAD),
    NOTIFICATION("notification", "GM_notification", "GM.notification"),
    NOTIFICATION_REMOVE("notificationRemove", NOTIFICATION),
    NOTIFICATION_OPEN("notificationOpen", NOTIFICATION),
    CLIPBOARD("clipboard", "GM_setClipboard", "GM.setClipboard"),
    CLOSE_SELF("closeSelf", "window.close"),
    FOCUS_SELF("focusSelf", "window.focus"),
    OPEN_TAB("openTab", "GM_openInTab", "GM.openInTab"),
    CLOSE_TAB("closeTab", OPEN_TAB),
    ABORT("abort", XHR, DOWNLOAD);

    private final String wire;
    private final String[] grants;

    ScriptOperation(String wire, String... grants) {
        this.wire = wire;
        this.grants = grants;
    }

    ScriptOperation(String wire, ScriptOperation... operations) {
        this(wire, java.util.Arrays.stream(operations).flatMap(op -> java.util.Arrays.stream(op.grants))
                .toArray(String[]::new));
    }

    private static final java.util.Map<String, ScriptOperation> BY_NAME = new java.util.HashMap<>();
    static {
        for (ScriptOperation op : values()) BY_NAME.put(op.wire, op);
    }

    boolean allowed(UserScript script) {
        return ScriptEngine.grant(script, grants);
    }

    static ScriptOperation authorize(String name, UserScript script) {
        ScriptOperation op = BY_NAME.get(name);
        if (op == null) throw new IllegalArgumentException("未知脚本操作");
        if (!op.allowed(script)) throw new IllegalArgumentException("未授权的脚本操作");
        return op;
    }

    // A reset through setValue(undefined) arrives in set, not in remove.
    static void checkValues(UserScript script, boolean writes, boolean deletes) {
        if (writes && !ScriptEngine.grant(script, "GM_setValue", "GM.setValue", "GM_setValues", "GM.setValues")
                || deletes && !ScriptEngine.grant(script, "GM_deleteValue", "GM.deleteValue", "GM_deleteValues", "GM.deleteValues")) {
            throw new IllegalArgumentException("未授权的存储操作");
        }
    }
}
