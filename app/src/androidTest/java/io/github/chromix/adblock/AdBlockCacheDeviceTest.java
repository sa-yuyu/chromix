// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.ContentValues;
import android.test.AndroidTestCase;
import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Multi-MiB cache regression using an isolated database; no downloads or Chrome data. */
public final class AdBlockCacheDeviceTest extends AndroidTestCase {
    // Existing cache-only fixtures have no include directives.
    private static final AdBlockLists.IncludePlanner NO_INCLUDES = new AdBlockLists.IncludePlanner() {
        public JSONArray urls(String text, String url) { return new JSONArray(); }
        public void redirect(String url, String next) { }
    };
    public void testLargeUtf8ListAvoidsCursorWindowAndFailedCommitRollsBack() throws Exception {
        Context context = getContext();
        String database = "chromix-test-case.db";
        context.deleteDatabase(database);
        try (AdBlockLists lists = new AdBlockLists(context, new OkHttpClient(), database)) {
            StringBuilder body = new StringBuilder();
            for (int i = 0; i < 200000; i++) body.append("! 中文广告规则缓存\n");
            String url = "https://example.com/list.txt";
            ContentValues row = new ContentValues(); row.put("url", url); row.put("final_url", url);
            row.put("body", body.toString()); row.put("checked", System.currentTimeMillis());
            lists.getWritableDatabase().insertOrThrow("lists", null, row);
            JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions", new JSONArray().put(
                    new JSONObject().put("url", url).put("title", "Case").put("enabled", true)));
            AdBlockLists.Batch loaded = lists.prepare(config, Collections.emptySet(), () -> true, NO_INCLUDES);
            assertEquals(body.toString(), loaded.lists.getJSONObject(0).getString("text"));
            var replacement = new AdBlockLists.Document(url, url, "new", 3, null, null, 1L, AdBlockLists.Change.CONTENT);
            var invalid = new AdBlockLists.Batch(java.util.Map.of(url, replacement));
            String version = lists.snapshotVersion();
            lists.getWritableDatabase().execSQL("CREATE TEMP TRIGGER reject_write BEFORE INSERT ON lists "
                    + "BEGIN SELECT RAISE(ABORT, 'test failure'); END");
            try { lists.commit(invalid); fail("failed write committed"); }
            catch (android.database.sqlite.SQLiteException expected) { }
            assertEquals(version, lists.snapshotVersion());
            assertEquals(body.toString(), lists.prepare(config, Collections.emptySet(), () -> true, NO_INCLUDES).lists.getJSONObject(0).getString("text"));
        } finally { context.deleteDatabase(database); }
    }

    public void testManualRefreshReusesCacheAndCommitsDates() throws Exception {
        Context context = getContext();
        String database = "chromix-test-check.db";
        context.deleteDatabase(database);
        String a = "https://example.com/a", b = "https://example.com/b";
        List<String> requests = new ArrayList<>();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            String url = chain.request().url().toString();
            requests.add(url);
            assertEquals("v1", chain.request().header("If-None-Match"));
            boolean unchanged = url.equals(b);
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(unchanged ? 304 : 200).message("test")
                    .body(ResponseBody.create(null, unchanged ? "" : "||new.test^")).build();
        }).build();
        try (AdBlockLists lists = new AdBlockLists(context, client, database)) {
            JSONArray subscriptions = new JSONArray();
            for (String url : new String[]{a, b}) {
                ContentValues row = new ContentValues();
                row.put("url", url); row.put("final_url", url); row.put("body", "||old.test^");
                row.put("etag", "v1"); row.put("checked", 1L);
                lists.getWritableDatabase().insertOrThrow("lists", null, row);
                subscriptions.put(new JSONObject().put("url", url).put("enabled", true));
            }
            JSONObject config = AdBlockConfig.defaults().toJson().put("subscriptions", subscriptions);
            assertEquals("||old.test^", lists.prepare(config, Collections.emptySet(), () -> true, NO_INCLUDES).lists.getJSONObject(0).getString("text"));
            assertTrue(requests.isEmpty());
            AdBlockLists.Batch batch = lists.prepare(config, Collections.singleton(a), () -> true, NO_INCLUDES);
            assertEquals(Collections.singletonList(a), requests);
            assertEquals("||new.test^", batch.lists.getJSONObject(0).getString("text"));
            assertEquals("||old.test^", batch.lists.getJSONObject(1).getString("text"));
            assertEquals(1L, lists.updateDates().get(a).longValue());
            lists.commit(batch);
            long updatedA = lists.updateDates().get(a);
            assertTrue(updatedA > 1);
            assertEquals(1L, lists.updateDates().get(b).longValue());
            lists.commit(lists.prepare(config, Collections.singleton(b), () -> true, NO_INCLUDES));
            assertEquals(java.util.Arrays.asList(a, b), requests);
            assertTrue(lists.updateDates().get(b) > 1);
            assertEquals(updatedA, lists.updateDates().get(a).longValue());
        } finally { context.deleteDatabase(database); }
    }
    public void testConcurrentFirstDownloadPersistsPrefetchedIncludes() throws Exception {
        Context context = getContext();
        String database = "chromix-test-prefetch.db";
        context.deleteDatabase(database);
        String base = "https://example.com/lists/";
        JSONArray subscriptions = new JSONArray();
        for (String name : new String[]{"main", "other"}) {
            subscriptions.put(new JSONObject().put("url", base + name).put("title", name).put("enabled", true));
        }
        JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions", subscriptions);
        OkHttpClient online = new OkHttpClient.Builder().addInterceptor(chain -> {
            String name = chain.request().url().encodedPath().substring("/lists/".length());
            String body = name.equals("main") ? "!#include one\n!#include two" : "||" + name + ".test^";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("test").body(ResponseBody.create(null, body)).build();
        }).build();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("Offline restore attempted a download");
        }).build();
        try {
            try (AdBlockLists lists = new AdBlockLists(context, online, database)) {
                lists.commit(lists.prepare(config, Collections.emptySet(), () -> true, new AdBlockListDirectives()));
                try (var cursor = lists.getReadableDatabase().rawQuery("SELECT url FROM lists ORDER BY url", null)) {
                    List<String> urls = new ArrayList<>();
                    while (cursor.moveToNext()) urls.add(cursor.getString(0));
                    assertEquals(java.util.Arrays.asList(base + "main", base + "one", base + "other", base + "two"), urls);
                }
            }
            try (AdBlockLists lists = new AdBlockLists(context, offline, database);
                 AdBlockEngine engine = new AdBlockEngine(context.getApplicationInfo(), new AdBlockListDirectives())) {
                var batch = lists.prepare(config, Collections.emptySet(), () -> true, new AdBlockListDirectives());
                assertFalse(batch.contentChanged);
                engine.prepare(config, batch.lists, null);
                for (String child : new String[]{"one", "two"}) {
                    JSONObject request = new JSONObject().put("url", "https://" + child + ".test/image.png")
                            .put("originURL", "https://example.org/").put("topURL", "https://example.org/").put("type", "image");
                    JSONObject result = engine.match(request, true).get(5, java.util.concurrent.TimeUnit.SECONDS);
                    assertEquals("block", result.getString("action"));
                    assertEquals(base + child, result.getJSONArray("origins").getJSONObject(0).getString("resource"));
                }
            }
        } finally { context.deleteDatabase(database); }
    }

    public void testSharedIncludeUsesSuccessfulVersionAcrossOfflineReopen() throws Exception {
        String database = "shared-" + java.util.UUID.randomUUID() + ".db";
        String base = "https://example.test/";
        JSONArray subs = new JSONArray();
        for (String name : new String[]{"a", "b"})
            subs.put(new JSONObject().put("url", base + name).put("enabled", true));
        JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions", subs);
        var planner = new AdBlockListDirectives();
        var refresh = new java.util.concurrent.atomic.AtomicBoolean();
        OkHttpClient online = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            String body = switch (path) {
                case "/a" -> refresh.get() ? "!#include shared\n!#include absent" : "!#include shared";
                case "/b" -> "!#include shared";
                case "/shared" -> refresh.get() ? "!#include new" : "!#include old";
                case "/new" -> "||new.test^";
                default -> "||old.test^";
            };
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(path.equals("/absent") ? 503 : 200).message("test").body(ResponseBody.create(null, body)).build();
        }).build();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("Reopening the shared graph required network access");
        }).build();
        try {
            try (var lists = new AdBlockLists(getContext(), online, database)) {
                lists.commit(lists.prepare(config, Collections.emptySet(), () -> true, planner));
                refresh.set(true);
                var batch = lists.prepare(config, AdBlockLists.enabledSources(config), () -> true, planner, true);
                assertEquals(Collections.singleton(base + "a"), batch.failures.keySet());
                lists.commit(batch);
                for (int i = 0; i < 2; i++)
                    assertEquals("||new.test^\n", planner.expanded(batch.lists.getJSONObject(i), null));
                assertFalse(lists.updateDates().containsKey(base + "old"));
            }
            try (var lists = new AdBlockLists(getContext(), offline, database)) {
                var restored = lists.prepare(config, Collections.emptySet(), () -> true, planner);
                for (int i = 0; i < 2; i++)
                    assertEquals("||new.test^\n", planner.expanded(restored.lists.getJSONObject(i), null));
            }
        } finally { getContext().deleteDatabase(database); }
    }

    public void testPartialRefreshKeepsOldGraphAcrossReopen() throws Exception {
        checkPartialRefresh(true);
    }

    public void testDisabledRefreshFailureKeepsCacheForReenable() throws Exception {
        checkPartialRefresh(false);
    }

    private void checkPartialRefresh(boolean enabled) throws Exception {
        Context context = getContext();
        String database = "partial-" + java.util.UUID.randomUUID() + ".db";
        String root = "https://example.test/root";
        JSONObject sub = new JSONObject().put("url", root).put("enabled", true);
        JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true)
                .put("subscriptions", new JSONArray().put(sub));
        var planner = new AdBlockListDirectives();
        boolean[] refresh = {false};
        OkHttpClient online = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            String body = path.equals("/root") ? (refresh[0] ? "!#include new" : "!#include old") : "||old.test^";
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(path.equals("/new") ? 503 : 200).message("test").body(ResponseBody.create(null, body)).build();
        }).build();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new AssertionError("Lost cached subscription");
        }).build();
        try {
            try (AdBlockLists lists = new AdBlockLists(context, online, database)) {
                lists.commit(lists.prepare(config, Collections.emptySet(), () -> true, planner, true));
                var before = lists.updateDates();
                String version = lists.snapshotVersion();
                refresh[0] = true;
                sub.put("enabled", enabled);
                var batch = lists.prepare(config, Collections.singleton(root), () -> true, planner, true);
                assertTrue(batch.failures.containsKey(root));
                assertFalse(batch.contentChanged);
                lists.commit(batch);
                assertEquals(before, lists.updateDates());
                assertEquals(version, lists.snapshotVersion());
                if (enabled) assertEquals("||old.test^\n", planner.expanded(batch.lists.getJSONObject(0), null));
                else assertEquals(1, batch.lists.length()); // Only custom rules.
            }
            try (AdBlockLists lists = new AdBlockLists(context, offline, database)) {
                sub.put("enabled", true);
                var restored = lists.prepare(config, Collections.emptySet(), () -> true, planner);
                assertEquals("||old.test^\n", planner.expanded(restored.lists.getJSONObject(0), null));
            }
        } finally { context.deleteDatabase(database); }
    }

    public void testIncludedGraphRefreshRollbackAndOfflineRestoreWithRealPlanner() throws Exception {
        Context context = getContext();
        String database = "chromix-test-includes.db";
        context.deleteDatabase(database);
        String root = "https://example.com/lists/root", child = "https://example.com/lists/child";
        int[] round = {0};
        List<String> requests = new ArrayList<>();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            String url = chain.request().url().toString();
            requests.add(url);
            boolean parent = url.equals(root);
            int code = round[0] == 0 ? 200 : parent ? 304 : round[0] == 2 ? 503 : 200;
            String body = parent ? "!#if env_firefox\n!#include absent\n!#else\n!#include child\n!#endif"
                    : round[0] == 0 ? "! Comment\n\n||old.test^" : "||new.test^";
            if (round[0] > 0) assertEquals("v" + (round[0] - 1), chain.request().header("If-None-Match"));
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("test").header("ETag", "v" + round[0])
                    .body(ResponseBody.create(null, code == 304 ? "" : body)).build();
        }).build();
        JSONObject config = AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions",
                new JSONArray().put(new JSONObject().put("url", root).put("title", "Test").put("enabled", true)));
        try (AdBlockLists lists = new AdBlockLists(context, client, database);
             AdBlockEngine candidate = new AdBlockEngine(getContext().getApplicationInfo(), new AdBlockListDirectives())) {
            AdBlockLists.Batch initial = lists.prepare(config, Collections.singleton(root), () -> true, new AdBlockListDirectives());
            candidate.prepare(config, initial.lists, null);
            lists.commit(initial);
            assertEquals(java.util.Arrays.asList(root, child), requests);
            assertEquals(child, initial.lists.getJSONObject(0).getJSONArray("documents").getJSONObject(0).getString("url"));
            round[0] = 1;
            AdBlockLists.Batch changed = lists.prepare(config, Collections.singleton(root), () -> true, new AdBlockListDirectives());
            assertEquals("||new.test^", changed.lists.getJSONObject(0).getJSONArray("documents").getJSONObject(0).getString("text"));
            lists.commit(changed);
            java.util.Map<String, Long> dates = lists.updateDates();
            round[0] = 2;
            try {
                lists.prepare(config, Collections.singleton(root), () -> true, new AdBlockListDirectives());
                fail("failed child must reject the entire update");
            } catch (AdBlockLists.UpdateFailure expected) { assertEquals(root, expected.url); }
            assertEquals(dates, lists.updateDates());
            int count = requests.size();
            AdBlockLists.Batch restored = lists.prepare(config, Collections.emptySet(), () -> true, new AdBlockListDirectives());
            assertEquals(count, requests.size());
            assertEquals("||new.test^", restored.lists.getJSONObject(0).getJSONArray("documents").getJSONObject(0).getString("text"));
            JSONObject request = new JSONObject().put("url", "https://old.test/image.png")
                    .put("originURL", "https://example.org/").put("topURL", "https://example.org/")
                    .put("type", "image");
            JSONObject decision = candidate.match(request, false).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("block", decision.getString("action"));
            JSONObject origin = decision.getJSONArray("origins").getJSONObject(0);
            assertEquals(root, origin.getString("source"));
            assertEquals(child, origin.getString("resource"));
            assertEquals(3, origin.getInt("line"));
            String details = AdBlockLogDetails.blockedDetails(AdBlockDecision.from(decision));
            assertEquals("Test", AdBlockLogDetails.primarySource(AdBlockDecision.from(decision)));
            assertEquals("||old.test^", AdBlockLogDetails.primaryRule(AdBlockDecision.from(decision)));
            assertTrue(details.contains("Test"));
            assertTrue(details.contains("子列表　" + child));
            assertTrue(details.contains("第 3 行"));
        } finally { context.deleteDatabase(database); }
    }

}
