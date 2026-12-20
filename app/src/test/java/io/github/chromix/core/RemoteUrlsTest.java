// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import static org.junit.Assert.*;
import org.junit.Test;

public final class RemoteUrlsTest {
    @Test public void pageFragmentsDoNotRelaxDirectLinkChecks() {
        String page = "HTTPS://Example.TEST:443/path#section";
        assertEquals("example.test", RemoteUrls.site(page));
        for (String url : new String[]{page, "http://example.test:0/", "https://example.test:65536/"}) {
            try { RemoteUrls.httpUrl(url); fail("Invalid direct link accepted"); }
            catch (IllegalArgumentException expected) { }
        }
        assertNull(RemoteUrls.webUri("https://user@example.test/"));
        assertNull(RemoteUrls.webUri("file:///example.test"));
        assertEquals("", RemoteUrls.site(null));
    }

    @Test public void originNormalizesOnlyDefaultPorts() {
        assertTrue(RemoteUrls.sameOrigin("HTTPS://Example.TEST/a", "https://example.test:443/b#c"));
        assertTrue(RemoteUrls.sameOrigin("http://example.test:80/", "http://example.test/"));
        assertFalse(RemoteUrls.sameOrigin("http://example.test:443/", "https://example.test/"));
        assertFalse(RemoteUrls.sameOrigin("https://example.test:8443/", "https://example.test/"));
        assertFalse(RemoteUrls.sameOrigin("https://example.test/", "https://sub.example.test/"));
        assertFalse(RemoteUrls.sameOrigin(null, null));
    }

    @Test public void rejectsInvalidPortsOnBothPaths() {
        for (String port : new String[]{"", "65536", "0"}) {
            String value = "https://[::1]:" + port + "/";
            org.junit.Assert.assertNull(RemoteUrls.webUri(value));
            org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> RemoteUrls.httpUrl(value));
        }
        org.junit.Assert.assertNotNull(RemoteUrls.webUri("https://[::1]:65535/#page"));
        org.junit.Assert.assertEquals("", ModuleLog.safeUrl(null));
    }

    @Test public void httpRequestUrlStripsFragmentAndRejectsInvalidUrls() {
        assertEquals("https://example.test/path?a=1", RemoteUrls.httpRequestUrl(" https://example.test/path?a=1#section "));
        assertEquals("https://example.test/path", RemoteUrls.httpRequestUrl("https://example.test/path#"));
        assertEquals("https://example.test/path", RemoteUrls.httpRequestUrl("https://example.test/path#a#b"));
        String longQuery = "https://example.test/s?" + "k=v&".repeat(1500) + "end=1#frag";
        assertTrue(longQuery.length() > 4096);
        assertEquals(longQuery.substring(0, longQuery.indexOf('#')), RemoteUrls.httpRequestUrl(longQuery));
        for (String bad : new String[]{
                null,
                "file:///etc/passwd",
                "javascript:alert(1)",
                "https://user:pass@example.test/path#frag",
                "https://example.test:0/#frag",
                "https://example.test:65536/#frag",
                "https://example.test/\r\n#frag",
                "https://example.test/?" + "a".repeat(65536)}) {
            assertThrows(IllegalArgumentException.class, () -> RemoteUrls.httpRequestUrl(bad));
        }
    }

    @Test public void navigationUrlPreservesFragmentAndRejectsInvalidUrls() {
        assertEquals("https://example.test/path?a=1#section",
                RemoteUrls.navigationUrl(" https://example.test/path?a=1#section "));
        String longPage = "https://example.test/p?" + "k=v&".repeat(1500) + "end=1#section";
        assertTrue(longPage.length() > 4096);
        assertEquals(longPage, RemoteUrls.navigationUrl(longPage));
        for (String bad : new String[]{
                null,
                "file:///etc/passwd#top",
                "javascript:alert(1)#x",
                "https://user@example.test/path#frag",
                "https://example.test:0/#frag",
                "https://example.test:65536/#frag",
                "https://example.test/\n#frag",
                "https://example.test/?" + "a".repeat(65536)}) {
            assertThrows(IllegalArgumentException.class, () -> RemoteUrls.navigationUrl(bad));
        }
    }
}
