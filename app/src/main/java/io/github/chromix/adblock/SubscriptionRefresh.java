// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockLists.*;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

/** One refresh. Concurrent downloads are private until an entire root has succeeded. */
final class SubscriptionRefresh {
    interface Cache {
        boolean hasCached(String url);
        Document cached(String url) throws Exception;
    }

    private record DownloadKey(String url, boolean restricted) {}

    private static final int TOTAL_BYTES = 128 * 1024 * 1024;
    private final Cache cache;
    private final SubscriptionDownload network;
    private final IncludePlanner planner;
    private final BooleanSupplier current;
    private final boolean allowPartial;
    private final SubscriptionBudget budget;
    private final Map<DownloadKey, SharedDownload> downloads = new HashMap<>();

    private final class SharedDownload {
        final DownloadKey key;
        final SubscriptionBudget.Reservation bytes = budget.new Reservation();
        final FutureTask<Document> task;
        int users;
        boolean accepted;
        SharedDownload(DownloadKey key, boolean refresh) {
            this.key = key;
            task = new FutureTask<>(() -> {
                try {
                    Document doc = network.download(key.url(), refresh ? cache.cached(key.url()) : null, current,
                            key.restricted() ? planner : null, bytes);
                    bytes.resize(doc.bodyBytes());
                    return doc;
                } catch (Exception failure) {
                    bytes.release();
                    throw failure;
                }
            });
        }
    }

    // A branch relinquishes only its own reference. Another root may still be waiting.
    private final class Read {
        final DownloadKey key;
        final Document saved;
        final SharedDownload shared;
        boolean consumed;
        Read(String url, boolean refresh, int depth, List<Read> reads) throws Exception {
            this.key = new DownloadKey(url, depth > 0);
            saved = refresh ? null : cached(url);
            synchronized (downloads) {
                shared = saved != null ? null : downloads.computeIfAbsent(key, k -> new SharedDownload(k, refresh));
                if (shared != null) {
                    shared.users++;
                    reads.add(this);
                }
            }
        }
        void prefetch(ExecutorService pool) {
            if (shared != null && !shared.task.isDone()) pool.execute(shared.task);
        }
        Document get() throws Exception {
            if (shared == null) return saved;
            shared.task.run();
            Document doc = await(shared.task);
            consumed = true;
            return doc;
        }

        // Keep successful roots available to later readers. A failed root owns
        // neither its completed downloads nor its speculative children.
        void finish(boolean success) {
            synchronized (downloads) {
                if (success && consumed) shared.accepted = true;
                if (--shared.users == 0 && !shared.accepted) {
                    downloads.remove(key, shared);
                    shared.task.cancel(true);
                    shared.bytes.release();
                }
            }
        }
    }
    private final Map<String, Document> committed = new HashMap<>();

    SubscriptionRefresh(AdBlockLists cache, SubscriptionDownload network, IncludePlanner planner,
                        BooleanSupplier current, boolean allowPartial) {
        this(cache, network, planner, current, allowPartial, new SubscriptionBudget(TOTAL_BYTES));
    }

    SubscriptionRefresh(AdBlockLists cache, SubscriptionDownload network, IncludePlanner planner,
                        BooleanSupplier current, boolean allowPartial, SubscriptionBudget budget) {
        this(new Cache() {
            @Override public boolean hasCached(String url) { return cache.hasCached(url); }
            @Override public Document cached(String url) throws Exception { return cache.cached(url); }
        }, network, planner, current, allowPartial, budget);
    }

    SubscriptionRefresh(Cache cache, SubscriptionDownload network, IncludePlanner planner,
                        BooleanSupplier current, boolean allowPartial, SubscriptionBudget budget) {
        this.budget = budget;
        this.cache = cache;
        this.network = network;
        this.planner = planner;
        this.current = current;
        this.allowPartial = allowPartial;
    }

    private record Root(String url, boolean enabled, boolean trusted, boolean refresh) {}
    private record Result(Root root, Map<String, Document> documents, Exception failure) {
        boolean writes() {
            return documents.values().stream().anyMatch(d -> d.change() != Change.CACHED);
        }
    }

    Batch prepare(JSONObject config, Set<String> refresh, ProgressListener progress) throws Exception {
        JSONArray sources = config.getJSONArray("subscriptions");
        List<Root> roots = new ArrayList<>();
        Set<String> requests = new HashSet<>();
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.getJSONObject(i);
            String url = source.getString("url");
            var root = new Root(url, source.getBoolean("enabled"), source.optBoolean("trusted")
                    && url.toLowerCase(Locale.ROOT).startsWith("https://"), refresh.contains(url));
            roots.add(root);
            if (root.refresh || (root.enabled && !cache.hasCached(url))) requests.add(url);
        }
        List<Result> results = collect(roots, requests, progress);
        downloads.clear();
        return publish(resolve(results), config.getString("customRules"));
    }

    private static ExecutorService pool(int size, String name) {
        return Executors.newFixedThreadPool(size, task -> {
            Thread thread = ReloadWorkers.thread(task, name);
            thread.setDaemon(true);
            return thread;
        });
    }

    private List<Result> collect(List<Root> roots, Set<String> requests, ProgressListener progress) throws Exception {
        int total = requests.size();
        if (progress != null && total > 0) progress.onDownloadProgress(0, total);
        AtomicInteger done = new AtomicInteger();
        ExecutorService workers = total > 1 ? pool(Math.min(6, total), "Adblock-dl-root") : null;
        ExecutorService children = workers == null ? null : pool(4, "Adblock-dl-child");
        try {
            List<FutureTask<Result>> jobs = new ArrayList<>();
            for (Root root : roots) {
                boolean download = requests.contains(root.url);
                var job = new FutureTask<>(() -> {
                    try { return load(root, children); }
                    finally {
                        if (download && progress != null)
                            progress.onDownloadProgress(done.incrementAndGet(), total);
                    }
                });
                jobs.add(job);
                if (workers != null && download) workers.execute(job);
            }
            for (int i = 0; i < roots.size(); i++) {
                if (workers == null || !requests.contains(roots.get(i).url)) jobs.get(i).run();
            }
            List<Result> results = new ArrayList<>();
            for (var job : jobs) results.add(await(job));
            return results;
        } finally {
            synchronized (downloads) {
                for (SharedDownload download : downloads.values()) download.task.cancel(true);
            }
            if (workers != null) workers.shutdownNow();
            if (children != null) children.shutdownNow();
        }
    }

    private static <T> T await(Future<T> task) throws Exception {
        try { return task.get(); }
        catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception ex) throw ex;
            if (failure.getCause() instanceof Error err) throw err;
            throw failure;
        }
    }

    // Share immutable bodies across readers. A refresh-only body need not stay resident after download.
    private synchronized Document cached(String url) throws Exception {
        if (!committed.containsKey(url)) committed.put(url, cache.cached(url));
        return committed.get(url);
    }

    private Result load(Root root, ExecutorService children) throws Exception {
        if (!root.enabled && !root.refresh) return committed(root, null);
        try {
            var docs = walk(root, null, children);
            return new Result(root, docs, null);
        } catch (CancellationException | InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            if (!allowPartial) throw new UpdateFailure(root.url, failure);
            return committed(root, failure);
        }
    }

    private Result committed(Root root, Exception failure) throws Exception {
        try {
            return new Result(root, walk(root, this::cached, null), failure);
        } catch (CancellationException | InterruptedException cancelled) {
            throw cancelled;
        } catch (Exception invalid) {
            if (!allowPartial) throw new UpdateFailure(root.url, invalid);
            return new Result(root, Map.of(), failure == null ? invalid : failure);
        }
    }

    private interface Reader { Document get(String url) throws Exception; }

    private Map<String, Document> walk(Root root, Reader offline, ExecutorService prefetch) throws Exception {
        Map<String, Document> docs = new LinkedHashMap<>();
        List<Read> reads = new ArrayList<>();
        boolean success = false;
        try {
            visit(root.url, root, offline, prefetch, docs, new HashSet<>(), 0, null, reads);
            success = true;
            return docs;
        } finally {
            for (Read read : reads) read.finish(success);
        }
    }

    private void visit(String url, Root root, Reader offline, ExecutorService prefetch, Map<String, Document> docs,
                       Set<String> stack, int depth, Read prefetched, List<Read> reads) throws Exception {
        if (!current.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new CancellationException();
        if (depth > 8) throw new IOException("订阅子列表层级超过 8 层");
        if (stack.contains(url)) throw new IOException("订阅子列表循环引用");
        if (docs.containsKey(url)) return;
        if (docs.size() >= 64) throw new IOException("单个订阅的文件数超过 64");
        Document doc;
        if (offline != null) doc = offline.get(url);
        else if (prefetched != null) doc = prefetched.get();
        else doc = new Read(url, root.refresh, depth, reads).get();
        if (doc == null) {
            if (depth == 0) return;
            throw new IOException("订阅子列表缓存不完整");
        }
        String target = doc.finalUrl();
        if (stack.contains(target)) throw new IOException("订阅子列表循环引用");
        docs.put(url, doc);
        JSONArray includes;
        synchronized (planner) {
            if (depth > 0) planner.redirect(url, target);
            if (!AdBlockLists.mayContainDirectives(doc.body())) return;
            includes = planner.urls(doc.body(), target);
        }
        stack.add(url);
        stack.add(target);
        Map<String, Read> pending = new LinkedHashMap<>();
        try {
            Set<String> unique = new LinkedHashSet<>();
            for (int i = 0; i < includes.length(); i++) unique.add(includes.getString(i));
            Iterator<String> next = unique.iterator();
            for (String child : unique) {
                if (prefetch != null && unique.size() > 1 && depth < 8) {
                    while (pending.size() < 4 && next.hasNext()) {
                        String candidate = next.next();
                        if (docs.containsKey(candidate) || stack.contains(candidate)) continue;
                        Read read = new Read(candidate, root.refresh, depth + 1, reads);
                        pending.put(candidate, read);
                        read.prefetch(prefetch);
                    }
                }
                visit(child, root, offline, prefetch, docs, stack, depth + 1, pending.remove(child), reads);
            }
        } finally {
            stack.remove(url);
            stack.remove(target);
        }
    }

    // SQLite has one row per URL. Resolve shared references before deriving writes or compile inputs.
    private List<Result> resolve(List<Result> results) throws Exception {
        while (true) {
            Map<String, Document> accepted = new HashMap<>();
            for (Result res : results) {
                for (Document doc : res.documents.values()) {
                    if (doc.change() != Change.CACHED) accepted.put(doc.url(), doc);
                    else accepted.putIfAbsent(doc.url(), doc);
                }
            }
            List<Result> resolved = new ArrayList<>();
            for (Result res : results) {
                if (res.documents.values().stream().noneMatch(doc -> doc.change() == Change.CACHED
                        && accepted.get(doc.url()).change() != Change.CACHED)) {
                    resolved.add(res);
                    continue;
                }
                try {
                    var docs = walk(res.root, accepted::get, null);
                    resolved.add(new Result(res.root, docs, res.failure));
                } catch (CancellationException | InterruptedException cancelled) {
                    throw cancelled;
                } catch (Exception failure) {
                    if (!allowPartial) throw new UpdateFailure(res.root.url, failure);
                    rollbackConnected(results, res, failure);
                    break;
                }
            }
            if (resolved.size() == results.size()) return resolved;
        }
    }

    // Old includes can connect more writers. Each retry removes at least one accepted download.
    private void rollbackConnected(List<Result> results, Result failed, Exception cause) throws Exception {
        Set<String> affected = new HashSet<>(failed.documents.keySet());
        boolean expanded;
        do {
            expanded = false;
            for (int i = 0; i < results.size(); i++) {
                Result res = results.get(i);
                if (Collections.disjoint(affected, res.documents.keySet())) continue;
                expanded |= affected.addAll(res.documents.keySet());
                if (!res.writes()) continue;
                Result old = committed(res.root, cause);
                results.set(i, old);
                expanded |= affected.addAll(old.documents.keySet());
            }
        } while (expanded);
    }

    private Batch publish(List<Result> results, String customRules) throws Exception {
        Map<String, Document> documents = new LinkedHashMap<>();
        long bytes = 0;
        for (Result res : results) {
            for (Document doc : res.documents.values()) {
                if (documents.putIfAbsent(doc.url(), doc) != null) continue;
                bytes += doc.bodyBytes();
                if (documents.size() > 512 || bytes > TOTAL_BYTES)
                    throw new IllegalArgumentException("广告订阅缓存超过容量限制");
            }
        }
        Batch batch = new Batch(documents);
        for (Result res : results) {
            Root root = res.root;
            if (res.failure != null) {
                batch.failures.put(root.url, AdBlockService.message(res.failure));
                batch.failureDetails.add(ModuleLog.safeUrl(root.url) + "　" + ModuleLog.failureDetails(res.failure));
            }
            Document parent = res.documents.get(root.url);
            if (!root.enabled || parent == null) continue;
            if (res.failure == null && parent.change() != Change.CACHED) batch.refreshed.add(root.url);
            JSONArray children = new JSONArray();
            for (Document doc : res.documents.values()) {
                if (!doc.url().equals(root.url)) children.put(doc.json());
            }
            boolean trusted = root.trusted && parent.finalUrl().toLowerCase(Locale.ROOT).startsWith("https://");
            batch.lists.put(new JSONObject().put("id", root.url).put("finalURL", parent.finalUrl())
                    .put("trusted", trusted).put("text", parent.body()).put("documents", children));
        }
        batch.lists.put(new JSONObject().put("id", "user-rules").put("trusted", true).put("text", customRules));
        return batch;
    }
}
