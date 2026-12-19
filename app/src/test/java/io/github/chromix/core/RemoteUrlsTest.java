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
}
