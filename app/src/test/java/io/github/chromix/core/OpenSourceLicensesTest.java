package io.github.chromix.core;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.*;

public final class OpenSourceLicensesTest {
    @Test public void allDeclaredLicenseAssetsExistAndAreReadable() throws Exception {
        assertFalse(OpenSourceLicenses.ENTRIES.isEmpty());
        Path licensesDir = Path.of("src/main/assets/licenses");
        assertTrue("Expected licenses directory at " + licensesDir.toAbsolutePath(), Files.isDirectory(licensesDir));
        java.util.Set<Path> bundled = new java.util.HashSet<>();
        for (OpenSourceLicenses.Entry entry : OpenSourceLicenses.ENTRIES) {
            assertNotNull(entry.name());
            assertFalse(entry.name().isEmpty());
            assertNotNull(entry.license());
            assertFalse(entry.license().isEmpty());
            assertTrue(entry.url().startsWith("https://"));
            if (entry.assetFile() != null) {
                Path file = licensesDir.resolve(entry.assetFile());
                assertTrue("Missing bundled license file: " + file, Files.isRegularFile(file));
                String text = Files.readString(file, StandardCharsets.UTF_8).trim();
                assertFalse("Empty license file: " + file, text.isEmpty());
                bundled.add(file);
            }
        }
        try (var files = Files.list(licensesDir)) {
            assertEquals(files.filter(Files::isRegularFile).collect(java.util.stream.Collectors.toSet()), bundled);
        }
    }

    @Test public void packagedLibraryNoticesContainTheUpstreamTerms() throws Exception {
        var expected = java.util.Map.of("re2j.txt", "The Go Authors", "libxposed-service.txt", "Apache License",
                "sora-editor.txt", "GNU LESSER GENERAL PUBLIC LICENSE");
        for (var item : expected.entrySet()) {
            assertEquals(1, OpenSourceLicenses.ENTRIES.stream()
                    .filter(entry -> item.getKey().equals(entry.assetFile())).count());
            assertTrue(Files.readString(Path.of("src/main/assets/licenses", item.getKey())).contains(item.getValue()));
        }
    }
}
