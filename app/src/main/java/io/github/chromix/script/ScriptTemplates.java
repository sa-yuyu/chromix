package io.github.chromix.script;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Immutable, connection-independent scripts. Only preparation workers load these resources. */
record ScriptTemplates(String runtime, String bootstrap, String urlPattern, String pagePrim, String pageFlush) {
    static ScriptTemplates load() throws IOException {
        String runtime = read("userscripts.js")
                .replace("__GM_WIRE_LIMIT__", Integer.toString(ScriptBridgeWire.MAX_TRANSFER_CHARS))
                .replace("__GM_BODY_LIMIT__", Integer.toString(ScriptBridgeWire.MAX_BODY_BYTES))
                .replace("__SAFE_GLOBALS__", read("sandbox-safe.js"))
                .replace("__GLOBAL_WRAPPER__", read("sandbox-global.js"))
                .replace("__GM_VALUES__", read("violentmonkey/gm-values.js"))
                .replace("__GM_REQUESTS__", read("violentmonkey/requests.js"))
                .replace("__GM_TRANSFER__", read("android-gm-transfer.js"))
                .replace("__GM_HOST__", read("android-gm-bridge.js"))
                .replace("__GM_PAGE__", read("android-gm-page.js"))
                .replace("__GM_BROWSER__", read("android-gm-browser.js"))
                .replace("__GM_DOWNLOAD__", read("android-gm-download.js"))
                .replace("__GM_COOKIE__", read("android-gm-cookie.js"))
                .replace("__GM_TABS__", read("violentmonkey/tabs.js"))
                .replace("__GM_NOTIFICATIONS__", read("violentmonkey/notifications.js"))
                .replace("__GM_API__", read("violentmonkey/gm-api.js"))
                .replace("__GM_API_WRAPPER__", read("violentmonkey/gm-api-wrapper.js"));
        return new ScriptTemplates(runtime, read("early-bootstrap.js"), read("url-pattern.js"),
                read("page-prim.js"), read("page-flush.js"));
    }

    private static String read(String name) throws IOException {
        try (InputStream input = ScriptTemplates.class.getResourceAsStream("/io/github/chromix/" + name)) {
            if (input == null) throw new IOException("Missing userscript resource: " + name);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] bytes = new byte[4096];
            int read;
            while ((read = input.read(bytes)) != -1) output.write(bytes, 0, read);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
}
