// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.os.Handler;
import android.os.Looper;
import android.test.AndroidTestCase;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.script.ScriptStore;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AdBlockPublicationDeviceTest extends AndroidTestCase {
    public void testSiteToggleMergesWithLatestStoredExceptions() throws Exception {
        String db = "adblock-sites-" + System.nanoTime() + ".db";
        try {
            try (var store = new ScriptStore(getContext(), db); var log = new ModuleLog()) {
                var service = onMain(() -> new AdBlockService(getContext(), store, log, getContext().getApplicationInfo()));
                try {
                    assertTrue(service.siteEnabled("page.test"));
                    // Keep the first reader's cached snapshot while another writer commits.
                    try (var writer = new ScriptStore(getContext(), db)) {
                        writer.updateAdBlockField("disabledSites", new JSONArray().put("other.test"), null, () -> true);
                    }
                    onMain(() -> { service.siteEnabled("page.test", false); return null; });
                    assertFalse(service.siteEnabled("other.test"));
                    assertFalse(service.siteEnabled("page.test"));
                    onMain(() -> { service.siteEnabled("PAGE.test", true); return null; });
                    assertTrue(service.siteEnabled("page.test"));
                } finally { onMain(() -> { service.close(); return null; }); }
            }
            try (var reopened = new ScriptStore(getContext(), db)) {
                JSONArray sites = reopened.adBlockConfig().toJson().getJSONArray("disabledSites");
                assertEquals(1, sites.length());
                assertEquals("other.test", sites.getString(0));
            }
        } finally { getContext().deleteDatabase(db); }
    }

    public void testStaleAndCancelledConfigEditsPreserveCommittedRevision() throws Exception {
        String db = "adblock-edit-" + System.nanoTime() + ".db";
        try {
            String committed;
            try (ScriptStore store = new ScriptStore(getContext(), db)) {
                AdBlockConfigStore config = store;
                String original = config.adBlockConfig().toJson().toString();
                long revision = config.adBlockRevision();
                config.updateAdBlockField("customRules", "||new.test^", original, () -> true);
                committed = config.adBlockConfig().toJson().toString();
                assertFalse(original.equals(committed));
                try {
                    config.updateAdBlockField("customRules", "", original, () -> true);
                    fail("Stale edit accepted");
                } catch (IllegalStateException expected) { }
                try {
                    config.updateAdBlockField("customRules", "", committed, () -> false);
                    fail("Cancelled edit accepted");
                } catch (java.util.concurrent.CancellationException expected) { }
                assertEquals(revision + 1, config.adBlockRevision());
                assertEquals(committed, config.adBlockConfig().toJson().toString());
            }
            try (ScriptStore reopened = new ScriptStore(getContext(), db)) {
                assertEquals(committed, reopened.adBlockConfig().toJson().toString());
            }
        } finally { getContext().deleteDatabase(db); }
    }

    private static <T> T onMain(Callable<T> action) throws Exception {
        FutureTask<T> task = new FutureTask<>(action);
        new Handler(Looper.getMainLooper()).post(task);
        return task.get(5, TimeUnit.SECONDS);
    }

    private static AdBlockEngine active(AdBlockService service) throws Exception {
        var field = AdBlockService.class.getDeclaredField("engine");
        field.setAccessible(true);
        return (AdBlockEngine) field.get(service);
    }

    private static void awaitReady(AdBlockService service) throws Exception {
        long until = android.os.SystemClock.elapsedRealtime() + 10000;
        while (onMain(service::preparing) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
        assertFalse(onMain(service::preparing));
        assertNotNull(active(service));
    }

    public void testMetadataOnlyRefreshRetainsSnapshotAcrossRestart() throws Exception {
        String db = "headers-" + java.util.UUID.randomUUID() + ".db";
        String url = "https://example.test/rules";
        var snapshot = new java.io.File(getContext().getCacheDir(), db + ".snapshot");
        AtomicInteger requests = new AtomicInteger();
        AtomicInteger saves = new AtomicInteger();
        var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
            int index = requests.incrementAndGet();
            if (index > 1) assertEquals("v" + (index - 1), chain.request().header("If-None-Match"));
            return new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200).message("test").header("ETag", "v" + index)
                    .body(okhttp3.ResponseBody.create(null, "||example.test^")).build();
        }).build();
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            store.updateAdBlockField("subscriptions", new JSONArray().put(new JSONObject()
                    .put("url", url).put("title", "Test").put("enabled", true)), null, () -> true);
            store.updateAdBlockField("enabled", true, null, () -> true);
            for (int start = 0; start < 2; start++) {
                var lists = new AdBlockLists(getContext(), client, db);
                var service = onMain(() -> new AdBlockService(getContext(), store, new ModuleLog(),
                        getContext().getApplicationInfo(), (engine, file, key) -> {
                            saves.incrementAndGet();
                            engine.saveSnapshot(file, key);
                        }, lists, snapshot));
                try {
                    onMain(() -> { service.reload(true); return null; });
                    awaitReady(service);
                    var initial = active(service);
                    assertEquals(start == 1, initial.snapshotHit);
                    assertTrue(onMain(() -> service.updateSubscriptions(url)));
                    awaitReady(service);
                    assertSame(initial, active(service));
                    assertEquals(1, saves.get());
                } finally { onMain(() -> { service.close(); return null; }); }
            }
            assertEquals(3, requests.get());
        } finally {
            snapshot.delete();
            getContext().deleteDatabase(db);
        }
    }

    public void testRetryAfterSnapshotTimeoutPublishesCommittedRules() throws Exception {
        String db = "retry-" + java.util.UUID.randomUUID() + ".db";
        String url = "https://example.test/list";
        var snapshot = new java.io.File(getContext().getCacheDir(), db + ".snapshot");
        AtomicInteger saves = new AtomicInteger();
        AtomicInteger downloads = new AtomicInteger();
        var client = new okhttp3.OkHttpClient.Builder().addInterceptor(chain -> {
            String body = downloads.incrementAndGet() == 1 ? "||old.test^" : "||new.test^";
            return new okhttp3.Response.Builder().request(chain.request()).protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200).message("test").body(okhttp3.ResponseBody.create(null, body)).build();
        }).build();
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            store.updateAdBlockField("subscriptions", new JSONArray().put(new JSONObject()
                    .put("url", url).put("title", "Test").put("enabled", true)), null, () -> true);
            store.updateAdBlockField("enabled", true, null, () -> true);
            var lists = new AdBlockLists(getContext(), client, db);
            AdBlockService service = onMain(() -> new AdBlockService(getContext(), store, new ModuleLog(),
                    getContext().getApplicationInfo(), (candidate, file, key) -> {
                        if (saves.incrementAndGet() == 2) throw new java.util.concurrent.TimeoutException();
                        candidate.saveSnapshot(file, key);
                    }, lists, snapshot));
            try {
                onMain(() -> { service.reload(true); return null; });
                awaitReady(service);
                var old = active(service);
                String version = lists.snapshotVersion();
                assertTrue(onMain(() -> service.updateSubscriptions(url)));
                awaitReady(service);
                assertEquals(2, saves.get());
                assertFalse(version.equals(lists.snapshotVersion()));
                assertSame(old, active(service));
                assertTrue(onMain(() -> service.updateSubscriptions(url)));
                awaitReady(service);
                JSONObject request = new JSONObject().put("url", "https://new.test/image.png").put("type", "image")
                        .put("originURL", "https://example.org/").put("topURL", "https://example.org/");
                var current = active(service);
                assertEquals(AdBlockDecision.Action.BLOCK, current.match(request, false).get(5, TimeUnit.SECONDS).action());
                assertEquals(3, saves.get());
                assertTrue(onMain(() -> service.updateSubscriptions(url)));
                awaitReady(service);
                assertSame(current, active(service));
                assertEquals(4, downloads.get());
            } finally { onMain(() -> { service.close(); return null; }); }
        } finally {
            snapshot.delete();
            getContext().deleteDatabase(db);
        }
    }

    public void testSlowSnapshotKeepsPreviousEngineServingRequests() throws Exception {
        String db = "chromix-publication-test.db";
        getContext().deleteDatabase(db);
        CountDownLatch writing = new CountDownLatch(1);
        AtomicInteger saves = new AtomicInteger();
        var file = java.io.File.createTempFile("publication", ".bin", getContext().getCacheDir());
        try (ScriptStore store = new ScriptStore(getContext(), db)) {
            store.updateAdBlockField("subscriptions", new JSONArray(), null, () -> true);
            store.updateAdBlockField("customRules", "||old.test^", null, () -> true);
            store.updateAdBlockField("enabled", true, null, () -> true);
            AdBlockService service = onMain(() -> new AdBlockService(getContext(), store, new ModuleLog(),
                    getContext().getApplicationInfo(), (candidate, ignored, key) -> {
                        if (saves.incrementAndGet() == 2) {
                            writing.countDown();
                            Thread.sleep(2000);
                        }
                        candidate.saveSnapshot(file, key);
                    }));
            try {
                onMain(() -> { service.reload(true); return null; });
                awaitReady(service);
                AdBlockEngine previous = active(service);
                store.updateAdBlockField("customRules", "||new.test^", null, () -> true);
                onMain(() -> { service.reload(true); return null; });
                assertTrue(writing.await(10, TimeUnit.SECONDS));
                assertFalse(onMain(() -> service.updateSubscriptions("https://example.test/list")));
                assertSame(previous, active(service));
                JSONObject request = new JSONObject().put("url", "https://old.test/image.png").put("type", "image")
                        .put("originURL", "https://example.org/").put("topURL", "https://example.org/");
                var replies = new java.util.ArrayList<CompletableFuture<AdBlockDecision>>();
                for (int i = 0; i < 8; i++) replies.add(active(service).match(request, false));
                CompletableFuture.allOf(replies.toArray(new CompletableFuture<?>[0])).get(1200, TimeUnit.MILLISECONDS);
                for (var reply : replies) assertEquals(AdBlockDecision.Action.BLOCK, reply.get().action());
                assertFalse(previous.isUnavailable());
                awaitReady(service);
                AdBlockEngine current = active(service);
                assertNotSame(previous, current);
                assertFalse(current.isUnavailable());
                request.put("url", "https://new.test/image.png");
                assertEquals(AdBlockDecision.Action.BLOCK, current.match(request, false).get(1200, TimeUnit.MILLISECONDS).action());
                assertEquals(2, saves.get());
            } finally { onMain(() -> { service.close(); return null; }); }
        } finally {
            file.delete();
            getContext().deleteDatabase(db);
        }
    }

    public void testDisableDuringSnapshotDiscardsCandidateAndAllowsRestart() throws Exception {
        String db = "disable-" + java.util.UUID.randomUUID() + ".db";
        var file = new java.io.File(getContext().getCacheDir(), db + ".snapshot");
        var writing = new CompletableFuture<AdBlockEngine>();
        var resume = new CountDownLatch(1);
        try (ScriptStore store = new ScriptStore(getContext(), null)) {
            store.updateAdBlockField("subscriptions", new JSONArray(), null, () -> true);
            store.updateAdBlockField("customRules", "||old.test^", null, () -> true);
            store.updateAdBlockField("enabled", true, null, () -> true);
            var lists = new AdBlockLists(getContext(), new okhttp3.OkHttpClient(), db);
            var service = onMain(() -> new AdBlockService(getContext(), store, new ModuleLog(),
                    getContext().getApplicationInfo(), (candidate, target, key) -> {
                        writing.complete(candidate);
                        if (!resume.await(10, TimeUnit.SECONDS)) throw new java.util.concurrent.TimeoutException();
                    }, lists, file));
            try {
                onMain(() -> { service.reload(true); return null; });
                var obsolete = writing.get(10, TimeUnit.SECONDS);
                onMain(() -> { service.save("enabled", false); return null; });
                resume.countDown();
                long until = android.os.SystemClock.elapsedRealtime() + 10000;
                while (onMain(service::preparing) && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(20);
                assertFalse(onMain(service::preparing));
                assertNull(active(service));
                assertTrue(obsolete.isUnavailable());
                onMain(() -> {
                    service.save("customRules", "||new.test^");
                    service.save("enabled", true);
                    return null;
                });
                awaitReady(service);
                assertNotSame(obsolete, active(service));
                assertTrue(onMain(service::debugStatus).getBoolean("ready"));
                var current = active(service);
                onMain(() -> { service.save("disabledSites", new JSONArray().put("example.org")); return null; });
                awaitReady(service);
                assertSame(current, active(service));
                assertTrue(onMain(service::debugStatus).getBoolean("ready"));
            } finally {
                resume.countDown();
                onMain(() -> { service.close(); return null; });
            }
        } finally {
            file.delete();
            getContext().deleteDatabase(db);
        }
    }

    public void testColdWaitBeforeFirstTickRequiresEnabledSnapshot() throws Exception {
        var context = getContext();
        var snapshot = java.io.File.createTempFile("cold-wait-", ".snapshot", context.getCacheDir());
        try (var store = new ScriptStore(context, null); var log = new ModuleLog()) {
            onMain(() -> {
                var service = new AdBlockService(context, store, log, context.getApplicationInfo(),
                        AdBlockEngine::saveSnapshot, new AdBlockLists(context), snapshot);
                try {
                    Object page = new Object() {
                        @SuppressWarnings("unused")
                        public boolean isIncognito() { return false; }
                    };
                    Object incognitoPage = new Object() {
                        @SuppressWarnings("unused")
                        public boolean isIncognito() { return true; }
                    };
                    String url = "https://page.test/";
                    assertFalse(service.canWaitForFilter(page, url, false));
                    store.updateAdBlockField("enabled", true, null, () -> true);
                    assertTrue("initial snapshot should allow a bounded wait", service.canWaitForFilter(page, url, false));
                    assertFalse(service.canWaitForFilter(page, url, true));
                    assertFalse("incognito page should not wait while incognito adblock is disabled",
                            service.canWaitForFilter(incognitoPage, url, false));
                    store.policy(ScriptStore.INCOGNITO_ENABLED, true);
                    assertTrue("incognito page should allow bounded wait when incognito adblock is enabled",
                            service.canWaitForFilter(incognitoPage, url, false));
                    store.policy(ScriptStore.INCOGNITO_ADBLOCK, false);
                    assertFalse("incognito page should not wait when incognito adblock sub-toggle is off",
                            service.canWaitForFilter(incognitoPage, url, false));
                    assertTrue(snapshot.delete());
                    assertFalse(service.canWaitForFilter(page, url, false));
                } finally { service.close(); }
                return null;
            });
        } finally { snapshot.delete(); }
    }

    public void testFailedConfigReadRetriesSameRevision() throws Exception {
        var reads = new AtomicInteger();
        var retried = new CountDownLatch(1);
        var store = new AdBlockConfigStore() {
            public long adBlockRevision() { return 17; }
            public AdBlockConfig adBlockConfig() throws org.json.JSONException {
                if (reads.incrementAndGet() == 1) throw new org.json.JSONException("transient error");
                retried.countDown();
                return AdBlockConfig.defaults();
            }
            public void setAdBlockSiteEnabled(String site, boolean enabled) { fail(); }
            public void updateAdBlockField(String field, Object value, String expected,
                                           java.util.function.BooleanSupplier active) { fail(); }
        };
        try (var log = new ModuleLog()) {
            var service = onMain(() -> new AdBlockService(getContext(), store, log, getContext().getApplicationInfo()));
            try {
                assertTrue("same revision was never retried", retried.await(4, TimeUnit.SECONDS));
                assertEquals("已关闭", onMain(() -> service.status));
            } finally { onMain(() -> { service.close(); return null; }); }
        }
    }
}
