package io.github.chromix.core;

import org.junit.Test;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import static org.junit.Assert.*;

public final class ScriptSourceTest {
    @Test public void asciiJsonAndExistingEscapesAreNotDoubleEncoded() {
        String json = "{\"code\":\"\\\\u4e2d\\n\\\"quoted\\\"\",\"enabled\":true,\"number\":123}";
        assertSame(json, ScriptSource.asciiJson(json));
        assertSame(json, ScriptSource.requireAscii(json));
    }

    @Test public void escapesUtf16UnitsWithoutChangingJsonSyntaxOrAscii() {
        assertEquals("{\"\\u540d\":\"A\\u4e2d\\ud83d\\ude00\\u2028\\u2029\\ud800\"}",
                ScriptSource.asciiJson("{\"名\":\"A中😀\u2028\u2029\ud800\"}"));
    }

    @Test public void unencodedSourceIsRejectedBeforeSendingItToChrome() {
        try { ScriptSource.requireAscii("const privateName='用户数据';"); fail("Raw Unicode source accepted"); }
        catch (IllegalStateException expected) { assertFalse(expected.getMessage().contains("用户数据")); }
    }

    @Test public void multiMegabyteConfigurationKeepsAllData() {
        String json = "\"" + "a中".repeat(1_000_000) + "\"";
        String escaped = ScriptSource.asciiJson(json);
        assertEquals(7_000_002, escaped.length());
        assertTrue(escaped.startsWith("\"a\\u4e2da\\u4e2d"));
        assertTrue(escaped.endsWith("a\\u4e2d\""));
        assertSame(escaped, ScriptSource.requireAscii(escaped));
    }

    @Test public void registeredRuntimeResourcesContainOnlyAsciiCode() throws Exception {
        // These trusted resources are JavaScript, not JSON; raw Unicode must be escaped in
        // string literals in the source file, never blindly rewritten in arbitrary scripts.
        for (String name : new String[]{"early-bootstrap.js", "url-pattern.js", "userscripts.js", "sandbox-safe.js",
                "sandbox-global.js", "android-gm-bridge.js", "android-gm-page.js", "android-gm-browser.js",
                "android-gm-cookie.js", "android-gm-download.js", "android-gm-transfer.js", "violentmonkey/gm-values.js",
                "violentmonkey/requests.js", "violentmonkey/tabs.js", "violentmonkey/notifications.js",
                "violentmonkey/gm-api.js", "violentmonkey/gm-api-wrapper.js"}) {
            try (InputStream input = ScriptSourceTest.class.getResourceAsStream("/io/github/chromix/" + name)) {
                assertNotNull(name, input);
                String source = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                assertSame(name, source, ScriptSource.requireAscii(source));
            }
        }
    }
}
