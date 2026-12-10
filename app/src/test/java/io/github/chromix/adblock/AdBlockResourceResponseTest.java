package io.github.chromix.adblock;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockResourceResponseTest {
    private final byte[] content = "0123456789".getBytes(StandardCharsets.US_ASCII);
    private AdBlockResourceResponse.Response get(String range) {
        return AdBlockResourceResponse.create("video/mp4", content, "GET", "", range, "");
    }
    private String body(AdBlockResourceResponse.Response response) {
        return new String(Base64.getDecoder().decode(response.body()), StandardCharsets.US_ASCII);
    }
    @Test public void fullResponseHasExactLengthAndNoRemoteState() {
        var response = get("");
        assertEquals(200, response.status()); assertEquals("0123456789", body(response));
        assertEquals("10", response.headers().get("Content-Length"));
        assertEquals("no-store", response.headers().get("Cache-Control"));
        assertEquals("nosniff", response.headers().get("X-Content-Type-Options"));
        assertFalse(response.headers().containsKey("Content-Range"));
        assertFalse(response.headers().containsKey("Set-Cookie"));
    }
    @Test public void boundedOpenEndedAndSuffixRangesServeOnlySelectedBytes() {
        var partial = get("bytes=2-4");
        assertEquals(206, partial.status()); assertEquals("234", body(partial));
        assertEquals("3", partial.headers().get("Content-Length"));
        assertEquals("bytes 2-4/10", partial.headers().get("Content-Range"));
        assertEquals("789", body(get("bytes=7-")));
        assertEquals("89", body(get("bytes=-2")));
        assertEquals("0123456789", body(get("bytes=-999999999999999999999999999999")));
        assertEquals("9", body(get("bytes=9-999999999999999999999999999999")));
    }
    @Test public void unsatisfiableRangesHave416AndNoBody() {
        for (String range : new String[]{"bytes=10-", "bytes=-0", "bytes=99999999999999999999999999999-"}) {
            var response = get(range);
            assertEquals(416, response.status()); assertEquals("", response.body());
            assertEquals("0", response.headers().get("Content-Length"));
            assertEquals("bytes */10", response.headers().get("Content-Range"));
        }
        assertEquals(416, AdBlockResourceResponse.create("text/plain", new byte[0], "GET", "", "bytes=0-", "").status());
    }
    @Test public void invalidMultipartAndOversizedRangesUseCompleteRepresentation() {
        for (String range : new String[]{"bytes=4-2", "bytes=-", "bytes=+1-2", "items=0-1", "bytes=0-1,4-5", "bytes=" + "1".repeat(300) + "-"}) {
            assertEquals(200, get(range).status()); assertEquals("0123456789", body(get(range)));
        }
    }
    @Test public void headIgnoresRangeAndKeepsFullContentLength() {
        var head = AdBlockResourceResponse.create("video/mp4", content, "HEAD", "", "bytes=1-2", "");
        assertEquals(200, head.status()); assertEquals("", head.body());
        assertEquals("10", head.headers().get("Content-Length"));
        assertFalse(head.headers().containsKey("Content-Range"));
    }
    @Test public void ifRangeWithoutMatchingValidatorReturnsFullBody() {
        var response = AdBlockResourceResponse.create("video/mp4", content, "GET", "", "bytes=1-2", "\"old-server-etag\"");
        assertEquals(200, response.status()); assertEquals("0123456789", body(response));
    }
    @Test public void corsOnlyEchoesProvidedOriginAndExposesRangeMetadata() {
        var response = AdBlockResourceResponse.create("video/mp4", content, "GET", "https://site.test", "bytes=1-2", "");
        assertEquals("https://site.test", response.headers().get("Access-Control-Allow-Origin"));
        assertEquals("true", response.headers().get("Access-Control-Allow-Credentials"));
        assertEquals("Origin", response.headers().get("Vary"));
        assertTrue(response.headers().get("Access-Control-Expose-Headers").contains("Content-Range"));
        assertFalse(get("").headers().containsKey("Access-Control-Allow-Origin"));
    }
    @Test public void coreAdBlockResourcesPreloadAndReturnCachedInstances() throws Exception {
        AdBlockEngine.preloadCoreResources();
        for (String name : new String[]{"page.js", "cosmetic-runtime.js", "element-picker.js", "scriptlet-bootstrap.js"}) {
            String first = AdBlockEngine.resource(name);
            assertNotNull(first);
            assertFalse(first.isEmpty());
            assertSame(first, AdBlockEngine.resource(name));
        }
    }
}
