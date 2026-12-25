package io.github.chromix.script;

import io.github.chromix.core.ScriptSource;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Immutable, connection-independent scripts. Only preparation workers load these resources. */
record ScriptTemplates(String runtime, String runtimeHead, String runtimeTail, String runtimeHeadKey,
        String pageRuntimeBody, String pageRuntimeKey,
        String bootstrap, String urlPattern, String pagePrim, String pageFlush) {
    static ScriptTemplates load() throws IOException {
        String safeGlobals = read("sandbox-safe.js");
        String bodyPort = read("script-port.js");
        String globalWrapper = read("sandbox-global.js");
        String gmRuntime = read("userscripts/gm.js");
        String userscriptsBase = read("userscripts.js")
                .replace("__GM_WIRE_LIMIT__", Integer.toString(ScriptBridgeWire.MAX_TRANSFER_CHARS))
                .replace("__GM_BODY_LIMIT__", Integer.toString(ScriptBridgeWire.MAX_BODY_BYTES));
        String runtime = userscriptsBase
                .replace("__SAFE_GLOBALS__", safeGlobals)
                .replace("__BODY_PORT__", bodyPort)
                .replace("__GLOBAL_WRAPPER__", globalWrapper)
                .replace("__GM_RUNTIME__", gmRuntime);
        int configIndex = runtime.indexOf("__CONFIG__");
        String runtimeHead = configIndex < 0 ? runtime : runtime.substring(0, configIndex);
        String runtimeTail = configIndex < 0 ? "" : runtime.substring(configIndex + "__CONFIG__".length());
        String runtimeHeadKey = ScriptStartupCache.blobKey("rt", runtimeHead);
        String pageRuntimeBody = buildPageRuntimeFactory(userscriptsBase, safeGlobals, globalWrapper, gmRuntime, bodyPort);
        ScriptSource.requireAscii(pageRuntimeBody);
        String pageRuntimeKey = ScriptStartupCache.blobKey("prt", pageRuntimeBody);
        return new ScriptTemplates(runtime, runtimeHead, runtimeTail, runtimeHeadKey,
                pageRuntimeBody, pageRuntimeKey,
                read("early-bootstrap.js"), read("url-pattern.js"),
                read("page-prim.js"), read("page-flush.js"));
    }

    private static String buildPageRuntimeFactory(String userscriptsBase, String safeGlobals,
            String globalWrapper, String gmRuntime, String bodyPort) {
        int callIndex = userscriptsBase.lastIndexOf("(__CONFIG__)");
        if (callIndex < 0) throw new IllegalStateException("Missing __CONFIG__ invocation in userscripts.js");
        String factory = userscriptsBase.substring(0, callIndex)
                .replace("(__SAFE_GLOBALS__)(globalThis)", "cxSafe")
                .replace("(__GLOBAL_WRAPPER__)(S, realm)", "cxGlobals")
                .replace("__GM_RUNTIME__", "cxGm")
                .replace("__BODY_PORT__", "cxPort");
        return "(()=>{'use strict';let cxSafe,cxGlobals,cxInitError;"
                + "const cxGm=" + gmRuntime + ";"
                + "const cxPort=" + bodyPort + ";"
                + "const cxCreate=" + factory + ";"
                + "try{cxSafe=(" + safeGlobals + ")(globalThis);"
                + "cxGlobals=(" + globalWrapper + ")(cxSafe,'page');}catch(e){cxInitError=e;}"
                + "return (key,token,scripts,managerVersion,hostPlatform,execution)=>{"
                + "if(cxInitError)throw cxInitError;"
                + "return cxCreate(key,token,scripts,managerVersion,hostPlatform,execution);};})()";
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
