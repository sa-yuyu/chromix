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
                .replace("__BODY_PORT__", read("script-port.js"))
                .replace("__GLOBAL_WRAPPER__", read("sandbox-global.js"))
                .replace("__GM_RUNTIME__", read("userscripts/gm.js"));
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
