package io.github.chromix.script;

import org.junit.Test;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public final class ScriptRemoteTest {
    private static String source(String version, String extra) {
        return "// ==UserScript==\n// @name remote\n// @namespace tests\n// @version " + version
                + "\n// @match https://example.test/*\n" + extra + "// ==/UserScript==\nvoid 0;";
    }

    @Test public void naturalVersionsDoNotOfferDowngradesOrEquivalentZeros() {
        for (String[] pair : new String[][]{{"1.10", "1.9"}, {"2026.11.22", "2026.9.30"},
                {"1.0", "1.0-beta.2"}, {"1.0-rc2", "1.0-rc1"}, {"1.0beta", "1.0alpha"},
                {"999999999999999999999", "12"}}) {
            assertTrue(ScriptVersion.compare(pair[0], pair[1]) > 0);
            assertTrue(ScriptVersion.compare(pair[1], pair[0]) < 0);
        }
        assertEquals(0, ScriptVersion.compare("v1.0+build", "1.0.0"));
    }

    @Test public void dateVersionsKeepMonthAndDayAheadOfPrereleaseLabels() throws Exception {
        String origin = "https://example.com/date.user.js";
        UserScript installed = UserScript.parse(source("2025-12-31", ""));
        for (String version : new String[]{"2025.01.01", "2025.12.31", "2025-12-31-beta"}) {
            ScriptRemote remote = new ScriptRemote(url -> source(version, ""));
            assertFalse(version, remote.check(installed, origin).available());
            assertThrows(IllegalArgumentException.class, () -> remote.downloadUpdate(installed,
                    new ScriptRemote.Check(version, origin, "")));
        }
        ScriptRemote release = new ScriptRemote(url -> source("2025-12-31", ""));
        for (String version : new String[]{"2025.1.1", "2025-12-31-beta"}) {
            UserScript old = UserScript.parse(source(version, ""));
            ScriptRemote.Check offer = release.check(old, origin);
            assertTrue(version, offer.available());
            assertEquals("2025-12-31", release.downloadUpdate(old, offer).version);
        }
        assertEquals(0, ScriptVersion.compare("v2025-1-9+build", "2025.01.09"));
        assertTrue(ScriptVersion.compare("2025-12-31-rc10", "2025.12.31-rc2") > 0);
        assertTrue(ScriptVersion.compare("1.2.3", "1.2.3-1") > 0);
    }

    @Test public void checksMetadataThenDownloadsCodeFromInstalledEndpoint() throws Exception {
        UserScript old = UserScript.parse(source("1.0", "// @updateURL https://example.test/s.meta.js\n"
                + "// @downloadURL https://example.test/s.user.js\n"));
        java.util.List<String> requests = new java.util.ArrayList<>();
        ScriptRemote remote = new ScriptRemote(url -> {
            requests.add(url);
            return url.endsWith("meta.js") ? source("2.0", "").replace("// @match https://example.test/*\n", "") : source("2.0", "");
        });
        ScriptRemote.Check check = remote.check(old, "https://example.test/origin");
        assertTrue(check.available()); assertEquals(1, requests.size());
        assertTrue(requests.get(0).endsWith("meta.js"));
        assertEquals("2.0", remote.downloadUpdate(old, check).version);
        assertTrue(requests.get(1).endsWith("user.js"));
    }

    @Test public void usesImportOriginAndSkipsExplicitOptOutOrMissingSource() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        ScriptRemote remote = new ScriptRemote(url -> { calls.incrementAndGet(); return source("1.0", ""); });
        assertEquals("未提供更新来源", remote.check(UserScript.parse(source("1", "")), "").message);
        assertFalse(remote.check(UserScript.parse(source("1", "// @updateURL none\n")), "https://x.test/s").available());
        assertEquals(0, calls.get());
        assertFalse(remote.check(UserScript.parse(source("1", "")), "https://x.test/s").available());
        assertEquals(1, calls.get());
    }

    @Test public void rejectsWrongIdentityAndStaleDownloadWithoutInstalling() throws Exception {
        UserScript old = UserScript.parse(source("1.0", ""));
        ScriptRemote remote = new ScriptRemote(url -> source("2.0", "").replace("@namespace tests", "@namespace other"));
        assertThrows(IllegalArgumentException.class, () -> remote.check(old, "https://x.test/s"));
        ScriptRemote stale = new ScriptRemote(url -> source("1.5", ""));
        assertThrows(IllegalArgumentException.class, () -> stale.downloadUpdate(old,
                new ScriptRemote.Check("2.0", "https://x.test/s", "")));
        assertThrows(IllegalArgumentException.class, () -> new ScriptRemote(url -> "<html>login</html>").download("https://x.test/s"));
    }

    @Test public void explicitReinstallFetchesFullSourceEvenWhenVersionHasNotChanged() throws Exception {
        String address = "https://example.test/s.user.js";
        UserScript installed = UserScript.parse(source("1.0", "// @downloadURL " + address + "\n"));
        java.util.List<String> requests = new java.util.ArrayList<>();
        String replacement = source("1.0", "") + "\n// same version, changed code";
        ScriptRemote remote = new ScriptRemote(url -> { requests.add(url); return replacement; });
        assertFalse(remote.check(installed, "").available());
        assertEquals(replacement, remote.downloadReplacement(installed, ScriptRemote.replacementUrl(installed, "")).source);
        assertEquals(java.util.List.of(address, address), requests);
        assertThrows(IllegalArgumentException.class, () -> remote.downloadUpdate(installed,
                new ScriptRemote.Check("2.0", address, "")));
    }

    @Test public void explicitReinstallUsesDownloadOriginOrDerivedSourceWithoutMetadataFetch() {
        String origin = "https://example.test/origin.user.js", download = "https://example.test/s.user.js";
        assertEquals(download, ScriptRemote.replacementUrl(UserScript.parse(source("1", "// @downloadURL " + download + "\n")), origin));
        assertEquals(origin, ScriptRemote.replacementUrl(UserScript.parse(source("1", "")), origin));
        assertEquals(download, ScriptRemote.replacementUrl(UserScript.parse(source("1", "// @updateURL https://example.test/s.meta.js\n")), ""));
        assertThrows(IllegalArgumentException.class, () -> ScriptRemote.replacementUrl(UserScript.parse(source("1", "")), ""));
        for (String extra : new String[]{"// @updateURL none\n", "// @downloadURL none\n",
                "// @downloadURL file:///tmp/script\n", "// @downloadURL " + download + "\n// @downloadURL " + origin + "\n"}) {
            assertThrows(IllegalArgumentException.class, () -> ScriptRemote.replacementUrl(UserScript.parse(source("1", extra)), origin));
        }
    }

    @Test public void explicitReinstallAcceptsSourceVersionButRejectsWrongIdentityAndInvalidCode() throws Exception {
        UserScript installed = UserScript.parse(source("2", ""));
        String address = "https://example.test/s.user.js";
        for (String replacement : new String[]{source("1", ""), source("2", "").replace("// @version 2\n", "")}) {
            assertEquals(replacement, new ScriptRemote(url -> replacement).downloadReplacement(installed, address).source);
        }
        for (String invalid : new String[]{source("2", "").replace("@name remote", "@name other"),
                source("2", "").replace("@namespace tests", "@namespace other"), "<html>login</html>"}) {
            assertThrows(IllegalArgumentException.class, () -> new ScriptRemote(url -> invalid).downloadReplacement(installed, address));
        }
    }

    @Test public void rejectsNonWebAndCredentialUrls() {
        for (String url : new String[]{"file:///tmp/script", "javascript:alert(1)", "https://a:b@x.test/s", "https://x.test/s#x", "x.test/s", "http://x.test:99999/s"}) {
            assertThrows(IllegalArgumentException.class, () -> ScriptRemote.url(url));
        }
        assertEquals("http://127.0.0.1:8765/s?version=1", ScriptRemote.url(" http://127.0.0.1:8765/s?version=1 "));
    }

    @Test public void networkRedirectStatusSizeEncodingAndLoopsAreBounded() throws Exception {
        java.net.ServerSocket server = new java.net.ServerSocket(0, 0, java.net.InetAddress.getLoopbackAddress());
        java.util.concurrent.ExecutorService worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        worker.submit(() -> {
            while (!server.isClosed()) {
                try (java.net.Socket client = server.accept()) {
                    client.setSoTimeout(2000);
                    java.io.BufferedReader input = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    String route = input.readLine().split(" ")[1], line;
                    while ((line = input.readLine()) != null && !line.isEmpty()) { }
                    byte[] body = ("\uFEFF" + source("2", "")).getBytes(StandardCharsets.UTF_8);
                    String status = "200 OK", extra = "";
                    if (route.equals("/redirect") || route.equals("/loop")) {
                        status = "302 Found"; extra = "Location: " + (route.equals("/loop") ? "/loop" : "/script") + "\r\n"; body = new byte[0];
                    } else if (route.equals("/missing")) { status = "404 Not Found"; body = new byte[0]; }
                    else if (route.equals("/bad")) body = new byte[]{(byte) 0xc3, 0x28};
                    else if (route.equals("/huge")) body = new byte[UserScript.MAX_BYTES + 1];
                    client.getOutputStream().write(("HTTP/1.1 " + status + "\r\nConnection: close\r\n" + extra + "\r\n").getBytes(StandardCharsets.US_ASCII));
                    client.getOutputStream().write(body);
                } catch (IOException closedOrEarlyDisconnect) { /* Client may reject a response before reading its body. */ }
            }
        });
        String base = "http://127.0.0.1:" + server.getLocalPort();
        try {
            assertEquals("2", new ScriptRemote().download(base + "/redirect").version);
            for (String route : new String[]{"/missing", "/loop", "/bad", "/huge"}) {
                assertThrows(IOException.class, () -> ScriptRemote.fetch(base + route));
            }
        } finally { server.close(); worker.shutdownNow(); }
    }
}
