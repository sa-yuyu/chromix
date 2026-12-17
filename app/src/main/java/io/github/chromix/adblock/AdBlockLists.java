// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;


import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.core.SafeNetworkDns;
import io.github.chromix.core.HttpStatusCarrier;
import io.github.chromix.core.ModuleLog;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import okhttp3.*;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Separate rebuildable cache with concurrent/hedged fetches and incremental commits. */
public final class AdBlockLists extends SQLiteOpenHelper {
    private static final int LIST_BYTES = 32 * 1024 * 1024, TOTAL_BYTES = 128 * 1024 * 1024;
    private static final int CACHE_READ_CHUNK_BYTES = 1024 * 1024;
    private final OkHttpClient http;

    interface ProgressListener {
        void onDownloadProgress(int completed, int total);
    }


    private record ListRow(ContentValues values, int bodyBytes) {}
    private record DownloadOutcome(ListRow row, boolean fromNetwork, boolean contentChanged, boolean checkedOnly) {
        static DownloadOutcome cached(ListRow row) { return new DownloadOutcome(row, false, false, false); }
    }

    private static final class SubscriptionHttpError extends java.io.IOException implements HttpStatusCarrier {
        private final int status;
        SubscriptionHttpError(int status) {
            super("订阅 HTTP " + status);
            this.status = status;
        }
        @Override public int httpStatus() { return status; }
    }


    static final class Batch {
        final List<String> refreshed = new ArrayList<>();
        final Map<String, String> failures = new LinkedHashMap<>();
        final List<String> failureDetails = new ArrayList<>();
        final JSONArray lists = new JSONArray();
        final List<ContentValues> rows = new ArrayList<>();
        final Set<String> dirtyUrls = new HashSet<>();
        final Set<String> checkedOnlyUrls = new HashSet<>();
        boolean contentChanged;
        boolean incremental;
    }
    AdBlockLists(Context context) {
        this(context, new OkHttpClient.Builder()
                .dns(SafeNetworkDns.PUBLIC_ONLY)
                .followRedirects(false).followSslRedirects(false)
                .cookieJar(CookieJar.NO_COOKIES)
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(12, TimeUnit.SECONDS)
                .callTimeout(20, TimeUnit.SECONDS).build());
    }
    AdBlockLists(Context context, OkHttpClient http) {
        this(context, http, "chrome-adblock-cache.db");
    }
    AdBlockLists(Context context, OkHttpClient http, String databaseName) {
        super(context, databaseName, null, 2);
        this.http = http;
    }
    @Override public synchronized void close() {
        http.dispatcher().cancelAll();
        http.connectionPool().evictAll();
        super.close();
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE lists (url TEXT PRIMARY KEY, final_url TEXT NOT NULL, body TEXT NOT NULL, etag TEXT, modified TEXT, checked INTEGER NOT NULL)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int version) { db.execSQL("DELETE FROM lists"); }

    @Override public void onOpen(SQLiteDatabase db) {
        super.onOpen(db);
        db.execSQL("CREATE TABLE IF NOT EXISTS snapshot_version (id INTEGER PRIMARY KEY, token TEXT NOT NULL)");
        db.execSQL("INSERT OR IGNORE INTO snapshot_version VALUES (1, hex(randomblob(16)))");
    }

    String snapshotVersion() {
        return android.database.DatabaseUtils.stringForQuery(getReadableDatabase(),
                "SELECT token FROM snapshot_version WHERE id=1", null);
    }

    private synchronized boolean hasCached(String url) {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT 1 FROM lists WHERE url=? LIMIT 1", new String[]{url})) {
            return c.moveToFirst();
        }
    }

    private synchronized ListRow cached(String url) throws Exception {
        ContentValues row = new ContentValues(); int length;
        // Do not put a whole multi-MiB list into Android's small CursorWindow.
        try (Cursor c = getReadableDatabase().query("lists", new String[]{"url", "final_url", "etag", "modified", "checked", "length(CAST(body AS BLOB)) AS bytes"},
                "url=?", new String[]{url}, null, null, null)) {
            if (!c.moveToFirst()) return null;
            for (String key : new String[]{"url", "final_url", "etag", "modified"}) row.put(key, c.getString(c.getColumnIndexOrThrow(key)));
            row.put("checked", c.getLong(c.getColumnIndexOrThrow("checked")));
            length = c.getInt(c.getColumnIndexOrThrow("bytes"));
        }
        if (length < 1 || length > LIST_BYTES) throw new java.io.IOException("订阅缓存大小无效");
        byte[] body = new byte[length];
        for (int offset = 0; offset < length;) {
            try (Cursor c = getReadableDatabase().rawQuery("SELECT substr(CAST(body AS BLOB), ?, ?) FROM lists WHERE url=?",
                    new String[]{String.valueOf(offset + 1), String.valueOf(Math.min(CACHE_READ_CHUNK_BYTES, length - offset)), url})) {
                if (!c.moveToFirst()) throw new java.io.IOException("订阅缓存不完整");
                byte[] chunk = c.getBlob(0);
                if (chunk == null || chunk.length == 0 || chunk.length > length - offset)
                    throw new java.io.IOException("订阅缓存不完整");
                System.arraycopy(chunk, 0, body, offset, chunk.length);
                offset += chunk.length;
            }
        }
        row.put("body", StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body)).toString());
        return new ListRow(row, length);
    }
    Map<String, Long> updateDates() {
        Map<String, Long> dates = new HashMap<>();
        try (Cursor cursor = getReadableDatabase().query("lists", new String[]{"url", "checked"},
                null, null, null, null, null)) {
            while (cursor.moveToNext()) dates.put(cursor.getString(0), cursor.getLong(1));
        }
        return dates;
    }

    public static Set<String> enabledSources(JSONObject config) {
        Set<String> urls = new LinkedHashSet<>();
        JSONArray sources = config.optJSONArray("subscriptions");
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.optJSONObject(i);
            if (source.optBoolean("enabled")) urls.add(source.optString("url"));
        }
        return urls;
    }

    static boolean mayContainDirectives(String body) {
        return body != null && body.contains("!#");
    }


    interface IncludePlanner {
        JSONArray urls(String text, String url) throws Exception;
        void redirect(String url, String next) throws Exception;
    }

    Batch prepare(JSONObject config, Set<String> refresh, java.util.function.BooleanSupplier current,
                  IncludePlanner planner) throws Exception {
        return prepare(config, refresh, current, planner, false, null);
    }

    Batch prepare(JSONObject config, Set<String> refresh, java.util.function.BooleanSupplier current,
                  IncludePlanner planner, boolean toleratePartialFailures) throws Exception {
        return prepare(config, refresh, current, planner, toleratePartialFailures, null);
    }

    Batch prepare(JSONObject config, Set<String> refresh, java.util.function.BooleanSupplier current,
                  IncludePlanner planner, boolean toleratePartialFailures, ProgressListener progress) throws Exception {
        Batch batch = new Batch();
        batch.incremental = true;
        JSONArray subscriptions = config.getJSONArray("subscriptions");
        List<JSONObject> ordered = new ArrayList<>();
        for (int i = 0; i < subscriptions.length(); i++) ordered.add(subscriptions.getJSONObject(i));
        ordered.sort(Comparator.comparingInt(s -> refresh.contains(s.optString("url")) ? 0
                : s.optBoolean("enabled") ? 1 : 2));

        ConcurrentHashMap<String, CompletableFuture<DownloadOutcome>> activeFetches = new ConcurrentHashMap<>();
        ConcurrentHashMap<String, DownloadOutcome> downloadedByUrl = new ConcurrentHashMap<>();
        Object plannerLock = new Object();

        class SubResult {
            final String url;
            final boolean enabled;
            final boolean trustedSub;
            final LinkedHashMap<String, ListRow> members = new LinkedHashMap<>();
            final Set<String> refreshedUrls = new HashSet<>();
            final Set<String> dirty = new HashSet<>();
            final Set<String> checkedOnly = new HashSet<>();
            boolean contentChanged;
            Exception partialFailure;
            UpdateFailure fatalFailure;

            SubResult(String url, boolean enabled, boolean trustedSub) {
                this.url = url; this.enabled = enabled; this.trustedSub = trustedSub;
            }
        }

        boolean[] needsNetwork = new boolean[ordered.size()];
        int downloadSubs = 0;
        for (int i = 0; i < ordered.size(); i++) {
            JSONObject sub = ordered.get(i);
            String url = sub.getString("url");
            boolean enabled = sub.getBoolean("enabled");
            boolean reload = refresh.contains(url);
            if (reload || (enabled && !hasCached(url))) {
                needsNetwork[i] = true;
                downloadSubs++;
            }
        }

        boolean useConcurrency = downloadSubs > 1;
        final int totalDownloads = downloadSubs;
        ExecutorService rootPool = useConcurrency ? Executors.newFixedThreadPool(Math.min(6, totalDownloads),
                task -> { Thread t = ReloadWorkers.thread(task, "Adblock-dl-root"); t.setDaemon(true); return t; }) : null;
        ExecutorService childPool = useConcurrency ? Executors.newFixedThreadPool(4,
                task -> { Thread t = ReloadWorkers.thread(task, "Adblock-dl-child"); t.setDaemon(true); return t; }) : null;
        AtomicInteger completedDownloads = new AtomicInteger();
        if (progress != null && totalDownloads > 0) progress.onDownloadProgress(0, totalDownloads);

        class Resolver {
            DownloadOutcome fetch(String url, boolean reload, int depth) throws Exception {
                if (!reload) {
                    DownloadOutcome already = downloadedByUrl.get(url);
                    if (already != null) return already;
                    ListRow prev = cached(url);
                    if (prev != null) return DownloadOutcome.cached(prev);
                }
                CompletableFuture<DownloadOutcome> created = new CompletableFuture<>();
                CompletableFuture<DownloadOutcome> existing = activeFetches.putIfAbsent(url, created);
                if (existing != null) {
                    try { return existing.get(); }
                    catch (ExecutionException ee) {
                        if (ee.getCause() instanceof Exception ex) throw ex;
                        if (ee.getCause() instanceof Error err) throw err;
                        throw new RuntimeException(ee.getCause());
                    }
                }
                try {
                    DownloadOutcome prevOutcome = downloadedByUrl.get(url);
                    ListRow previous = prevOutcome != null ? prevOutcome.row() : cached(url);
                    DownloadOutcome outcome = download(url, previous, current, depth == 0 ? null : planner, plannerLock);
                    downloadedByUrl.put(url, outcome);
                    created.complete(outcome);
                    return outcome;
                } catch (Throwable failure) {
                    activeFetches.remove(url, created);
                    created.completeExceptionally(failure);
                    if (failure instanceof Exception ex) throw ex;
                    if (failure instanceof Error err) throw err;
                    throw new RuntimeException(failure);
                }
            }

            void visit(String url, boolean enabled, boolean reload, int depth,
                       SubResult out, Set<String> stack, Map<String, ListRow> resolved) throws Exception {
                if (!current.getAsBoolean()) throw new CancellationException();
                if (depth > 8) throw new java.io.IOException("订阅子列表层级超过 8 层");
                if (stack.contains(url)) throw new java.io.IOException("订阅子列表循环引用");
                if (out.members.containsKey(url)) return;
                if (out.members.size() >= 64) throw new java.io.IOException("单个订阅的文件数超过 64");
                DownloadOutcome outcome;
                if (resolved != null) {
                    ListRow row = resolved.get(url);
                    if (row == null) throw new java.io.IOException("订阅子列表缓存不完整");
                    outcome = DownloadOutcome.cached(row);
                } else if (enabled || reload) {
                    outcome = fetch(url, reload, depth);
                    // A child may already have been downloaded by a prefetch or another root.
                    if (outcome.fromNetwork()) {
                        out.refreshedUrls.add(url);
                        if (outcome.contentChanged()) out.contentChanged = true;
                        if (outcome.checkedOnly()) out.checkedOnly.add(url);
                        else out.dirty.add(url);
                    }
                } else {
                    // A failed refresh may have staged a new parent without all of its children.
                    // Only walk the committed graph for rollback and disabled subscriptions.
                    ListRow row = cached(url);
                    if (row == null) {
                        if (depth == 0) return;
                        throw new java.io.IOException("订阅子列表缓存不完整");
                    }
                    outcome = DownloadOutcome.cached(row);
                }
                ContentValues row = outcome.row().values();
                String finalURL = row.getAsString("final_url");
                if (depth > 0) {
                    synchronized (plannerLock) { planner.redirect(url, finalURL); }
                }
                if (stack.contains(finalURL)) throw new java.io.IOException("订阅子列表循环引用");
                out.members.put(url, outcome.row());
                String body = row.getAsString("body");
                if (!mayContainDirectives(body)) return;
                stack.add(url); stack.add(finalURL);
                JSONArray children;
                synchronized (plannerLock) { children = planner.urls(body, finalURL); }
                Map<String, Throwable> prefetchFailures = null;
                if (childPool != null && children.length() > 1 && (enabled || reload)) {
                    prefetchFailures = new ConcurrentHashMap<>();
                    Map<String, Throwable> failures = prefetchFailures;
                    List<Future<?>> prefetches = new ArrayList<>();
                    for (int i = 0; i < children.length(); i++) {
                        String childUrl = children.getString(i);
                        prefetches.add(childPool.submit(() -> {
                            try { fetch(childUrl, reload, depth + 1); }
                            catch (Throwable error) { failures.put(childUrl, error); }
                        }));
                    }
                    for (Future<?> f : prefetches) {
                        try { f.get(); } catch (ExecutionException ignored) { }
                    }
                }
                for (int i = 0; i < children.length(); i++) {
                    String childUrl = children.getString(i);
                    Throwable prefetchedFailure = prefetchFailures == null ? null : prefetchFailures.get(childUrl);
                    if (prefetchedFailure != null) {
                        if (prefetchedFailure instanceof Exception ex) throw ex;
                        if (prefetchedFailure instanceof Error err) throw err;
                        throw new RuntimeException(prefetchedFailure);
                    }
                    visit(childUrl, enabled, reload, depth + 1, out, stack, resolved);
                }
                stack.remove(url); stack.remove(finalURL);
            }

            SubResult rollback(SubResult original, Exception failure) {
                SubResult cached = new SubResult(original.url, original.enabled, original.trustedSub);
                cached.partialFailure = failure;
                try { visit(original.url, false, false, 0, cached, new HashSet<>(), null); }
                catch (CancellationException cancelled) { throw cancelled; }
                catch (Exception ignored) { cached.members.clear(); }
                return cached;
            }

            // One URL has one committed row. Roll back all connected writers, including
            // writers reached only through a parent's old includes, before merging again.
            void rollbackShared(List<SubResult> results, SubResult failed, Exception cause) throws Exception {
                Set<String> affected = new HashSet<>(failed.members.keySet());
                boolean changed;
                do {
                    changed = false;
                    for (int i = 0; i < results.size(); i++) {
                        SubResult res = results.get(i);
                        if (Collections.disjoint(affected, res.members.keySet())) continue;
                        changed |= affected.addAll(res.members.keySet());
                        if (res.refreshedUrls.isEmpty()) continue;
                        SubResult cached = rollback(res, cause);
                        results.set(i, cached);
                        changed |= affected.addAll(cached.members.keySet());
                    }
                } while (changed);
            }

            SubResult runSubscription(JSONObject subscription, boolean reload, boolean countProgress) {
                String url = subscription.optString("url");
                boolean enabled = subscription.optBoolean("enabled");
                boolean trustedSub = subscription.optBoolean("trusted")
                        && url.toLowerCase(Locale.ROOT).startsWith("https://");
                SubResult res = new SubResult(url, enabled, trustedSub);
                try {
                    visit(url, enabled, reload, 0, res, new HashSet<>(), null);
                } catch (CancellationException cancelled) {
                    res.fatalFailure = new UpdateFailure(url, cancelled);
                } catch (Exception failure) {
                    if (!toleratePartialFailures) {
                        res.fatalFailure = new UpdateFailure(url, failure);
                    } else {
                        try { res = rollback(res, failure); }
                        catch (CancellationException cancelled) { res.fatalFailure = new UpdateFailure(url, cancelled); }
                    }
                } finally {
                    if (countProgress && progress != null) {
                        progress.onDownloadProgress(completedDownloads.incrementAndGet(), totalDownloads);
                    }
                }
                return res;
            }
        }

        Resolver resolver = new Resolver();
        List<SubResult> results = new ArrayList<>(Collections.nCopies(ordered.size(), null));
        try {
            if (useConcurrency) {
                List<Future<SubResult>> futures = new ArrayList<>(ordered.size());
                for (int i = 0; i < ordered.size(); i++) {
                    final int idx = i;
                    JSONObject sub = ordered.get(i);
                    boolean reload = refresh.contains(sub.getString("url"));
                    if (needsNetwork[i]) {
                        futures.add(rootPool.submit(() -> resolver.runSubscription(sub, reload, true)));
                    } else {
                        futures.add(null);
                    }
                }
                for (int i = 0; i < ordered.size(); i++) {
                    if (!needsNetwork[i]) {
                        JSONObject sub = ordered.get(i);
                        results.set(i, resolver.runSubscription(sub, refresh.contains(sub.getString("url")), false));
                    }
                }
                for (int i = 0; i < ordered.size(); i++) {
                    Future<SubResult> f = futures.get(i);
                    if (f != null) results.set(i, f.get());
                }
            } else {
                for (int i = 0; i < ordered.size(); i++) {
                    JSONObject sub = ordered.get(i);
                    results.set(i, resolver.runSubscription(sub, refresh.contains(sub.getString("url")), needsNetwork[i]));
                }
            }
        } finally {
            if (rootPool != null) rootPool.shutdownNow();
            if (childPool != null) childPool.shutdownNow();
        }

        for (SubResult res : results) {
            if (res.fatalFailure != null) {
                if (res.fatalFailure.getCause() instanceof CancellationException cancelled) throw cancelled;
                throw res.fatalFailure;
            }
        }

        Map<String, ListRow> rows = new LinkedHashMap<>();
        // Validate shared replacements before publishing any per-root state to the batch.
        // A failed pass discards its temporary graphs and retries with committed rows only
        // for the affected component. Each retry removes at least one network result.
        merge: while (true) {
            rows.clear();
            int totalBytes = 0;
            Set<String> refreshed = new HashSet<>();
            for (SubResult res : results) {
                refreshed.addAll(res.refreshedUrls);
                for (Map.Entry<String, ListRow> entry : res.members.entrySet()) {
                    String url = entry.getKey();
                    if (rows.containsKey(url) && !res.refreshedUrls.contains(url)) continue;
                    ListRow row = entry.getValue();
                    ListRow previous = rows.put(url, row);
                    if (previous != null) totalBytes -= previous.bodyBytes();
                    totalBytes += row.bodyBytes();
                    if (rows.size() > 512 || totalBytes > TOTAL_BYTES)
                        throw new IllegalArgumentException("广告订阅缓存超过容量限制");
                }
            }
            Map<SubResult, SubResult> replacements = new HashMap<>();
            for (SubResult res : results) {
                if (res.members.entrySet().stream().noneMatch(e -> refreshed.contains(e.getKey())
                        && rows.get(e.getKey()) != e.getValue()))
                    continue;
                SubResult merged = new SubResult(res.url, res.enabled, res.trustedSub);
                try {
                    resolver.visit(res.url, false, false, 0, merged, new HashSet<>(), rows);
                    replacements.put(res, merged);
                } catch (CancellationException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    if (!toleratePartialFailures) throw new UpdateFailure(res.url, failure);
                    resolver.rollbackShared(results, res, failure);
                    continue merge;
                }
            }
            replacements.forEach((res, merged) -> {
                res.members.clear();
                res.members.putAll(merged.members);
            });
            break;
        }

        Map<String, JSONObject> compiledLists = new HashMap<>();
        Set<String> reachable = new HashSet<>();
        for (SubResult res : results) {
            if (res.partialFailure != null) {
                batch.failures.put(res.url, AdBlockService.message(res.partialFailure));
                batch.failureDetails.add(ModuleLog.safeUrl(res.url) + "　" + ModuleLog.failureDetails(res.partialFailure));
            }
            if (res.contentChanged) batch.contentChanged = true;
            batch.dirtyUrls.addAll(res.dirty);
            batch.checkedOnlyUrls.addAll(res.checkedOnly);
            if (!res.members.containsKey(res.url)) continue;
            reachable.addAll(res.members.keySet());
            if (!res.enabled) continue;
            ContentValues row = res.members.get(res.url).values();
            if (res.refreshedUrls.contains(res.url)) batch.refreshed.add(res.url);
            String finalUrl = row.getAsString("final_url");
            boolean effectiveTrusted = res.trustedSub && finalUrl != null
                    && finalUrl.toLowerCase(Locale.ROOT).startsWith("https://");
            JSONArray documents = new JSONArray();
            for (Map.Entry<String, ListRow> entry : res.members.entrySet()) {
                if (entry.getKey().equals(res.url)) continue;
                ContentValues child = entry.getValue().values();
                documents.put(new JSONObject()
                        .put("url", child.getAsString("url"))
                        .put("finalURL", child.getAsString("final_url"))
                        .put("text", child.getAsString("body")));
            }
            compiledLists.put(res.url, new JSONObject().put("id", res.url).put("finalURL", finalUrl)
                    .put("trusted", effectiveTrusted)
                    .put("text", row.getAsString("body")).put("documents", documents));
        }
        // Dirty wins over checkedOnly if a shared child was refreshed differently.
        batch.checkedOnlyUrls.removeAll(batch.dirtyUrls);
        for (int i = 0; i < subscriptions.length(); i++) {
            JSONObject compiled = compiledLists.get(subscriptions.getJSONObject(i).getString("url"));
            if (compiled != null) batch.lists.put(compiled);
        }
        rows.forEach((url, row) -> {
            if (reachable.contains(url)) batch.rows.add(row.values());
        });
        batch.lists.put(new JSONObject().put("id", "user-rules").put("trusted", true)
                .put("text", config.getString("customRules")));
        return batch;
    }

    static final class UpdateFailure extends java.io.IOException {
        final String url;
        UpdateFailure(String url, Exception cause) {
            super(cause.getMessage(), cause);
            this.url = url;
        }
    }

    void commit(Batch batch) {
        commit(batch, () -> true);
    }

    String commit(Batch batch, java.util.function.BooleanSupplier current) {
        SQLiteDatabase db = getWritableDatabase(); db.beginTransaction();
        try {
            boolean changed = !batch.incremental || !batch.dirtyUrls.isEmpty();
            if (!batch.incremental) {
                db.delete("lists", null, null);
                for (ContentValues row : batch.rows) db.insertOrThrow("lists", null, row);
            } else {
                Set<String> keep = new HashSet<>();
                for (ContentValues row : batch.rows) keep.add(row.getAsString("url"));
                List<String> stale = new ArrayList<>();
                try (Cursor cursor = db.query("lists", new String[]{"url"}, null, null, null, null, null)) {
                    while (cursor.moveToNext()) {
                        String existingUrl = cursor.getString(0);
                        if (!keep.contains(existingUrl)) stale.add(existingUrl);
                    }
                }
                for (String staleUrl : stale) db.delete("lists", "url=?", new String[]{staleUrl});
                changed |= !stale.isEmpty();
                for (ContentValues row : batch.rows) {
                    String rowUrl = row.getAsString("url");
                    if (batch.checkedOnlyUrls.contains(rowUrl)) {
                        ContentValues checkedOnly = new ContentValues();
                        checkedOnly.put("checked", row.getAsLong("checked"));
                        if (db.update("lists", checkedOnly, "url=?", new String[]{rowUrl}) == 0) {
                            db.insertOrThrow("lists", null, row);
                            changed = true;
                        }
                    } else if (batch.dirtyUrls.contains(rowUrl)) {
                        db.replaceOrThrow("lists", null, row);
                    }
                }
            }
            if (!current.getAsBoolean()) throw new CancellationException();
            if (changed) db.execSQL("UPDATE snapshot_version SET token=hex(randomblob(16)) WHERE id=1");
            String version = snapshotVersion();
            db.setTransactionSuccessful();
            return version;
        } finally { db.endTransaction(); }
    }


    static void checkDownloadSize(long bytes) throws java.io.IOException {
        if (bytes > LIST_BYTES) throw new java.io.IOException("单个订阅超过 " + (LIST_BYTES / (1024 * 1024)) + " MiB");
    }

    private DownloadOutcome download(String address, ListRow previousRow,
                                     java.util.function.BooleanSupplier current,
                                     IncludePlanner include, Object plannerLock) throws Exception {
        ContentValues previous = previousRow == null ? null : previousRow.values();
        HttpUrl url = HttpUrl.get(address);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        for (int redirects = 0; redirects <= 5; redirects++) {
            if (url.username().length() != 0 || url.password().length() != 0) throw new IllegalArgumentException("订阅网址不能包含账号密码");
            if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
            Request.Builder request = new Request.Builder().url(url).header("Accept", "text/plain");
            boolean conditional = previous != null && url.toString().equals(previous.getAsString("final_url"))
                    && (previous.getAsString("etag") != null || previous.getAsString("modified") != null);
            if (conditional) {
                String etag = previous.getAsString("etag"), modified = previous.getAsString("modified");
                if (etag != null) request.header("If-None-Match", etag);
                if (modified != null) request.header("If-Modified-Since", modified);
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new java.io.IOException("订阅下载超时");
            Call call = http.newCall(request.build()); call.timeout().timeout(remaining, TimeUnit.NANOSECONDS);
            if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) {
                call.cancel();
                throw new CancellationException();
            }
            try (Response response = call.execute()) {
                if (response.code() == 304 && conditional) {
                    ContentValues row = new ContentValues(previous); row.put("checked", System.currentTimeMillis());
                    return new DownloadOutcome(new ListRow(row, previousRow.bodyBytes()), true, false, true);
                }
                if (response.code() >= 300 && response.code() <= 399) {
                    String location = response.header("Location");
                    HttpUrl next = location == null ? null : url.resolve(location);
                    if (redirects == 5 || next == null || url.isHttps() && !next.isHttps()) throw new java.io.IOException("订阅重定向无效");
                    if (include != null) {
                        if (plannerLock != null) {
                            synchronized (plannerLock) { include.redirect(address, next.toString()); }
                        } else {
                            include.redirect(address, next.toString());
                        }
                    }
                    url = next; continue;
                }
                ResponseBody body = response.body();
                if (response.code() != 200) throw new SubscriptionHttpError(response.code());
                if (body == null) throw new java.io.IOException("订阅响应体为空");
                String type = response.header("Content-Type", "").toLowerCase(Locale.ROOT);
                if (type.contains("text/html") || type.contains("application/xhtml")) throw new java.io.IOException("订阅不是规则文本");
                checkDownloadSize(body.contentLength());
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream input = body.byteStream()) {
                    byte[] buffer = new byte[16384]; int count;
                    while ((count = input.read(buffer)) != -1) {
                        if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) { call.cancel(); throw new CancellationException(); }
                        checkDownloadSize(out.size() + count);
                        out.write(buffer, 0, count);
                    }
                }
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString();
                int bodyBytes = out.size();
                if (text.startsWith("\ufeff")) {
                    text = text.substring(1);
                    bodyBytes -= 3;
                }
                int first = 0;
                while (first < text.length() && text.charAt(first) <= ' ') first++;
                if (first == text.length() || text.charAt(first) == '<') throw new java.io.IOException("订阅返回了空文本或网页");
                String finalUrl = url.toString();
                String etag = response.header("ETag");
                String modified = response.header("Last-Modified");
                String prevBody = previous == null ? null : previous.getAsString("body");
                // The final URL also determines relative includes and the compiled list's origin.
                boolean contentChanged = prevBody == null || !prevBody.equals(text)
                        || !Objects.equals(previous.getAsString("final_url"), finalUrl);
                boolean headersChanged = previous == null || !Objects.equals(previous.getAsString("etag"), etag)
                        || !Objects.equals(previous.getAsString("modified"), modified);
                boolean checkedOnly = !contentChanged && !headersChanged;
                ContentValues row = new ContentValues(); row.put("url", address); row.put("final_url", finalUrl);
                row.put("body", text); row.put("etag", etag); row.put("modified", modified);
                row.put("checked", System.currentTimeMillis());
                return new DownloadOutcome(new ListRow(row, bodyBytes), true, contentChanged, checkedOnly);
            } catch (Exception failure) {
                if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
                throw failure;
            }
        }
        throw new java.io.IOException("订阅重定向过多");
    }
}
