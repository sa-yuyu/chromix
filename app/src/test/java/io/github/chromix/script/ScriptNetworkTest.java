package io.github.chromix.script;

import org.junit.Test;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public final class ScriptNetworkTest {
    private static final class Server implements AutoCloseable {
        final ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"));
        final ExecutorService executor = Executors.newCachedThreadPool();
        final List<byte[]> bodies = Collections.synchronizedList(new ArrayList<>());
        final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        final java.util.function.Function<String, String> response;
        Server(java.util.function.Function<String, String> response) throws Exception {
            this.response = response;
            executor.submit(() -> {
                while (!server.isClosed()) try {
                    Socket socket = server.accept(); executor.submit(() -> handle(socket));
                } catch (IOException ignored) { }
            });
        }
        void handle(Socket socket) {
            try (socket) {
                socket.setSoTimeout(2000);
                InputStream reader = socket.getInputStream();
                String line = line(reader), header; StringBuilder request = new StringBuilder(line).append('\n');
                int length = 0;
                while ((header = line(reader)) != null && !header.isEmpty()) {
                    request.append(header).append('\n');
                    if (header.toLowerCase(Locale.ROOT).startsWith("content-length:")) length = Integer.parseInt(header.substring(15).trim());
                }
                byte[] body = reader.readNBytes(length); bodies.add(body);
                request.append(new String(body, StandardCharsets.UTF_8));
                requests.add(request.toString());
                String output = response.apply(line);
                socket.getOutputStream().write(output.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) { }
        }
        private String line(InputStream input) throws IOException {
            ByteArrayOutputStream line = new ByteArrayOutputStream(); int ch;
            while ((ch = input.read()) != -1 && ch != '\n') if (ch != '\r') line.write(ch);
            return ch == -1 && line.size() == 0 ? null : line.toString(StandardCharsets.ISO_8859_1);
        }
        String url(String path) { return "http://127.0.0.1:" + server.getLocalPort() + path; }
        public void close() throws Exception { server.close(); executor.shutdownNow(); executor.awaitTermination(3, TimeUnit.SECONDS); }
    }
    private static String response(int status, String headers, String body) {
        return "HTTP/1.1 " + status + " Result\r\nConnection: close\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length
                + "\r\n" + headers + "\r\n" + body;
    }
    private UserScript script(String connect) {
        return UserScript.parse("// ==UserScript==\n// @name network\n// @match https://page.test/*\n"
                + connect + "\n// ==/UserScript==\nvoid 0;");
    }
    @Test public void connectUsesHostBoundariesAndRejectsNonWebTargets() {
        UserScript s = script("// @connect api.test\n// @connect self");
        assertTrue(ScriptNetwork.allowed(s, "https://page.test/", "http://page.test:99/path"));
        assertTrue(ScriptNetwork.allowed(s, "https://page.test/", "https://sub.api.test/data"));
        assertFalse(ScriptNetwork.allowed(s, "https://page.test/", "https://evilapi.test/"));
        assertFalse(ScriptNetwork.allowed(s, "https://page.test/", "file:///etc/passwd"));
        assertFalse(ScriptNetwork.allowed(s, "https://page.test/", "https://user:password@api.test/"));
    }
    @Test public void httpErrorsReturnResponsesAndTextBodiesAreSent() throws Exception {
        try (Server server = new Server(line -> response(404, "Content-Type: application/json; charset=utf-8\r\n", "{\"ok\":true}"))) {
            ScriptNetwork.Response response = ScriptNetwork.fetch(server.url("/data"), "POST", Map.of("X-Test", "hello"),
                    "body".getBytes(StandardCharsets.UTF_8), 1000, url -> true, new ScriptNetwork.Cancellation());
            assertEquals(404, response.status); assertEquals("{\"ok\":true}", response.text());
            assertEquals(server.url("/data"), response.url);
            assertTrue(server.requests.get(0).startsWith("POST /data")); assertTrue(server.requests.get(0).endsWith("body"));
        }
    }
    @Test public void http10WithoutKeepAliveDoesNotBreakTheNextPost() throws Exception {
        try (Server server = new Server(line -> line.contains("/empty")
                ? "HTTP/1.0 204 No Content\r\n\r\n" : "HTTP/1.0 200 OK\r\nContent-Length: 2\r\n\r\nok")) {
            for (String path : List.of("/first", "/empty", "/last")) {
                ScriptNetwork.Response result = ScriptNetwork.fetch(server.url(path), "POST", Map.of(),
                        path.getBytes(StandardCharsets.UTF_8), 2000, url -> true, new ScriptNetwork.Cancellation());
                assertEquals(path.equals("/empty") ? 204 : 200, result.status);
                assertEquals(path.equals("/empty") ? "" : "ok", result.text());
            }
            assertEquals(3, server.requests.size());
        }
    }
    @Test public void redirectsRecheckPermissionAndDoNotLeakCredentials() throws Exception {
        try (Server destination = new Server(line -> response(200, "", "ok"));
                Server origin = new Server(line -> response(302, "Location: " + destination.url("/target") + "\r\n", ""))) {
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(origin.url("/start"), "GET", Map.of(), null, 1000,
                    url -> url.startsWith(origin.url("/")), new ScriptNetwork.Cancellation()));
            assertEquals(0, destination.requests.size());
            ScriptNetwork.fetch(origin.url("/start"), "GET", Map.of("Authorization", "secret", "Cookie", "secret", "Cookie2", "secret"), null,
                    1000, url -> true, new ScriptNetwork.Cancellation());
            assertFalse(destination.requests.get(0).contains("secret"));
        }
    }
    @Test public void slowResponseKeepsLastPhaseAndRedirectHistory() throws Exception {
        try (Server server = new Server(line -> {
            if (line.contains("/start")) return response(302, "Location: /private\r\n", "");
            try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
            return response(200, "", "ok");
        })) {
            var cancel = new ScriptNetwork.Cancellation();
            cancel.timing = new ScriptNetwork.Timing();
            assertThrows(SocketTimeoutException.class, () -> ScriptNetwork.fetch(server.url("/start"), "GET",
                    Map.of(), null, 600, url -> true, cancel));
            String fields = cancel.timing.fields();
            assertTrue(fields, fields.contains("phase=waitHeaders calls=2 connects=2 reused=false"));
            assertTrue(fields.contains("tcpMs="));
            assertTrue(fields.contains("waitHeadersMs="));
            assertFalse(fields.contains("private"));
        }
    }

    @Test public void timeoutCancellationAndSizeLimitsAreEnforced() throws Exception {
        try (Server slow = new Server(line -> {
            try { Thread.sleep(200); } catch (InterruptedException ignored) { }
            return response(200, "", "ok");
        })) {
            assertThrows(SocketTimeoutException.class, () -> ScriptNetwork.fetch(slow.url("/slow"), "GET", Map.of(), null,
                    30, url -> true, new ScriptNetwork.Cancellation()));
            ScriptNetwork.Cancellation cancellation = new ScriptNetwork.Cancellation(); cancellation.abort();
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(slow.url("/abort"), "GET", Map.of(), null, 1000, url -> true, cancellation));
        }
        try (Server large = new Server(line -> response(200, "", "x".repeat(ScriptNetwork.MAX_BYTES + 1)))) {
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(large.url("/large"), "GET", Map.of(), null, 1000, url -> true, new ScriptNetwork.Cancellation()));
        }
    }
    @Test public void dependencyHashIsVerifiedAndUnknownAlgorithmsRejected() throws Exception {
        byte[] source = "abc".getBytes(StandardCharsets.UTF_8);
        ScriptDependencies.verify(source, "sha256=ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.verify(source, "sha256=bad"));
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.verify(source, "md5=bad"));
    }

    @Test public void streamedTransfersExceedXhrLimitAndReportProgress() throws Exception {
        String body = "d".repeat(1024 * 1024);
        try (Server server = new Server(line -> response(200, "", body)); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            List<Long> progress = new ArrayList<>();
            ScriptNetwork.Response result = ScriptNetwork.transfer(server.url("/download"), "GET", Map.of(), null,
                    3000, url -> true, new ScriptNetwork.Cancellation(), output, 2 * 1024 * 1024,
                    (loaded, total) -> { assertEquals(body.length(), total); progress.add(loaded); });
            assertEquals(200, result.status); assertNull(result.bytes); assertEquals(body.length(), output.size());
            assertEquals(Long.valueOf(body.length()), progress.get(progress.size() - 1));
        }
    }

    @Test public void dependenciesCanExceedXhrLimitWithoutRaisingXhrQuota() throws Exception {
        String body = "中😀".repeat(300000);
        try (Server server = new Server(line -> response(200, "", body))) {
            ScriptNetwork.Response downloaded = ScriptNetwork.fetch(server.url("/library"), "GET", Map.of(), null,
                    5000, url -> true, new ScriptNetwork.Cancellation(), ScriptDependencies.MAX_ITEM_BYTES);
            assertEquals(body, downloaded.text());
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(server.url("/xhr"), "GET", Map.of(), null,
                    5000, url -> true, new ScriptNetwork.Cancellation()));
            assertEquals(body, ScriptRemote.fetch(server.url("/script")));
        }
    }

    @Test public void streamedTransfersRejectTruncationAndCancelDuringWriting() throws Exception {
        try (Server server = new Server(line -> "HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: 100\r\n\r\nshort")) {
            assertThrows(IOException.class, () -> ScriptNetwork.transfer(server.url("/short"), "GET", Map.of(), null,
                    1000, url -> true, new ScriptNetwork.Cancellation(), new ByteArrayOutputStream(), 200, null));
        }
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        try (Server server = new Server(line -> response(200, "", "x".repeat(40000)))) {
            OutputStream output = new OutputStream() {
                @Override public void write(int value) { cancel.abort(); }
                @Override public void write(byte[] bytes, int offset, int length) { cancel.abort(); }
            };
            assertThrows(IOException.class, () -> ScriptNetwork.transfer(server.url("/cancel"), "GET", Map.of(), null,
                    2000, url -> true, cancel, output, 50000, null));
        }
    }
    @Test public void binaryRequestsAndObserverEventsPreserveBytesAndOrder() throws Exception {
        byte[] body = new byte[]{0, -1, 1, -128, 13, 10};
        List<String> events = new ArrayList<>();
        try (Server server = new Server(line -> response(200, "Content-Type: text/plain; charset=utf-8\r\n", "中文"))) {
            ScriptNetwork.Response result = ScriptNetwork.fetch(server.url("/binary"), "POST", Map.of("Content-Type", "application/octet-stream"),
                    body, 2000, url -> true, new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, new ScriptNetwork.Observer() {
                        @Override public void upload(long loaded, long total) { events.add("upload:" + loaded); assertEquals(body.length, total); }
                        @Override public void headers(ScriptNetwork.Response response) { events.add("headers"); assertEquals(200, response.status); assertNull(response.bytes); }
                        @Override public void progress(ScriptNetwork.Response response, long loaded, long total) {
                            events.add("progress"); assertEquals(response.bytes.length, loaded); assertEquals(6, total);
                            assertFalse(response.text(null, false).contains("�"));
                        }
                    });
            assertArrayEquals(body, server.bodies.get(0)); assertEquals("中文", result.text());
            assertEquals(6, result.loaded); assertEquals(6, result.total);
            assertEquals(List.of("upload:0", "upload:6", "headers"), events.subList(0, 3));
            assertEquals("progress", events.get(events.size() - 1));
        }
    }

    @Test public void progressDecodingOmitsIncompleteCharactersAndSupportsMimeOverride() {
        ScriptNetwork.Response response = new ScriptNetwork.Response(); response.mime = "text/plain; charset=utf-8";
        response.bytes = new byte[]{65, (byte) 0xe4, (byte) 0xb8};
        assertEquals("A", response.text(null, false)); assertEquals("A�", response.text());
        response.bytes = new byte[]{(byte) 0xe9};
        assertEquals("é", response.text("text/plain; charset=ISO-8859-1", true));
        assertEquals("", response.text(null, false));
    }

    @Test public void redirect307PreservesBodyAnd303SwitchesToGet() throws Exception {
        byte[] body = new byte[]{0, -1, 99};
        try (Server target = new Server(line -> response(200, "", "ok"));
                Server origin = new Server(line -> response(line.contains("/keep") ? 307 : 303,
                        "Location: " + target.url("/destination") + "\r\n", ""))) {
            for (String path : List.of("/keep", "/change")) ScriptNetwork.fetch(origin.url(path), "POST", Map.of(), body,
                    2000, url -> true, new ScriptNetwork.Cancellation());
            assertTrue(target.requests.get(0).startsWith("POST ")); assertArrayEquals(body, target.bodies.get(0));
            assertTrue(target.requests.get(1).startsWith("GET ")); assertEquals(0, target.bodies.get(1).length);
        }
    }

    @Test public void notModifiedLengthDescribesTheCachedRepresentationOnly() throws Exception {
        for (String length : List.of("", "Content-Length: 5\r\n", "Content-Length: 999999999\r\n")) {
            try (Server server = new Server(line -> "HTTP/1.1 304 Not Modified\r\nETag: \"v1\"\r\n"
                    + length + "Connection: close\r\n\r\n")) {
                ScriptNetwork.Response result = ScriptNetwork.fetch(server.url("/cached"), "GET",
                        Map.of("If-None-Match", "\"v1\""), null, 1500, url -> true, new ScriptNetwork.Cancellation());
                assertEquals(304, result.status);
                assertTrue(result.headers.contains("ETag: \"v1\""));
                assertEquals(0, result.loaded);
                assertEquals(0, result.bytes.length);
            }
        }
    }

    @Test public void headReportsHeadersWithoutInventingBodyProgress() throws Exception {
        List<String> events = new ArrayList<>();
        try (Server server = new Server(line -> "HTTP/1.1 200 OK\r\nContent-Length: 100\r\nConnection: close\r\n\r\n")) {
            ScriptNetwork.Response result = ScriptNetwork.fetch(server.url("/head"), "HEAD", Map.of(), null,
                    2000, url -> true, new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, new ScriptNetwork.Observer() {
                        @Override public void headers(ScriptNetwork.Response value) { events.add("headers"); }
                        @Override public void progress(ScriptNetwork.Response value, long loaded, long total) { events.add("progress"); }
                    });
            assertEquals(List.of("headers"), events); assertEquals(0, result.bytes.length);
        }
    }

    private static ScriptNetwork.Response authenticated(String url, Map<String, String> headers,
            ScriptNetwork.Authentication auth) throws IOException {
        return ScriptNetwork.fetch(url, "GET", headers, null, 3000, address -> true,
                new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, null, auth);
    }

    @Test public void patchUsesActualMethodAndReplaysBinaryBodyOn307() throws Exception {
        byte[] body = {0, -1, 42};
        try (Server destination = new Server(line -> response(200, "", "ok"));
                Server origin = new Server(line -> response(307, "Location: " + destination.url("/target") + "\r\n", ""))) {
            ScriptNetwork.fetch(origin.url("/patch"), "PATCH", Map.of("Content-Type", "application/octet-stream"),
                    body, 3000, url -> true, new ScriptNetwork.Cancellation());
            assertTrue(origin.requests.get(0).startsWith("PATCH /patch "));
            assertTrue(destination.requests.get(0).startsWith("PATCH /target "));
            assertArrayEquals(body, origin.bodies.get(0)); assertArrayEquals(body, destination.bodies.get(0));
            assertFalse(origin.requests.get(0).toLowerCase(Locale.ROOT).contains("x-http-method-override"));
        }
    }

    @Test public void basicCredentialsWaitForChallengeAndUseItsCharset() throws Exception {
        java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
        try (Server server = new Server(line -> count.getAndIncrement() == 0
                ? response(401, "WWW-Authenticate: Basic realm=\"test\", charset=\"UTF-8\"\r\n", "")
                : response(200, "", "ok"))) {
            assertEquals(200, authenticated(server.url("/private"), Map.of(),
                    new ScriptNetwork.Authentication("用户", "密码")).status);
            assertEquals(2, server.requests.size());
            assertFalse(server.requests.get(0).contains("Authorization:"));
            assertTrue(server.requests.get(1).contains("Authorization: Basic "
                    + Base64.getEncoder().encodeToString("用户:密码".getBytes(StandardCharsets.UTF_8))));
        }
    }

    @Test public void authenticationRetriesOnceAndDoesNotOverrideExplicitHeader() throws Exception {
        try (Server server = new Server(line -> response(401, "WWW-Authenticate: Basic realm=\"test\"\r\n", ""))) {
            ScriptNetwork.Authentication auth = new ScriptNetwork.Authentication("user", "wrong");
            assertEquals(401, authenticated(server.url("/private"), Map.of(), auth).status);
            assertEquals(2, server.requests.size());
            assertEquals(401, authenticated(server.url("/explicit"), Map.of("Authorization", "Bearer explicit"), auth).status);
            assertEquals(3, server.requests.size());
            assertTrue(server.requests.get(2).contains("Authorization: Bearer explicit"));
        }
    }

    @Test public void crossOriginChallengeCannotRecoverStrippedCredentials() throws Exception {
        try (Server target = new Server(line -> response(401, "WWW-Authenticate: Basic realm=\"other\"\r\n", ""));
                Server origin = new Server(line -> response(302, "Location: " + target.url("/private") + "\r\n", ""))) {
            assertEquals(401, authenticated(origin.url("/redirect"), Map.of(),
                    new ScriptNetwork.Authentication("user", "secret")).status);
            assertEquals(1, target.requests.size());
            assertFalse(target.requests.get(0).contains("Authorization:"));
        }
    }

    @Test public void cookieJarIsReconsultedAcrossRedirectsAndResponseHeadersStayPrivate() throws Exception {
        List<String> calls = new ArrayList<>();
        try (Server target = new Server(line -> response(200, "Set-Cookie: target=new; HttpOnly\r\nSet-Cookie2: hidden=yes\r\nX-Test: visible\r\n", "ok"));
                Server origin = new Server(line -> response(302, "Location: " + target.url("/target") + "\r\nSet-Cookie: origin=new\r\n", ""))) {
            ScriptNetwork.CookieAccess cookies = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) {
                    calls.add("load:" + url);
                    return url.equals(origin.url("/start")) ? "origin=old" : "target=old";
                }
                @Override public void save(String url, List<String> headers, long deadline) {
                    calls.add("save:" + url); assertEquals(1, headers.size());
                    assertEquals(url.equals(origin.url("/start")) ? "origin=new" : "target=new; HttpOnly", headers.get(0));
                }
            };
            ScriptNetwork.Response result = ScriptNetwork.fetch(origin.url("/start"), "GET", Map.of("Authorization", "private"), null,
                    3000, url -> true, new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, null, null, cookies);
            assertEquals(List.of("load:" + origin.url("/start"), "save:" + origin.url("/start"),
                    "load:" + target.url("/target"), "save:" + target.url("/target")), calls);
            assertTrue(origin.requests.get(0).contains("Cookie: origin=old"));
            assertTrue(target.requests.get(0).contains("Cookie: target=old"));
            assertFalse(target.requests.get(0).contains("origin=old"));
            assertFalse(target.requests.get(0).contains("private"));
            assertFalse(result.headers.toLowerCase(Locale.ROOT).contains("set-cookie"));
            assertTrue(result.headers.contains("X-Test: visible"));
        }
    }

    @Test public void explicitCookiesOverrideJarAndCookieFreeTransportDoesNotPersistResponses() throws Exception {
        try (Server server = new Server(line -> response(200, "Set-Cookie: server=value\r\n", "ok"))) {
            ScriptNetwork.CookieAccess cookies = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) { return "automatic=secret"; }
                @Override public void save(String url, List<String> headers, long deadline) { }
            };
            ScriptNetwork.fetch(server.url("/explicit"), "GET", Map.of("cookie", "explicit=value"), null,
                    3000, url -> true, new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, null, null, cookies);
            assertTrue(server.requests.get(0).contains("cookie: explicit=value"));
            assertFalse(server.requests.get(0).contains("automatic=secret"));
            for (int i = 0; i < 2; i++) {
                ScriptNetwork.Response result = ScriptNetwork.fetch(server.url("/anonymous"), "GET", Map.of(), null,
                        3000, url -> true, new ScriptNetwork.Cancellation());
                assertFalse(server.requests.get(i + 1).toLowerCase(Locale.ROOT).contains("\ncookie:"));
                assertFalse(result.headers.contains("server=value"));
            }
        }
    }

    @Test public void emptyCookieJarOmitsHeaderOnRedirect() throws Exception {
        try (Server target = new Server(line -> response(200, "", "ok"));
             Server origin = new Server(line -> response(302, "Location: " + target.url("/target") + "\r\n", ""))) {
            ScriptNetwork.CookieAccess jar = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) { return url.endsWith("/start") ? "a=b" : ""; }
                @Override public void save(String url, List<String> headers, long deadline) { }
            };
            ScriptNetwork.fetch(origin.url("/start"), "GET", Map.of(), null, 3000, url -> true,
                    new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, null, null, jar);
            assertTrue(origin.requests.get(0).contains("Cookie: a=b"));
            assertFalse(target.requests.get(0).toLowerCase(Locale.ROOT).contains("\ncookie:"));
        }
    }

    @Test public void cookiesRespectAuthorizationCancellationAndTotalDeadline() throws Exception {
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        try (Server server = new Server(line -> response(200, "", "ok"))) {
            ScriptNetwork.CookieAccess cookies = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) { reads.incrementAndGet(); cancel.abort(); return ""; }
                @Override public void save(String url, List<String> headers, long deadline) { fail("No response expected"); }
            };
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(server.url("/denied"), "GET", Map.of(), null,
                    3000, url -> false, cancel, ScriptNetwork.MAX_BYTES, null, null, cookies));
            assertEquals(0, reads.get());
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(server.url("/cancel"), "GET", Map.of(), null,
                    3000, url -> true, cancel, ScriptNetwork.MAX_BYTES, null, null, cookies));
            assertEquals(1, reads.get()); assertTrue(server.requests.isEmpty());
            ScriptNetwork.CookieAccess unavailable = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) throws IOException { throw new IOException("Cookie service unavailable"); }
                @Override public void save(String url, List<String> headers, long deadline) { fail("No response expected"); }
            };
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(server.url("/unavailable"), "GET", Map.of(), null,
                    3000, url -> true, new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, null, null, unavailable));
            ScriptNetwork.CookieAccess slow = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) {
                    try { Thread.sleep(40); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                    return "";
                }
                @Override public void save(String url, List<String> headers, long deadline) { fail("No response expected"); }
            };
            assertThrows(SocketTimeoutException.class, () -> ScriptNetwork.fetch(server.url("/deadline"), "GET", Map.of(), null,
                    10, url -> true, new ScriptNetwork.Cancellation(), ScriptNetwork.MAX_BYTES, null, null, slow));
            assertTrue(server.requests.isEmpty());
        }
    }

    @Test public void uploadReplaysIdenticalRangesAcrossRedirectsThenDropsBodyForGet() throws Exception {
        byte[] body = new byte[ScriptUpload.CHUNK_BYTES + 31];
        new Random(42).nextBytes(body);
        List<Integer> offsets = new ArrayList<>();
        ScriptUpload upload = ScriptUpload.streamed(body.length, (offset, length, reply) -> {
            int start = Math.toIntExact(offset);
            offsets.add(start);
            reply.accept(Base64.getEncoder().encodeToString(Arrays.copyOfRange(body, start, start + length)));
        });
        try (Server server = new Server(line -> line.startsWith("POST /start") ? response(307, "Location: /again\r\n", "")
                : line.startsWith("POST /again") ? response(308, "Location: /final\r\n", "")
                : line.startsWith("POST /final") ? response(303, "Location: /done\r\n", "")
                : response(200, "", "ok"))) {
            var result = ScriptNetwork.xhr(server.url("/start"), "POST", Map.of(), upload, 5000, url -> true,
                    new ScriptNetwork.Cancellation(), new ByteArrayOutputStream(), 1024, null, null, null);
            assertEquals(200, result.status);
            assertEquals(4, server.bodies.size());
            for (int i = 0; i < 3; i++) assertArrayEquals(body, server.bodies.get(i));
            assertTrue(server.requests.get(3).startsWith("GET /done"));
            assertEquals(0, server.bodies.get(3).length);
            assertEquals(Collections.nCopies(3, List.of(0, ScriptUpload.CHUNK_BYTES)).stream()
                    .flatMap(List::stream).toList(), offsets);
        }
    }

    @Test public void uploadRejectsMalformedChunksAndStopsOnCancelOrDeadline() throws Exception {
        var cancel = new ScriptNetwork.Cancellation();
        assertThrows(IllegalArgumentException.class, () -> ScriptUpload.streamed(ScriptBridgeWire.MAX_BODY_BYTES + 1,
                (offset, length, reply) -> fail()));
        for (String value : new String[] {null, "", "!!!!", "AQ=="}) {
            var upload = ScriptUpload.streamed(3, (offset, length, reply) -> reply.accept(value));
            var sink = new okio.Buffer();
            assertThrows(IOException.class, () -> upload.writeTo(sink, cancel, Long.MAX_VALUE, null));
            assertEquals(0, sink.size());
        }
        var stalled = ScriptUpload.streamed(1, (offset, length, reply) -> {});
        assertThrows(SocketTimeoutException.class, () -> stalled.writeTo(new okio.Buffer(), cancel,
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(40), null));
        var stopped = ScriptUpload.streamed(1, (offset, length, reply) -> cancel.abort());
        assertThrows(IOException.class, () -> stopped.writeTo(new okio.Buffer(), cancel, Long.MAX_VALUE, null));
    }

    @Test public void streamedPostDownloadUsesAuthenticationAndNewCookiesAfterChallenge() throws Exception {
        java.util.concurrent.atomic.AtomicInteger requests = new java.util.concurrent.atomic.AtomicInteger();
        Map<String, String> jar = new java.util.HashMap<>(); jar.put("value", "session=old");
        byte[] body = "download parameters".getBytes(StandardCharsets.UTF_8);
        try (Server server = new Server(line -> requests.getAndIncrement() == 0
                ? response(401, "WWW-Authenticate: Basic realm=\"download\"\r\nSet-Cookie: session=new\r\n", "")
                : response(200, "", "file")); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            ScriptNetwork.CookieAccess cookies = new ScriptNetwork.CookieAccess() {
                @Override public String load(String url, long deadline) { return jar.get("value"); }
                @Override public void save(String url, List<String> headers, long deadline) {
                    if (!headers.isEmpty()) jar.put("value", headers.get(0));
                }
            };
            ScriptNetwork.Response result = ScriptNetwork.transfer(server.url("/file"), "POST", Map.of(), body,
                    3000, url -> true, new ScriptNetwork.Cancellation(), output, 1024, null, null,
                    new ScriptNetwork.Authentication("user", "password"), cookies);
            assertEquals(200, result.status); assertEquals("file", output.toString(StandardCharsets.UTF_8));
            assertTrue(server.requests.get(0).contains("Cookie: session=old"));
            assertTrue(server.requests.get(1).contains("Cookie: session=new"));
            assertTrue(server.requests.get(1).contains("Authorization: Basic "));
            assertArrayEquals(body, server.bodies.get(1));
        }
    }

    @Test public void optionalImagesFollowRedirectsWithoutCookiesAndRejectHttpFailuresOrOversize() throws Exception {
        try (Server server = new Server(line -> line.contains("/large")
                ? response(200, "", "x".repeat(ScriptImageSource.MAX_BYTES + 1))
                : line.contains("/missing") ? response(404, "", "missing") : response(200, "Set-Cookie: session=private\r\n", "image"));
                Server origin = new Server(line -> response(302, "Location: " + server.url("/image") + "\r\nSet-Cookie: session=secret\r\n", ""))) {
            assertArrayEquals("image".getBytes(StandardCharsets.UTF_8),
                    ScriptImageSource.read(origin.url("/start"), new ScriptNetwork.Cancellation()));
            assertFalse(server.requests.get(0).contains("session="));
            assertFalse(server.requests.get(0).contains("Authorization:"));
            ScriptImageSource.read(server.url("/again"), new ScriptNetwork.Cancellation());
            assertFalse(server.requests.get(1).contains("session="));
            assertThrows(IOException.class, () -> ScriptImageSource.read(server.url("/missing"), new ScriptNetwork.Cancellation()));
            assertThrows(IOException.class, () -> ScriptImageSource.read(server.url("/large"), new ScriptNetwork.Cancellation()));
        }
    }

    @Test public void nonBasicChallengeIsReturnedWithoutRetry() throws Exception {
        try (Server server = new Server(line -> response(401, "WWW-Authenticate: Digest realm=\"test\", nonce=\"abc\"\r\n", ""))) {
            assertEquals(401, authenticated(server.url("/digest"), Map.of(),
                    new ScriptNetwork.Authentication("user", "secret")).status);
            assertEquals(1, server.requests.size());
        }
    }

    @Test public void inlineXhrHonorsSizeAndCancellationWithoutUsingNetwork() throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        var cancel = new ScriptNetwork.Cancellation();
        var response = ScriptNetwork.xhr("data:text/plain,%C3%A9+#fragment", "GET", Map.of(), null, 0,
                url -> { throw new AssertionError("network access"); }, cancel, bytes, 3, null, null, null);
        assertEquals(200, response.status);
        assertEquals(3, response.loaded);
        assertEquals("é+", bytes.toString("UTF-8"));
        assertThrows(IOException.class, () -> ScriptNetwork.xhr("data:,abcd", "GET", Map.of(), null, 0,
                url -> false, cancel, bytes, 3, null, null, null));
        cancel.abort();
        assertThrows(IOException.class, () -> ScriptNetwork.xhr("data:,x", "GET", Map.of(), null, 0,
                url -> false, cancel, bytes, 3, null, null, null));
        assertEquals(3, bytes.size());
    }

    @Test public void xhrFollowsTwentyRedirectsAndChecksScopeOnEveryHop() throws Exception {
        try (Server server = new Server(line -> {
            int left = Integer.parseInt(line.split(" ")[1].substring(1));
            return left == 0 ? response(200, "", "done") : response(302, "Location: /" + (left - 1) + "\r\n", "");
        })) {
            List<String> checked = new ArrayList<>();
            var result = ScriptNetwork.xhr(server.url("/20"), "GET", Map.of(), null, 5000, checked::add,
                    new ScriptNetwork.Cancellation(), OutputStream.nullOutputStream(), 64, null, null, null);
            assertEquals(server.url("/0"), result.url);
            assertEquals(21, server.requests.size());
            for (int i = 0; i <= 20; i++) assertEquals(server.url("/" + (20 - i)), checked.get(i));

            server.requests.clear();
            assertThrows(IOException.class, () -> ScriptNetwork.xhr(server.url("/21"), "GET", Map.of(), null,
                    5000, url -> true, new ScriptNetwork.Cancellation(), OutputStream.nullOutputStream(), 64, null, null, null));
            assertEquals(21, server.requests.size());
            assertTrue(server.requests.get(20).startsWith("GET /1 "));

            server.requests.clear();
            assertThrows(IOException.class, () -> ScriptNetwork.transfer(server.url("/6"), "GET", Map.of(), null,
                    5000, url -> true, new ScriptNetwork.Cancellation(), OutputStream.nullOutputStream(), 64, null));
            assertEquals(6, server.requests.size());
        }
    }

    @Test public void redirectsFollowOnceAndRecheckScopeBeforeConnecting() throws Exception {
        try (Server destination = new Server(line -> response(200, "", "dest"));
                Server origin = new Server(line -> response(302, "Location: " + destination.url("/target") + "\r\n", "moved"))) {
            String start = origin.url("/start");
            assertThrows(IOException.class, () -> ScriptNetwork.fetch(start, "GET", Map.of(), null,
                    1000, start::equals, new ScriptNetwork.Cancellation()));
            assertEquals(0, destination.requests.size());
            ScriptNetwork.Response result = ScriptNetwork.fetch(start, "GET", Map.of(), null,
                    1000, url -> true, new ScriptNetwork.Cancellation());
            assertEquals(200, result.status);
            assertEquals(destination.url("/target"), result.url);
            assertEquals("dest", result.text());
            assertEquals(1, destination.requests.size());
        }
    }

    @Test public void xhrAndDownloadStripFragmentsOnInitialUrlAndRedirects() throws Exception {
        try (Server server = new Server(line -> line.startsWith("GET /start ")
                ? response(302, "Location: /final?x=1#redirect-frag\r\n", "")
                : response(200, "", "ok"))) {
            var xhrResult = ScriptNetwork.xhr(server.url("/start#initial-frag"),
                    "GET", Map.of(), null, 5000, url -> true, new ScriptNetwork.Cancellation(),
                    OutputStream.nullOutputStream(), 64, null, null, null);
            assertEquals(200, xhrResult.status);
            assertEquals(server.url("/final?x=1"), xhrResult.url);
            assertFalse(server.requests.get(0).contains("#"));
            assertFalse(server.requests.get(1).contains("#"));
            assertTrue(server.requests.get(0).startsWith("GET /start "));
            assertTrue(server.requests.get(1).startsWith("GET /final?x=1 "));

            server.requests.clear();
            var dlResult = ScriptNetwork.download(server.url("/start#dl-frag"),
                    "GET", Map.of(), null, 5000, url -> true, new ScriptNetwork.Cancellation(),
                    OutputStream.nullOutputStream(), 64, null, null, null, null);
            assertEquals(200, dlResult.status);
            assertEquals(server.url("/final?x=1"), dlResult.url);
            assertFalse(server.requests.get(0).contains("#"));
            assertFalse(server.requests.get(1).contains("#"));
        }
    }
}
