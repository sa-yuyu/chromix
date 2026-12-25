package io.github.chromix.script;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public class ScriptDependencyResolutionTest {
    @Test public void missingDependencyPathCannotResolveToScriptOrDirectory() {
        for (String address : List.of("", "  ", "#", "#sha256=abc")) {
            assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.resolve(SOURCE, address));
        }
    }
    private static final String SOURCE = "https://example.test/scripts/a.user.js?rev=1";

    @Test public void relativeAddressesUseInstallationNotPageAndKeepIntegrity() {
        assertEquals("https://example.test/lib.js#sha256=abc", ScriptDependencies.resolve(SOURCE, "../lib.js#sha256=abc"));
        assertEquals("https://example.test/scripts/x.css", ScriptDependencies.resolve(SOURCE, "./x.css"));
        assertEquals("https://example.test/scripts/a.user.js?rev=2", ScriptDependencies.resolve(SOURCE, "?rev=2"));
        assertEquals("https://example.test/root.txt", ScriptDependencies.resolve(SOURCE, "/root.txt"));
        assertEquals("https://cdn.test/a.js", ScriptDependencies.resolve(SOURCE, "//cdn.test/a.js"));
        assertEquals("data:text/plain,a#b", ScriptDependencies.resolve("", "data:text/plain,a#b"));
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.resolve("", "./local.js"));
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.resolve(SOURCE, "file:///local.js"));
    }

    @Test public void malformedResourceIsReportedWithoutBreakingMetadata() {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name bad\n// @match https://example.test/*\n"
                + "// @resource incomplete\n// ==/UserScript==\n");
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.load(script, new ScriptNetwork.Cancellation()));
        assertEquals(List.of(), script.info().get("resources"));
    }

    @Test public void failedRelativeResourceDoesNotPublishEarlierData() throws Exception {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Partial\n// @match https://example.test/*\n"
                + "// @resource first data:text/plain,ready\n// @resource second ./missing.txt\n// ==/UserScript==\n");
        assertThrows(IllegalArgumentException.class,
                () -> ScriptDependencies.load(script, "", new ScriptNetwork.Cancellation()));
        assertEquals("https://example.test/scripts/missing.txt", ScriptDependencies.resolve(SOURCE, "./missing.txt"));
    }

    @Test public void onlyWinningResourceIsLoadedAndRequiresStayOrdered() throws Exception {
        UserScript script = UserScript.parse("// ==UserScript==\n// @name Dependencies\n// @match https://example.test/*\n"
                + "// @resource icon ./shadowed.txt\n// @require data:text/javascript,first\n"
                + "// @require data:text/javascript,second\n// @resource icon data:text/plain,winner\n// ==/UserScript==\n");
        assertEquals(List.of(Map.of("name", "icon", "url", "data:text/plain,winner")), script.info().get("resources"));
        var assets = ScriptDependencies.load(script, new ScriptNetwork.Cancellation());
        assertEquals("first", assets.getJSONArray("requires").getString(0));
        assertEquals("second", assets.getJSONArray("requires").getString(1));
        assertEquals("winner", assets.getJSONObject("resources").getJSONObject("icon").getString("text"));
        assertNull(ScriptAssetCache.decodeAssets("{\"format\":2}"));
        assertNotNull(ScriptAssetCache.decodeAssets(assets.toString()));
    }

    @Test public void acceptsMoreThanTwentyDependenciesLikeAcBaidu() throws Exception {
        StringBuilder meta = new StringBuilder("// ==UserScript==\n// @name AC-baidu\n// @match https://example.test/*\n");
        for (int i = 0; i < 2; i++) {
            meta.append("// @require data:text/javascript,window.__r").append(i).append("=1;\n");
        }
        for (int i = 0; i < 27; i++) {
            meta.append("// @resource res").append(i).append(" data:text/plain,item").append(i).append("\n");
        }
        meta.append("// ==/UserScript==\nvoid 0;");
        UserScript script = UserScript.parse(meta.toString());
        var assets = ScriptDependencies.load(script, new ScriptNetwork.Cancellation());
        assertEquals(2, assets.getJSONArray("requires").length());
        assertEquals(27, assets.getJSONObject("resources").length());
        assertEquals("item26", assets.getJSONObject("resources").getJSONObject("res26").getString("text"));
    }

    @Test public void enforcesHigherItemCapAndClassifiesRetryability() {
        StringBuilder meta = new StringBuilder("// ==UserScript==\n// @name TooMany\n// @match https://example.test/*\n");
        for (int i = 0; i <= ScriptDependencies.MAX_ITEMS; i++) {
            meta.append("// @resource r").append(i).append(" data:text/plain,x\n");
        }
        meta.append("// ==/UserScript==\nvoid 0;");
        UserScript script = UserScript.parse(meta.toString());
        assertThrows(IllegalArgumentException.class, () -> ScriptDependencies.load(script, new ScriptNetwork.Cancellation()));

        assertTrue(ScriptDependencies.isRetryable(new java.net.SocketTimeoutException("timeout")));
        assertTrue(ScriptDependencies.isRetryable(new java.io.IOException("reset")));
        assertTrue(ScriptDependencies.isRetryable(new IllegalArgumentException("依赖下载 HTTP 503")));
        assertTrue(ScriptDependencies.isRetryable(new IllegalArgumentException("依赖下载 HTTP 429")));
        assertFalse(ScriptDependencies.isRetryable(new IllegalArgumentException("依赖下载 HTTP 404")));
        assertFalse(ScriptDependencies.isRetryable(new IllegalArgumentException("最多 256 项依赖和资源")));
        assertFalse(ScriptDependencies.isRetryable(new IllegalArgumentException("依赖完整性校验失败")));
    }

    @Test public void coordinatorSharesAndEscalatesTransientBackoffAcrossTabs() throws Exception {
        long[] now = {10_000L};
        var coordinator = new ScriptDependencyCoordinator(() -> now[0]);
        var entry = new ScriptStore.Entry("lark",
                "// ==UserScript==\n// @name Lark\n// @match *://*/*\n// ==/UserScript==\nvoid 0;",
                true, "", 1);
        int[] loads = {0};
        java.util.Map<String, org.json.JSONObject> cache = new java.util.HashMap<>();
        ScriptDependencyCoordinator.Loader failing = (e, c) -> {
            loads[0]++;
            throw new java.net.UnknownHostException("cdn.bootcss.com");
        };

        // Attempt 1: 5s backoff; other tabs during cooldown make zero network calls and do not report duplicates.
        var first = coordinator.load(entry, new ScriptNetwork.Cancellation(), e -> cache.get(e.id),
                (e, a) -> cache.put(e.id, a), failing);
        assertEquals(1, loads[0]);
        assertTrue(first.retryable());
        assertTrue(first.reportFailure());
        assertEquals(1, first.attempts());
        assertEquals(15_000L, first.retryAtMs());

        now[0] = 14_999L;
        for (int tab = 0; tab < 23; tab++) {
            var cooldown = coordinator.load(entry, new ScriptNetwork.Cancellation(), e -> cache.get(e.id),
                    (e, a) -> cache.put(e.id, a), failing);
            assertEquals(1, loads[0]);
            assertTrue(cooldown.retryable());
            assertFalse(cooldown.reportFailure());
            assertEquals(1, cooldown.attempts());
            assertEquals(15_000L, cooldown.retryAtMs());
        }

        // Escalate: 15s -> 30s -> 60s -> 60s cap.
        long[] expectedDelays = {15_000L, 30_000L, 60_000L, 60_000L};
        for (int i = 0; i < expectedDelays.length; i++) {
            now[0] = first.retryAtMs();
            first = coordinator.load(entry, new ScriptNetwork.Cancellation(), e -> cache.get(e.id),
                    (e, a) -> cache.put(e.id, a), failing);
            assertEquals(i + 2, loads[0]);
            assertTrue(first.reportFailure());
            assertEquals(i + 2, first.attempts());
            assertEquals(now[0] + expectedDelays[i], first.retryAtMs());
        }

        // Editing the script immediately invalidates cooldown and succeeds on next load.
        var edited = new ScriptStore.Entry("lark",
                "// ==UserScript==\n// @name Lark\n// @match *://*/*\n// ==/UserScript==\nvoid 1;",
                true, "", 2);
        now[0] += 1L;
        var recovered = coordinator.load(edited, new ScriptNetwork.Cancellation(), e -> cache.get(e.id),
                (e, a) -> cache.put(e.id, a), (e, c) -> new org.json.JSONObject().put("format", 3));
        assertNull(recovered.failure());
        assertNotNull(recovered.assets());
        assertNotNull(cache.get("lark"));
    }

    @Test public void coordinatorCoalescesConcurrentLoadsAndIsolatesCancellation() throws Exception {
        long[] now = {1_000L};
        var coordinator = new ScriptDependencyCoordinator(() -> now[0]);
        var entry = new ScriptStore.Entry("shared",
                "// ==UserScript==\n// @name Shared\n// @match *://*/*\n// ==/UserScript==\nvoid 0;",
                true, "", 1);
        var started = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        int[] loads = {0};
        boolean[] sharedAborted = {false};
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var cancel1 = new ScriptNetwork.Cancellation();
            var cancel2 = new ScriptNetwork.Cancellation();
            var f1 = pool.submit(() -> coordinator.load(entry, cancel1, e -> null, (e, a) -> {}, (e, c) -> {
                loads[0]++;
                c.onAbort(() -> sharedAborted[0] = true);
                started.countDown();
                assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS));
                return new org.json.JSONObject().put("ok", true);
            }));
            assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS));
            var f2 = pool.submit(() -> coordinator.load(entry, cancel2, e -> null, (e, a) -> {}, (e, c) -> {
                throw new AssertionError("follower must coalesce onto leader");
            }));
            // Let follower register before aborting tab 1; shared request must continue for tab 2.
            Thread.sleep(50);
            cancel1.abort();
            assertFalse(sharedAborted[0]);
            release.countDown();

            assertThrows(java.util.concurrent.ExecutionException.class, () -> f1.get(5, java.util.concurrent.TimeUnit.SECONDS));
            var out2 = f2.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertNull(out2.failure());
            assertTrue(out2.assets().getBoolean("ok"));
            assertEquals(1, loads[0]);

            // Non-retryable error caches permanently until script content changes.
            var bad = new ScriptStore.Entry("bad",
                    "// ==UserScript==\n// @name Bad\n// @match *://*/*\n// ==/UserScript==\nvoid 0;",
                    true, "", 1);
            int[] badLoads = {0};
            var bad1 = coordinator.load(bad, new ScriptNetwork.Cancellation(), e -> null, (e, a) -> {}, (e, c) -> {
                badLoads[0]++;
                throw new IllegalArgumentException("依赖下载 HTTP 404");
            });
            assertFalse(bad1.retryable());
            assertTrue(bad1.reportFailure());
            assertEquals(Long.MAX_VALUE, bad1.retryAtMs());
            now[0] += 3_600_000L;
            var bad2 = coordinator.load(bad, new ScriptNetwork.Cancellation(), e -> null, (e, a) -> {}, (e, c) -> {
                badLoads[0]++;
                throw new AssertionError("non-retryable error must not retry");
            });
            assertFalse(bad2.retryable());
            assertFalse(bad2.reportFailure());
            assertEquals(1, badLoads[0]);
        } finally {
            pool.shutdownNow();
        }
    }
}
