package io.github.chromix.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class StartupHomepageTest {
    @Test public void normalizesRootPathForTabReuse() {
        assertEquals("https://example.org/", StartupHomepage.normalize("https://example.org"));
        assertEquals("https://example.org/?q=1", StartupHomepage.normalize("https://example.org?q=1"));
    }

    @Test public void acceptsWebAddressesAndBlankReset() {
        assertEquals("", StartupHomepage.normalize("  "));
        for (String url : new String[]{"https://example.org/a?q=test#here", "http://127.0.0.1:8080/", "https://[::1]/"})
            assertEquals(url, StartupHomepage.normalize(" " + url + " "));
    }

    @Test public void rejectsInvalidAddressesAndDoesNotExposeThemInErrors() {
        for (String url : new String[]{"javascript:alert(1)", "data:text/html,hello", "intent://test/", "file:///test",
                "chrome://settings", "https:///path", "https://user:pass@example.com", "//example.org",
                "http://example.com:99999", "http://example.org/abc xyz", "https://example.org\\@host/"}) {
            try { StartupHomepage.normalize(url); fail("Invalid homepage accepted"); }
            catch (IllegalArgumentException invalid) { assertFalse(invalid.getMessage().contains(url)); }
        }
    }
}
