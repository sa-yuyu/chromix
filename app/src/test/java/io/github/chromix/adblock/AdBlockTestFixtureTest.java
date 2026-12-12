// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.SelfTestUrls;

import io.github.chromix.script.ScriptTestServer;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockTestFixtureTest {
    private String request(ScriptTestServer server, String route, String method, String extra) throws Exception {
        URI root = URI.create(server.root);
        try (Socket socket = new Socket(root.getHost(), root.getPort())) {
            socket.setSoTimeout(4000);
            socket.getOutputStream().write((method + " " + server.path + route + " HTTP/1.1\r\nHost: "
                    + root.getAuthority() + "\r\n" + extra + "\r\n").getBytes(StandardCharsets.UTF_8));
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }
    @Test public void parent304DoesNotFreezeChildContentAndValidatorsAreRecorded() throws Exception {
        AdBlockTestFixture fixture = new AdBlockTestFixture("// test");
        try (ScriptTestServer server = new ScriptTestServer(fixture)) {
            String first = request(server, "rules/root.txt", "GET", "");
            assertTrue(first.contains("ETag: \"parent-v1\""));
            assertTrue(first.contains("!#if env_mobile"));
            assertTrue(request(server, "rules/child.txt", "GET", "").contains("blocked-v1$xmlhttprequest"));
            fixture.mode = AdBlockTestFixture.Mode.UPDATED;
            assertTrue(request(server, "rules/root.txt", "GET", "If-None-Match: \"parent-v1\"\r\n").startsWith("HTTP/1.1 304"));
            String changed = request(server, "rules/child.txt", "GET", "If-None-Match: \"child-v1\"\r\n");
            assertTrue(changed.contains("blocked-v2$xmlhttprequest")); assertFalse(changed.contains("blocked-v1"));
            assertEquals("\"child-v1\"", fixture.validator("rules/child.txt"));
            assertEquals(1, fixture.parent304.get()); assertEquals(2, fixture.hits("rules/child.txt"));
        }
    }
    @Test public void invalidFixtureModesExerciseDistinctRejectionPaths() throws Exception {
        AdBlockTestFixture fixture = new AdBlockTestFixture("");
        try (ScriptTestServer server = new ScriptTestServer(fixture)) {
            fixture.mode = AdBlockTestFixture.Mode.FAILURE;
            assertTrue(request(server, "rules/child.txt", "GET", "").startsWith("HTTP/1.1 503"));
            fixture.mode = AdBlockTestFixture.Mode.HTML;
            assertTrue(request(server, "rules/child.txt", "GET", "").contains("Content-Type: text/html"));
            fixture.mode = AdBlockTestFixture.Mode.CYCLE;
            assertTrue(request(server, "rules/root.txt", "GET", "").contains("!#include root.txt"));
            fixture.mode = AdBlockTestFixture.Mode.TRAVERSAL;
            assertTrue(request(server, "rules/root.txt", "GET", "").contains("!#include ../secret.txt"));
            fixture.mode = AdBlockTestFixture.Mode.REDIRECT;
            assertTrue(request(server, "rules/redirect.txt", "GET", "").contains("Location: " + server.root + "escape.txt"));
            fixture.mode = AdBlockTestFixture.Mode.DEPTH;
            assertTrue(request(server, "rules/depth7.txt", "GET", "").endsWith("!#include depth8.txt"));
        }
    }
    @Test public void readinessAndResultsCannotBeChangedViaHttp() throws Exception {
        AdBlockTestFixture fixture = new AdBlockTestFixture("// unique driver");
        try (ScriptTestServer server = new ScriptTestServer(fixture)) {
            assertTrue(SelfTestUrls.reserved(server.root + "page"));
            assertTrue(request(server, "state", "GET", "").endsWith("{\"ready\":false}"));
            assertTrue(request(server, "report?passed=true", "GET", "").startsWith("HTTP/1.1 404"));
            assertTrue(request(server, "state", "POST", "").startsWith("HTTP/1.1 405"));
            assertTrue(request(server, "state", "GET", "").endsWith("{\"ready\":false}"));
            fixture.ready = true;
            assertTrue(request(server, "state", "GET", "").endsWith("{\"ready\":true}"));
            assertTrue(request(server, "test.js", "GET", "").endsWith("// unique driver"));
            assertTrue(request(server, "page", "GET", "").contains("<script src=test.js>"));
        }
    }
    @Test public void serverEvidenceDistinguishesQueryRewriteAndOriginalScriptExecution() throws Exception {
        AdBlockTestFixture fixture = new AdBlockTestFixture("");
        try (ScriptTestServer server = new ScriptTestServer(fixture)) {
            assertTrue(request(server, "rewrite?track=1&keep=2", "GET", "").endsWith("track=1&keep=2"));
            assertTrue(request(server, "rewrite?keep=2", "GET", "").endsWith("keep=2"));
            assertEquals(2, fixture.hits("rewrite"));
            assertEquals(0, fixture.hits("redirect.js"));
            assertTrue(request(server, "redirect.js", "GET", "").endsWith("window.__originalAdScript=true;"));
            assertEquals(1, fixture.hits("redirect.js"));
            assertTrue(request(server, "allowed", "GET", "Origin: https://foreign.test\r\n").startsWith("HTTP/1.1 403"));
            assertEquals(0, fixture.hits("allowed"));
        }
    }
}
