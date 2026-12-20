// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockLists.Document;
import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SubscriptionRefreshTest {
    private static Response text(okhttp3.Request req, String body) {
        return new Response.Builder()
                .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(ResponseBody.create(body, MediaType.get("text/plain; charset=utf-8")))
                .build();
    }

    private static Response redirect(okhttp3.Request req, String location) {
        return new Response.Builder()
                .request(req).protocol(Protocol.HTTP_1_1).code(302).message("Found")
                .header("Location", location)
                .body(ResponseBody.create("", MediaType.get("text/plain")))
                .build();
    }

    private static SubscriptionRefresh.Cache memoryCache(Map<String, Document> docs) {
        return new SubscriptionRefresh.Cache() {
            @Override public boolean hasCached(String url) { return docs.containsKey(url); }
            @Override public Document cached(String url) { return docs.get(url); }
        };
    }

    @Test public void includeRedirectRestrictionDoesNotBreakRootCrossOriginRedirect() throws Exception {
        String rootA = "https://a.test/shared.txt";
        String rootB = "https://a.test/root.txt";
        String cdn = "https://cdn.test/shared.txt";
        CountDownLatch includeStarted = new CountDownLatch(1);
        AtomicInteger sharedHits = new AtomicInteger();

        OkHttpClient http = new OkHttpClient.Builder().followRedirects(false).addInterceptor(chain -> {
            String url = chain.request().url().toString();
            if (url.equals(rootB)) return text(chain.request(), "!#include shared.txt\n");
            if (url.equals(rootA)) {
                int hit = sharedHits.incrementAndGet();
                if (hit == 1) includeStarted.countDown();
                return redirect(chain.request(), cdn);
            }
            if (url.equals(cdn)) return text(chain.request(), "||ads.test^\n");
            throw new IOException("unexpected: " + url);
        }).build();

        JSONObject config = new JSONObject()
                .put("customRules", "")
                .put("subscriptions", new JSONArray()
                        .put(new JSONObject().put("url", rootA).put("enabled", true))
                        .put(new JSONObject().put("url", rootB).put("enabled", true)));

        SubscriptionRefresh refresh = new SubscriptionRefresh(
                memoryCache(Map.of()), new SubscriptionDownload(http), new AdBlockListDirectives(),
                () -> true, true, new SubscriptionBudget(1024 * 1024));
        AdBlockLists.Batch batch = refresh.prepare(config, Set.of(rootA, rootB), null);
        assertTrue(batch.refreshed.contains(rootA));
        assertFalse("root A must succeed despite B's include redirect restriction", batch.failures.containsKey(rootA));
        assertTrue("root B include must fail cross-origin redirect", batch.failures.containsKey(rootB));
    }

    @Test public void rootExternalBounceHopCannotBypassIncludeRedirectRestriction() throws Exception {
        String rootA = "https://a.test/shared.txt";
        String rootB = "https://a.test/root.txt";
        String evilBounce = "https://evil.test/bounce";
        String finalSameDir = "https://a.test/shared-final.txt";
        CountDownLatch rootFinished = new CountDownLatch(1);
        Map<String, Integer> hits = new ConcurrentHashMap<>();

        OkHttpClient http = new OkHttpClient.Builder().followRedirects(false).addInterceptor(chain -> {
            String url = chain.request().url().toString();
            hits.merge(url, 1, Integer::sum);
            if (url.equals(rootB)) {
                try {
                    rootFinished.await(2, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("interrupted", interrupted);
                }
                return text(chain.request(), "!#include shared.txt\n");
            }
            if (url.equals(rootA)) return redirect(chain.request(), evilBounce);
            if (url.equals(evilBounce)) return redirect(chain.request(), finalSameDir);
            if (url.equals(finalSameDir)) {
                rootFinished.countDown();
                return text(chain.request(), "||ads.test^\n");
            }
            throw new IOException("unexpected: " + url);
        }).build();

        JSONObject config = new JSONObject()
                .put("customRules", "")
                .put("subscriptions", new JSONArray()
                        .put(new JSONObject().put("url", rootA).put("enabled", true))
                        .put(new JSONObject().put("url", rootB).put("enabled", true)));

        SubscriptionRefresh refresh = new SubscriptionRefresh(
                memoryCache(Map.of()), new SubscriptionDownload(http), new AdBlockListDirectives(),
                () -> true, false, new SubscriptionBudget(1024 * 1024));
        assertThrows(AdBlockLists.UpdateFailure.class,
                () -> refresh.prepare(config, Set.of(rootA, rootB), null));
        assertEquals("include must run its own restricted download", 2, hits.getOrDefault(rootA, 0).intValue());
    }
}
