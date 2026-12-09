package io.github.chromix.adblock;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;

import static org.junit.Assert.*;

public final class AdBlockCompiledCacheTest {
    @Test public void cacheKeyTracksContentTrustAndEngineFingerprint() throws Exception {
        File dir = Files.createTempDirectory("adblock-compiled-cache").toFile();
        try {
            AdBlockCompiledCache cacheA = new AdBlockCompiledCache(dir, "engine-v1");
            AdBlockCompiledCache cacheB = new AdBlockCompiledCache(dir, "engine-v2");

            JSONObject userList = new JSONObject().put("id", "user-rules").put("text", "||ads.test^");
            assertFalse(cacheA.cacheable(userList));

            JSONObject sub1 = new JSONObject()
                    .put("id", "https://lists.example/easy.txt")
                    .put("trusted", true)
                    .put("text", "||ads.example^");
            assertTrue(cacheA.cacheable(sub1));

            String k1 = cacheA.keyFor(sub1);
            assertNotNull(k1);
            assertEquals(64, k1.length());
            assertNotEquals(k1, cacheB.keyFor(sub1));

            JSONObject subUntrusted = new JSONObject(sub1.toString()).put("trusted", false);
            assertNotEquals(k1, cacheA.keyFor(subUntrusted));

            JSONObject subEdited = new JSONObject(sub1.toString()).put("text", "||ads.example^\n||tracker.example^");
            assertNotEquals(k1, cacheA.keyFor(subEdited));

            cacheA.write(k1, "{\"id\":\"https://lists.example/easy.txt\",\"compiledText\":\"abc\"}");
            assertArrayEquals("{\"id\":\"https://lists.example/easy.txt\",\"compiledText\":\"abc\"}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8), cacheA.read(k1));

            String k2 = cacheA.keyFor(subEdited);
            cacheA.write(k2, "{\"id\":\"https://lists.example/easy.txt\",\"compiledText\":\"def\"}");
            cacheA.pruneExcept(Collections.singleton(k2));
            assertNull(cacheA.read(k1));
            assertNotNull(cacheA.read(k2));

            cacheA.invalidate(k2);
            assertNull(cacheA.read(k2));
        } finally {
            File[] files = dir.listFiles();
            if (files != null) for (File f : files) f.delete();
            dir.delete();
        }
    }

    @Test public void rulesKeyIgnoresDisabledSitesForHotConfigure() throws Exception {
        JSONObject base = new JSONObject()
                .put("enabled", true)
                .put("disabledSites", new JSONArray())
                .put("subscriptions", new JSONArray().put(new JSONObject().put("url", "https://a.test/list.txt").put("enabled", true)))
                .put("customRules", "||ads.test^");
        JSONObject sitePaused = new JSONObject(base.toString())
                .put("disabledSites", new JSONArray().put("example.com"));
        JSONObject ruleEdited = new JSONObject(base.toString())
                .put("customRules", "||ads.test^\n@@||example.com^");

        assertEquals(AdBlockService.rulesKey(base), AdBlockService.rulesKey(sitePaused));
        assertNotEquals(AdBlockService.rulesKey(base), AdBlockService.rulesKey(ruleEdited));
    }
}
