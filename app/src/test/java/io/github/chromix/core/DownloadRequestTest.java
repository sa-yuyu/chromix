package io.github.chromix.core;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public final class DownloadRequestTest {
    @Test public void onlyNonemptyPrintableUserAgentsAreForwarded() {
        assertEquals("Fixture/1 Mobile", DownloadRequest.userAgent("  Fixture/1 Mobile  "));
        for (Object invalid : new Object[]{null, 42, "", "  ", "bad\r", "\ninvalid",
                "bad\tua", "bad\u007f", "x".repeat(1025)}) assertNull(DownloadRequest.userAgent(invalid));
    }

    @Test public void onlyReplayableWebGetRequestsAreTransferred() {
        assertEquals("https://files.test/a.zip?token=a%2Fb", DownloadRequest.address("https://files.test/a.zip?token=a%2Fb#section", "GET"));
        assertEquals("http://files.test/a", DownloadRequest.address("http://files.test/a", "get"));
        for (String method : new String[]{"POST", "HEAD", "PUT", "", null}) assertNull(DownloadRequest.address("https://files.test/a", method));
        for (String address : new String[]{"blob:https://files.test/id", "data:text/plain,a", "file:///sdcard/a", "content://files/a",
                "intent://files/a", "https://user:pass@files.test/a", "https:///missing", "https://files.test/a\r\nb", null}) {
            assertNull(DownloadRequest.address(address, "GET"));
        }
    }

    @Test public void storedTargetCannotContainIntentOrComponentInstructions() {
        assertEquals("", DownloadRequest.packageName(""));
        assertEquals("com.example.downloader", DownloadRequest.packageName("com.example.downloader"));
        for (String value : new String[]{"com.example/.Activity", "intent:#Intent;end", " com.example", "com.example\n", ".invalid", null}) {
            try { DownloadRequest.packageName(value); fail("Invalid target accepted: " + value); }
            catch (IllegalArgumentException expected) { }
        }
    }

    @Test public void resolvesContentDispositionFilenames() {
        assertEquals("LSPosed-v2.2.2-7954-release.zip", DownloadRequest.resolveFilename(
                "https://lsposed.zip/", "https://lsposed.zip/",
                "attachment; filename=\"LSPosed-v2.2.2-7954-release.zip\"", "application/zip"));
        assertEquals("中文+报告.zip", DownloadRequest.resolveFilename(
                "https://files.test/download?id=1", "https://files.test/download?id=1",
                "attachment; filename=\"fallback.zip\"; filename*=UTF-8''%E4%B8%AD%E6%96%87+%E6%8A%A5%E5%91%8A.zip",
                "application/zip"));
        assertEquals("café.txt", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/",
                "attachment; filename*=ISO-8859-1'fr'caf%E9.txt", "text/plain"));
        assertEquals("a;b _c_.zip", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/",
                "attachment; filename=\"a;b \\\"c\\\".zip\"", "application/zip"));
        assertEquals("unquoted.apk", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/",
                "attachment; filename=unquoted.apk; size=123", "application/vnd.android.package-archive"));
        // Recover raw UTF-8 bytes interpreted as ISO-8859-1 in HttpURLConnection headers.
        String mojibake = new String("安装包.apk".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);
        assertEquals("安装包.apk", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/",
                "attachment; filename=\"" + mojibake + "\"", null));
        // Recover non-standard percent-encoded plain filename.
        assertEquals("中文文件.zip", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/",
                "attachment; filename=\"%E4%B8%AD%E6%96%87%E6%96%87%E4%BB%B6.zip\"", null));
    }

    @Test public void previewsLocalFilenameHintsWithoutShowingArbitraryQueryValues() {
        assertEquals("README", DownloadRequest.previewFilename(java.net.URI.create("https://files.test/README")));
        assertEquals("报告.zip", DownloadRequest.previewFilename(java.net.URI.create(
                "https://files.test/download.php?token=secret&filename=%E6%8A%A5%E5%91%8A.zip")));
        assertEquals("guide.pdf", DownloadRequest.previewFilename(java.net.URI.create(
                "https://files.test/?response-content-disposition=attachment%3B%20filename%3Dguide.pdf")));
        assertEquals("", DownloadRequest.previewFilename(java.net.URI.create("https://files.test/download?id=secret")));
    }

    @Test public void fallsBackToRedirectUrlInitialUrlAndMimeExtension() {
        assertEquals("LSPosed-v2.2.2.zip", DownloadRequest.resolveFilename(
                "https://lsposed.zip/", "https://cdn.example.com/files/LSPosed-v2.2.2.zip?sig=abc", null, "application/zip"));
        assertEquals("a+b.zip", DownloadRequest.resolveFilename(
                "https://files.test/a+b.zip?token=secret", null, null, null));
        assertEquals("中文.apk", DownloadRequest.resolveFilename(
                "https://files.test/%E4%B8%AD%E6%96%87.apk", null, null, null));
        assertEquals("download.zip", DownloadRequest.resolveFilename(
                "https://lsposed.zip/", "https://lsposed.zip/", null, "application/zip; charset=binary"));
        assertEquals("getfile.apk", DownloadRequest.resolveFilename(
                "https://files.test/getfile?id=1", "https://files.test/getfile?id=1", null,
                "application/vnd.android.package-archive"));
        assertEquals("download", DownloadRequest.resolveFilename(
                "https://files.test/?name=secret", null, null, "application/octet-stream"));
        assertEquals("download", DownloadRequest.resolveFilename(
                "https://files.test/..", null, null, "text/html"));
        assertFalse(DownloadRequest.resolveFilename(
                "https://files.test/a.zip?name=private", null, null, null).contains("private"));
    }

    @Test public void resolvedFilenameCannotEscapeDownloadsOrExceedFilesystemLimit() {
        for (String path : new String[]{"%2F..%2Fsecret.apk", "%5Cevil.apk", "a%0Ab.txt", "%E2%80%AEevil.apk", "a%00.txt"}) {
            String name = DownloadRequest.resolveFilename("https://files.test/" + path, null, null, null);
            assertFalse(name.contains("/"));
            assertFalse(name.contains("\\"));
            assertFalse(name.startsWith("."));
            assertFalse(name.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT));
        }
        assertEquals("evil.apk", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/", "attachment; filename=\"../../evil.apk\"", null));
        assertEquals("app.apk", DownloadRequest.resolveFilename(
                "https://files.test/", "https://files.test/", "attachment; filename=\"C:\\\\dir\\\\app.apk\"", null));
        String name = DownloadRequest.resolveFilename("https://files.test/" + "中文😀".repeat(100) + ".zip", null, null, null);
        assertTrue(name.getBytes(StandardCharsets.UTF_8).length <= 200);
        assertTrue(name.endsWith(".zip"));
    }

    @Test public void systemDownloaderProbesHeadRedirectAndRangeGetFallback() throws Exception {
        AtomicInteger headCalls = new AtomicInteger();
        AtomicReference<String> rangeHeader = new AtomicReference<>();
        AtomicReference<String> rangeUserAgent = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))) {
            Thread loop = new Thread(() -> {
                while (!server.isClosed()) {
                    try (Socket client = server.accept()) {
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                        String requestLine = reader.readLine();
                        if (requestLine == null) continue;
                        String[] parts = requestLine.split(" ");
                        String method = parts[0];
                        String path = parts[1];
                        String line;
                        String range = null;
                        while ((line = reader.readLine()) != null && !line.isEmpty()) {
                            if (line.regionMatches(true, 0, "Range:", 0, 6)) range = line.substring(6).trim();
                            if ("/no-head".equals(path) && "GET".equals(method)
                                    && line.regionMatches(true, 0, "User-Agent:", 0, 11)) {
                                rangeUserAgent.set(line.substring(11).trim());
                            }
                        }
                        OutputStream out = client.getOutputStream();
                        String resp;
                        if ("/root".equals(path)) {
                            resp = "HTTP/1.1 200 OK\r\n"
                                    + "Content-Disposition: attachment; filename=\"LSPosed-v2.2.2-7954-release.zip\"\r\n"
                                    + "Content-Type: application/zip\r\n"
                                    + "Content-Length: 5942906\r\n"
                                    + "Connection: close\r\n\r\n";
                        } else if ("/redir".equals(path)) {
                            resp = "HTTP/1.1 302 Found\r\n"
                                    + "Location: /final/package.apk\r\n"
                                    + "Connection: close\r\n\r\n";
                        } else if ("/final/package.apk".equals(path)) {
                            resp = "HTTP/1.1 200 OK\r\n"
                                    + "Content-Type: application/vnd.android.package-archive\r\n"
                                    + "Content-Length: 1024\r\n"
                                    + "Connection: close\r\n\r\n";
                        } else if ("/no-head".equals(path) && "HEAD".equals(method)) {
                            headCalls.incrementAndGet();
                            resp = "HTTP/1.1 405 Method Not Allowed\r\nConnection: close\r\n\r\n";
                        } else if ("/no-head".equals(path)) {
                            rangeHeader.set(range);
                            resp = "HTTP/1.1 206 Partial Content\r\n"
                                    + "Content-Disposition: attachment; filename*=UTF-8''%E6%B5%8B%E8%AF%95.zip\r\n"
                                    + "Content-Type: application/zip\r\n"
                                    + "Content-Length: 1\r\n"
                                    + "Connection: close\r\n\r\nP";
                        } else {
                            resp = "HTTP/1.1 404 Not Found\r\nConnection: close\r\n\r\n";
                        }
                        out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                        out.flush();
                    } catch (Exception ignored) { }
                }
            }, "test-download-probe");
            loop.setDaemon(true);
            loop.start();

            String base = "http://127.0.0.1:" + server.getLocalPort();

            SystemDownloader.Metadata direct = SystemDownloader.probeMetadata(base + "/root", 2000, 2000, null);
            assertEquals("LSPosed-v2.2.2-7954-release.zip", DownloadRequest.resolveFilename(
                    base + "/root", direct.finalUrl(), direct.contentDisposition(), direct.contentType()));

            SystemDownloader.Metadata redir = SystemDownloader.probeMetadata(base + "/redir", 2000, 2000, null);
            assertEquals("package.apk", DownloadRequest.resolveFilename(
                    base + "/redir", redir.finalUrl(), redir.contentDisposition(), redir.contentType()));

            SystemDownloader.Metadata fallback = SystemDownloader.probeMetadata(base + "/no-head", 2000, 2000, "Fixture/1");
            assertEquals("Fixture/1", rangeUserAgent.get());
            assertEquals(1, headCalls.get());
            assertEquals("bytes=0-0", rangeHeader.get());
            assertEquals("测试.zip", DownloadRequest.resolveFilename(
                    base + "/no-head", fallback.finalUrl(), fallback.contentDisposition(), fallback.contentType()));
        }
    }

    @Test public void skipsMetadataProbeWhenUrlAlreadyHasExtension() {
        assertFalse(SystemDownloader.needsMetadataProbe("https://cdn.example.com/releases/app-1.2.apk"));
        assertFalse(SystemDownloader.needsMetadataProbe("https://cdn.example.com/archive.tar.gz?token=once"));
        assertTrue(SystemDownloader.needsMetadataProbe("https://files.example.com/download?id=42"));
        assertTrue(SystemDownloader.needsMetadataProbe("https://files.example.com/"));
    }
}
