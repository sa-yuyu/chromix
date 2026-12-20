package io.github.chromix.adblock;

import android.test.AndroidTestCase;
import java.util.Collections;
import java.util.Set;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;

public final class AdBlockRefreshDeviceTest extends AndroidTestCase {
    private static final String BASE = "https://lists.test/";
    private final String database = "refresh-" + java.util.UUID.randomUUID() + ".db";
    private final AdBlockListDirectives planner = new AdBlockListDirectives();
    private volatile int round;

    @Override protected void tearDown() throws Exception {
        getContext().deleteDatabase(database);
        super.tearDown();
    }

    private static JSONObject config(String... names) throws Exception {
        JSONArray subs = new JSONArray();
        for (String name : names) subs.put(new JSONObject().put("url", BASE + name).put("enabled", true));
        return AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions", subs);
    }

    private AdBlockLists open(java.util.function.Function<String, String> body) {
        var client = new OkHttpClient.Builder().followRedirects(false).addInterceptor(chain -> {
            String path = chain.request().url().encodedPath().substring(1);
            String text = body.apply(path);
            var reply = new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .message("test").header("ETag", "v" + round);
            if (path.equals("redirect")) reply.code(302).header("Location", BASE + (round == 0 ? "old" : "new") + "/root");
            else reply.code(text == null ? 503 : 200);
            return reply.body(ResponseBody.create(null, text == null ? "" : text)).build();
        }).build();
        return new AdBlockLists(getContext(), client, database);
    }

    private void checkCondition(boolean enabled, boolean cached) throws Exception {
        var cfg = config("a", "b");
        try (var lists = open(path -> path.equals("a") ? (round == 0 ? "||old.test^" : "!#if env_mobile\n||bad.test^")
                : (round == 0 ? "||initial.test^" : "||good.test^"))) {
            if (cached) lists.commit(lists.prepare(cfg, Collections.emptySet(), () -> true, planner));
            cfg.getJSONArray("subscriptions").getJSONObject(0).put("enabled", enabled);
            round = 1;
            var batch = lists.prepare(cfg, Set.of(BASE + "a", BASE + "b"), () -> true, planner, true);
            assertEquals(Set.of(BASE + "a"), batch.failures.keySet());
            assertEquals(Collections.singletonList(BASE + "b"), batch.refreshed);
            lists.commit(batch);
            assertEquals(cached, lists.updateDates().containsKey(BASE + "a"));
            assertEquals("||good.test^", batch.lists.getJSONObject(enabled && cached ? 1 : 0).getString("text"));
        }
        if (!cached) return;
        try (var lists = open(path -> { throw new AssertionError("Unexpected download"); })) {
            var reopened = lists.prepare(config("a", "b"), Collections.emptySet(), () -> true, planner);
            assertEquals("||old.test^", planner.expanded(reopened.lists.getJSONObject(0), null));
            assertEquals("||good.test^", planner.expanded(reopened.lists.getJSONObject(1), null));
        }
    }

    public void testInvalidConditionRollsBackOnlyItsRoot() throws Exception { checkCondition(true, true); }
    public void testInvalidConditionNeverPoisonsDisabledCache() throws Exception { checkCondition(false, true); }
    public void testInvalidConditionWithoutCache() throws Exception { checkCondition(true, false); }

    public void testRedirectRebasesCachedChildButEtagAloneDoesNotRecompile() throws Exception {
        var cfg = config("redirect", "new/child");
        cfg.getJSONArray("subscriptions").getJSONObject(1).put("enabled", false);
        try (var lists = open(path -> path.endsWith("/root") ? "!#include child"
                : path.startsWith("old/") ? "||old.test^" : "||new.test^")) {
            var initial = lists.prepare(cfg, Set.of(BASE + "redirect", BASE + "new/child"), () -> true, planner);
            lists.commit(initial);
            assertEquals("||old.test^\n", planner.expanded(initial.lists.getJSONObject(0), null));
            round = 1;
            var changed = lists.prepare(cfg, Set.of(BASE + "redirect"), () -> true, planner);
            assertEquals("||new.test^\n", planner.expanded(changed.lists.getJSONObject(0), null));
            assertTrue(changed.contentChanged);
            lists.commit(changed);
            round = 2;
            var metadata = lists.prepare(cfg, Set.of(BASE + "redirect"), () -> true, planner);
            assertFalse(metadata.contentChanged);
            String version = lists.snapshotVersion();
            lists.commit(metadata);
            assertEquals(version, lists.snapshotVersion());
        }
    }

    public void testFailedRefreshCannotPublishThroughUnselectedRoot() throws Exception {
        var cfg = config("a", "b");
        try (var lists = open(path -> switch (path) {
            case "a" -> round == 0 ? "!#include x" : "!#include x\n!#include missing";
            case "b" -> "!#include x";
            case "x" -> round == 0 ? "||old.test^" : "||new.test^";
            default -> null;
        })) {
            lists.commit(lists.prepare(cfg, Set.of(), () -> true, planner));
            var before = lists.updateDates();
            String version = lists.snapshotVersion();
            round = 1;
            var batch = lists.prepare(cfg, Set.of(BASE + "a"), () -> true, planner, true);
            assertEquals(Set.of(BASE + "a"), batch.failures.keySet());
            assertTrue(batch.refreshed.isEmpty());
            for (int i = 0; i < 2; i++)
                assertEquals("||old.test^\n", planner.expanded(batch.lists.getJSONObject(i), null));
            lists.commit(batch);
            assertEquals(version, lists.snapshotVersion());
            assertEquals(before, lists.updateDates());
        }
        try (var reopened = open(path -> { throw new AssertionError("Unexpected network"); })) {
            var restored = reopened.prepare(cfg, Set.of(), () -> true, planner);
            for (int i = 0; i < 2; i++)
                assertEquals("||old.test^\n", planner.expanded(restored.lists.getJSONObject(i), null));
        }
    }

    public void testCancelledCommitPreservesRemovedRootsAndChangedChildren() throws Exception {
        var cfg = config("a", "b");
        try (var lists = open(path -> path.equals("a") ? "!#include x"
                : round == 0 ? "||old.test^" : "||new.test^")) {
            lists.commit(lists.prepare(cfg, Set.of(), () -> true, planner));
            var dates = lists.updateDates();
            String version = lists.snapshotVersion();
            round = 1;
            var changed = lists.prepare(config("a"), Set.of(BASE + "a"), () -> true, planner);
            try { lists.commit(changed, () -> false); fail("Cancelled commit succeeded"); }
            catch (java.util.concurrent.CancellationException expected) { }
            assertEquals(dates, lists.updateDates());
            assertEquals(version, lists.snapshotVersion());
        }
        try (var reopened = open(path -> { throw new AssertionError("Unexpected download"); })) {
            var restored = reopened.prepare(cfg, Set.of(), () -> true, planner);
            assertEquals("||old.test^\n", planner.expanded(restored.lists.getJSONObject(0), null));
            assertEquals("||old.test^", restored.lists.getJSONObject(1).getString("text"));
        }
    }

    private void checkSharedDepth(String first, String second) throws Exception {
        var cfg = config(first, second, "c");
        try (var lists = open(path -> switch (path) {
            case "a" -> round == 0 ? "!#include d1" : "!#include absent";
            case "d1", "d2", "d3", "d4", "d5", "d6" -> "!#include d" + (Integer.parseInt(path.substring(1)) + 1);
            case "d7", "b" -> "!#include shared";
            case "shared" -> round == 0 ? "||old.test^" : "!#include extra";
            case "absent" -> null;
            default -> round == 0 ? "||initial.test^" : "||fresh.test^";
        })) {
            lists.commit(lists.prepare(cfg, Collections.emptySet(), () -> true, planner));
            round = 1;
            var batch = lists.prepare(cfg, AdBlockLists.enabledSources(cfg), () -> true, planner, true);
            assertEquals(Set.of(BASE + "a", BASE + "b"), batch.failures.keySet());
            assertEquals(Collections.singletonList(BASE + "c"), batch.refreshed);
            assertTrue(batch.contentChanged);
            checkRules(batch);
            lists.commit(batch);
            assertFalse(lists.updateDates().containsKey(BASE + "extra"));
        }
        try (var lists = open(path -> { throw new AssertionError("Unexpected download"); })) {
            checkRules(lists.prepare(cfg, Collections.emptySet(), () -> true, planner));
        }
    }

    private void checkRules(AdBlockLists.Batch batch) throws Exception {
        for (int i = 0; i < 2; i++)
            assertEquals("||old.test^\n", planner.expanded(batch.lists.getJSONObject(i), null));
        assertEquals("||fresh.test^", planner.expanded(batch.lists.getJSONObject(2), null));
    }

    public void testSharedDepthFailureIsolated() throws Exception { checkSharedDepth("a", "b"); }
    public void testSharedDepthFailureReverseOrder() throws Exception { checkSharedDepth("b", "a"); }

    public void testFailedRootReturnsBudgetBeforeNextDownload() throws Exception {
        var finished = new java.util.concurrent.CountDownLatch(1);
        var client = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            if (path.equals("/good")) {
                try {
                    if (!finished.await(5, java.util.concurrent.TimeUnit.SECONDS)) throw new java.io.IOException("stalled");
                } catch (InterruptedException e) { throw new java.io.IOException(e); }
            }
            String body = switch (path) {
                case "/bad" -> "!#include loaded\n!#include missing";
                case "/loaded" -> "!".repeat(60);
                case "/good" -> "!".repeat(70);
                default -> "";
            };
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .message("test").code(body.isEmpty() ? 503 : 200).body(ResponseBody.create(null, body)).build();
        }).build();
        try (var lists = new AdBlockLists(getContext(), client, database)) {
            var refresh = new SubscriptionRefresh(lists, new SubscriptionDownload(client), planner, () -> true, true,
                    new SubscriptionBudget(128));
            var batch = refresh.prepare(config("bad", "good"), Set.of(BASE + "bad", BASE + "good"),
                    (completed, total) -> { if (completed > 0) finished.countDown(); });
            assertEquals(Set.of(BASE + "bad"), batch.failures.keySet());
            assertEquals(Set.of(BASE + "good"), batch.documents.keySet());
        }
    }

    public void testConcurrentRootsShareOneLargeChild() throws Exception {
        var reads = new java.util.concurrent.atomic.AtomicInteger();
        String body = "! padded rule\n".repeat(150000) + "||ads.test^";
        try (var lists = open(path -> {
            if ("shared".equals(path)) { reads.incrementAndGet(); return body; }
            return "!#include shared\n!#include shared\n||site.test^";
        })) {
            var result = lists.prepare(config("a", "b"), Set.of(BASE+"a", BASE+"b"), () -> true, planner);
            assertEquals(1, reads.get());
            assertEquals(3, result.lists.length());
        }
    }
}
