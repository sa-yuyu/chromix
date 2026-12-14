package io.github.chromix.script;

import io.github.chromix.selftest.SelfTestServer;
import io.github.chromix.core.SelfTestUrls;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptTestServerTest {
    private String request(SelfTestServer server, String request) throws Exception {
        URI root = URI.create(server.root);
        try (Socket socket = new Socket(root.getHost(), root.getPort())) {
            socket.setSoTimeout(4000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] bytes = new byte[1024]; int count;
            while ((count = socket.getInputStream().read(bytes)) != -1) output.write(bytes, 0, count);
            return output.toString(StandardCharsets.UTF_8.name());
        }
    }
    private String get(SelfTestServer server, String path) throws Exception {
        return request(server, "GET " + path + " HTTP/1.1\r\nHost: " + URI.create(server.root).getAuthority() + "\r\n\r\n");
    }
    @Test public void fixtureHasAnUnpredictableScopeAndCannotReceiveResultsOrReadFiles() throws Exception {
        try (SelfTestServer server = new SelfTestServer()) {
            assertTrue(server.owns(server.root + "suite?phase=2#fragment"));
            assertFalse(server.owns(server.root.replace("127.0.0.1", "localhost") + "suite"));
            assertFalse(server.owns(server.root.replace("http://", "http://user@") + "suite"));
            assertFalse(server.owns(server.origin + SelfTestUrls.PREFIX + "other/suite"));
            assertFalse(SelfTestUrls.reserved("https://example.test" + server.path));
            assertTrue(get(server, "/wrong-token/json").startsWith("HTTP/1.1 404"));
            assertTrue(get(server, server.path + "../secret").startsWith("HTTP/1.1 404"));
            assertTrue(get(server, server.path + "report").startsWith("HTTP/1.1 404"));
            String result = get(server, server.path + "json");
            assertTrue(result.startsWith("HTTP/1.1 200")); assertTrue(result.endsWith("{\"ok\":true,\"source\":\"builtin\"}"));
            assertTrue(result.contains("Cache-Control: no-store"));
        }
    }
    @Test public void foreignOriginAndHostAreRejectedAndUnicodeBodyIsPreserved() throws Exception {
        try (SelfTestServer server = new SelfTestServer()) {
            String host = URI.create(server.root).getAuthority();
            assertTrue(request(server, "GET " + server.path + "json HTTP/1.1\r\nHost: evil.example\r\n\r\n").startsWith("HTTP/1.1 400"));
            assertTrue(request(server, "GET " + server.path + "json HTTP/1.1\r\nHost: " + host
                    + "\r\nOrigin: https://evil.example\r\n\r\n").startsWith("HTTP/1.1 403"));
            String body = "正文 中文 😀";
            String response = request(server, "PATCH " + server.path + "echo HTTP/1.1\r\nHost: " + host
                    + "\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + body);
            assertTrue(response.startsWith("HTTP/1.1 200")); assertTrue(response.endsWith(body));
            assertTrue(request(server, "POST " + server.path + "echo HTTP/1.1\r\nHost: " + host
                    + "\r\nContent-Length: 65537\r\n\r\n").startsWith("HTTP/1.1 413"));
        }
    }
    @Test public void readinessAndShutdownDoNotDependOnAdb() throws Exception {
        SelfTestServer server = new SelfTestServer(); int port = URI.create(server.root).getPort();
        try {
            assertTrue(get(server, server.path + "state").endsWith("{\"ready\":false}"));
            server.ready = true; assertTrue(get(server, server.path + "state").endsWith("{\"ready\":true}"));
        } finally { server.close(); }
        server.close();
        // On the JVM, close can defer releasing the native listener until accept unwinds.
        long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
        for (;;) {
            try (Socket probe = new Socket()) { probe.connect(new InetSocketAddress("127.0.0.1", port), 200); }
            catch (ConnectException expected) { break; }
            if (System.nanoTime() >= deadline) fail("Server still listening after close");
            Thread.sleep(10);
        }
    }
    @Test public void strictCspFixtureDoesNotAllowInlineOrEval() throws Exception {
        try (SelfTestServer server = new SelfTestServer()) {
            String response = get(server, server.path + "csp");
            String headers = response.substring(0, response.indexOf("\r\n\r\n"));
            assertTrue(headers.contains("script-src 'self'; style-src 'none'"));
            assertFalse(headers.contains("unsafe-inline")); assertFalse(headers.contains("unsafe-eval"));
            assertTrue(response.contains("src=csp-site.js"));
            assertTrue(get(server, server.path + "csp-site.js").contains("dataset.siteRan='yes'"));
            assertTrue(get(server, server.path + "tab").startsWith("HTTP/1.1 200"));
        }
    }
    @Test public void servedDocumentsHaveDistinctGenerationsAndNestedFramesPreserveThem() throws Exception {
        try (SelfTestServer server = new SelfTestServer()) {
            String first = get(server, server.path + "suite"), second = get(server, server.path + "suite?phase=2");
            java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("data-frame-generation=\"([0-9a-f-]{36})\"");
            var a = pattern.matcher(first); var b = pattern.matcher(second);
            assertTrue(a.find()); assertTrue(b.find()); assertNotEquals(a.group(1), b.group(1));
            assertTrue(first.contains("case=cross&amp;generation=" + a.group(1)));
            String child = get(server, server.path + "frame?case=cross&generation=" + a.group(1));
            assertTrue(child.contains("case=nested&amp;generation=" + a.group(1)));
            String invalid = get(server, server.path + "frame?case=cross&generation=%22%3E%3Cscript%3E");
            assertFalse(invalid.contains("%22"));
        }
    }
}
