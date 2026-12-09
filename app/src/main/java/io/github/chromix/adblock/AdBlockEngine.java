// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.content.Context;
import androidx.javascriptengine.IsolateStartupParameters;
import androidx.javascriptengine.JavaScriptIsolate;
import androidx.javascriptengine.JavaScriptSandbox;
import com.google.common.util.concurrent.ListenableFuture;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/** Private V8 isolates supplied by System WebView; never evaluates in a Chrome tab. */
final class AdBlockEngine implements AutoCloseable, AdBlockLists.IncludePlanner {
    static final class Factory implements AutoCloseable {
        private final Context context;
        private JavaScriptSandbox sandbox;
        private int borrowers;
        Factory(Context context) { this.context = context; }

        // Called on preparation/test workers, never the CDP reader/UI thread.
        synchronized AdBlockEngine create() throws Exception {
            AdBlockResources.ensureLoaded();
            if (sandbox == null) {
                if (!JavaScriptSandbox.isSupported()) throw new IllegalStateException("系统 WebView 不支持 JavaScriptSandbox");
                ListenableFuture<JavaScriptSandbox> pending = JavaScriptSandbox.createConnectedInstanceAsync(context);
                try { sandbox = pending.get(15, TimeUnit.SECONDS); }
                catch (Exception failure) { pending.cancel(false); throw failure; }
                for (String feature : new String[]{JavaScriptSandbox.JS_FEATURE_PROMISE_RETURN,
                        JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT,
                        JavaScriptSandbox.JS_FEATURE_ISOLATE_TERMINATION,
                        JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE}) {
                    if (!sandbox.isFeatureSupported(feature)) { close(); throw new IllegalStateException("系统 WebView 缺少广告引擎能力：" + feature); }
                }
            }
            IsolateStartupParameters params = new IsolateStartupParameters();
            if (sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_ISOLATE_MAX_HEAP_SIZE)) {
                params.setMaxHeapSizeBytes(384L * 1024 * 1024);
            }
            if (sandbox.isFeatureSupported(JavaScriptSandbox.JS_FEATURE_EVALUATE_WITHOUT_TRANSACTION_LIMIT)) {
                params.setMaxEvaluationReturnSizeBytes(8 * 1024 * 1024);
            }
            JavaScriptIsolate isolate = sandbox.createIsolate(params);
            try {
                String prefix = "globalThis.__adblockSession=" + JSONObject.quote(UUID.randomUUID().toString()) + ";\n";
                String loaded = isolate.evaluateJavaScriptAsync(prefix + resource("engine.js")).get(30, TimeUnit.SECONDS);
                if (!"ready".equals(loaded)) throw new IllegalStateException("广告引擎初始化未确认");
                return new AdBlockEngine(isolate, sandbox.isFeatureSupported(
                        JavaScriptSandbox.JS_FEATURE_PROVIDE_CONSUME_ARRAY_BUFFER));
            } catch (Exception failure) {
                isolate.close();
                Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
                if (cause instanceof androidx.javascriptengine.SandboxDeadException) close();
                throw failure;
            }
        }
        // Diagnostics reuse the process-wide connection but own their isolates. A borrow
        // starts before create(), so a queued service-disable cannot close a live test.
        synchronized void retain() { borrowers++; }
        synchronized void release() {
            if (borrowers <= 0) throw new IllegalStateException("Unbalanced sandbox borrow");
            borrowers--;
        }
        synchronized void closeIfUnused() { if (borrowers == 0) close(); }
        synchronized void discardOnFailure(Throwable failure) {
            for (int depth = 0; failure != null && depth < 8; depth++, failure = failure.getCause())
                if (failure instanceof androidx.javascriptengine.SandboxDeadException) { close(); return; }
        }
        @Override public synchronized void close() { if (sandbox != null) { sandbox.close(); sandbox = null; } }
    }
    JSONObject status;
    JSONObject scriptlets = new JSONObject();
    volatile int lastCacheHits, lastCacheTotal;
    volatile long lastPrepareMs;
    private final JavaScriptIsolate isolate;
    private final AtomicInteger pending = new AtomicInteger();
    private final AtomicInteger consecutiveTimeouts = new AtomicInteger();
    private final java.util.Map<String, JSONObject> matchCache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(128, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, JSONObject> eldest) {
                    return size() > 512;
                }
            });
    private final java.util.Map<String, JSONObject> hostScriptletCache = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(64, 0.75f, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, JSONObject> eldest) {
                    return size() > 64;
                }
            });
    private volatile boolean closed;
    volatile boolean failed;
    private final java.util.concurrent.atomic.AtomicBoolean maintenanceQueued = new java.util.concurrent.atomic.AtomicBoolean();
    private final boolean supportsNamedData;
    private AdBlockEngine(JavaScriptIsolate isolate, boolean supportsNamedData) {
        this.isolate = isolate;
        this.supportsNamedData = supportsNamedData;
        this.status = new JSONObject();
    }

    // Preparation executor only. Publish this isolate only after all lists compile.
    void prepare(JSONObject config, JSONArray lists) throws Exception {
        prepare(config, lists, null, null);
    }

    void prepare(JSONObject config, JSONArray lists,
                 java.util.function.BiConsumer<Integer, Integer> onProgress) throws Exception {
        prepare(config, lists, onProgress, null);
    }

    void prepare(JSONObject config, JSONArray lists,
                 java.util.function.BiConsumer<Integer, Integer> onProgress,
                 AdBlockCompiledCache cache) throws Exception {
        long startedAt = System.currentTimeMillis();
        int cacheHits = 0, cacheTotal = 0;
        preparationValue("ChromeAdblock.beginPrepare(" + JSONObject.quote(resource("public_suffix_list.dat"))
                + "," + config + ")", 30);
        int total = lists.length();
        java.util.Set<String> activeKeys = new java.util.HashSet<>();
        for (int i = 0; i < total; i++) {
            if (onProgress != null) onProgress.accept(i + 1, total);
            JSONObject list = lists.getJSONObject(i);
            String key = cache != null && cache.cacheable(list) ? cache.keyFor(list) : null;
            if (key != null) {
                activeKeys.add(key);
                cacheTotal++;
            }
            byte[] cachedChunk = key != null ? cache.read(key) : null;
            if (cachedChunk != null) {
                try {
                    if (supportsNamedData) {
                        String name = "compiled-" + i;
                        isolate.provideNamedData(name, cachedChunk);
                        preparationValue("android.consumeNamedDataAsArrayBuffer(" + JSONObject.quote(name)
                                + ").then(b=>ChromeAdblock.addCompiledChunk(JSON.parse(new TextDecoder().decode(new Uint8Array(b)))))", 30);
                    } else {
                        preparationValue("ChromeAdblock.addCompiledChunk("
                                + new String(cachedChunk, StandardCharsets.UTF_8) + ")", 30);
                    }
                    cacheHits++;
                    continue;
                } catch (Exception corrupt) {
                    cache.invalidate(key);
                }
            }
            boolean export = key != null;
            JSONObject added = preparationValue("ChromeAdblock.addList(" + list + "," + export + ")", 60);
            int exportLength = export ? added.optInt("exportLength", 0) : 0;
            if (export && exportLength > 0 && exportLength <= AdBlockCompiledCache.MAX_CHUNK_BYTES) {
                try {
                    StringBuilder chunkBuf = new StringBuilder(exportLength);
                    final int sliceSize = 2_000_000;
                    for (int off = 0; off < exportLength; off += sliceSize) {
                        String piece = isolate.evaluateJavaScriptAsync(
                                "ChromeAdblock.readExportSlice(" + off + "," + sliceSize + ")")
                                .get(30, TimeUnit.SECONDS);
                        if (piece == null || piece.isEmpty()) break;
                        chunkBuf.append(piece);
                    }
                    if (chunkBuf.length() == exportLength) {
                        cache.write(key, chunkBuf.toString());
                    }
                } catch (Exception ignored) {
                    try { isolate.evaluateJavaScriptAsync("ChromeAdblock.clearExport()").get(5, TimeUnit.SECONDS); }
                    catch (Exception ignored2) { }
                }
            } else if (export && exportLength > AdBlockCompiledCache.MAX_CHUNK_BYTES) {
                try { isolate.evaluateJavaScriptAsync("ChromeAdblock.clearExport()").get(5, TimeUnit.SECONDS); }
                catch (Exception ignored) { }
            }
        }
        if (onProgress != null) onProgress.accept(total + 1, total);
        status = preparationValue("ChromeAdblock.finishPrepare()", 60);
        scriptlets = status.optBoolean("scriptletsPerHost")
                ? new JSONObject()
                : preparationValue("ChromeAdblock.scriptlets()", 30);
        if (!status.optBoolean("ready")) throw new IllegalStateException("广告规则未准备完成");
        lastCacheHits = cacheHits;
        lastCacheTotal = cacheTotal;
        lastPrepareMs = Math.max(0L, System.currentTimeMillis() - startedAt);
        if (cache != null) cache.pruneExcept(activeKeys);
    }

    void configure(JSONObject config) throws Exception {
        JSONObject next = preparationValue("ChromeAdblock.configure(" + config + ")", 15);
        matchCache.clear();
        hostScriptletCache.clear();
        if (status != null) {
            status.put("enabled", next.optBoolean("enabled", status.optBoolean("enabled")));
            status.put("generation", next.optInt("generation", status.optInt("generation")));
        }
    }
    boolean isUnavailable() { return closed || failed; }
    @Override public JSONArray urls(String text, String url) throws Exception {
        return preparationValue("ChromeAdblock.includes(" + JSONObject.quote(text) + "," + JSONObject.quote(url) + ")", 30)
                .getJSONArray("urls");
    }
    @Override public void redirect(String url, String next) throws Exception {
        preparationValue("ChromeAdblock.includeRedirect(" + JSONObject.quote(url) + "," + JSONObject.quote(next) + ")", 10);
    }
    private JSONObject preparationValue(String source, int seconds) throws Exception {
        JSONObject value = new JSONObject(isolate.evaluateJavaScriptAsync(source).get(seconds, TimeUnit.SECONDS));
        if (value.has("error")) throw new IllegalArgumentException(value.getString("error"));
        return value;
    }

    CompletableFuture<JSONObject> match(JSONObject details, boolean explain) {
        String cacheKey = !explain ? matchCacheKey(details) : null;
        if (cacheKey != null) {
            JSONObject cached = matchCache.get(cacheKey);
            if (cached != null) return CompletableFuture.completedFuture(cached);
        }
        CompletableFuture<JSONObject> future = evaluate("ChromeAdblock.match(" + details + "," + explain + ")");
        if (cacheKey != null) {
            future.thenAccept(value -> {
                if (!closed && !failed && value != null && !value.has("error")) matchCache.put(cacheKey, value);
            });
        }
        return future;
    }

    private static String matchCacheKey(JSONObject details) {
        if (details == null) return null;
        String url = details.optString("url");
        if (url.isEmpty() || url.length() > 256) return null;
        String origin = details.optString("originURL"), top = details.optString("topURL");
        if (origin.length() > 128 || top.length() > 128) return null;
        return details.optString("method", "GET") + '\n' + details.optString("type")
                + '\n' + url + '\n' + origin + '\n' + top;
    }
    CompletableFuture<JSONObject> matchPopup(JSONObject details, boolean explain) {
        return evaluate("ChromeAdblock.matchPopup(" + details + "," + explain + ")");
    }
    boolean hasResponseModifiers() {
        return status != null && status.optBoolean("hasResponseModifiers");
    }
    boolean perHostScriptlets() {
        return status != null && status.optBoolean("scriptletsPerHost");
    }
    CompletableFuture<JSONObject> scriptletsForHost(String host) {
        String clean = host == null ? "" : host.trim().toLowerCase(java.util.Locale.ROOT);
        if (!perHostScriptlets()) return CompletableFuture.completedFuture(scriptlets);
        if (clean.isEmpty()) return CompletableFuture.completedFuture(new JSONObject());
        JSONObject cached = hostScriptletCache.get(clean);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        CompletableFuture<JSONObject> future = evaluate("ChromeAdblock.scriptletsForHost(" + JSONObject.quote(clean) + ")");
        future.thenAccept(value -> {
            if (!closed && !failed && value != null && !value.has("error")) hostScriptletCache.put(clean, value);
        });
        return future;
    }
    CompletableFuture<JSONObject> cosmetic(JSONObject details) {
        return evaluate("ChromeAdblock.cosmetic(" + details + ")");
    }
    CompletableFuture<JSONObject> appendRule(String rules, String url, String selector) throws Exception {
        return evaluate("ChromeAdblock.appendRule(" + JSONObject.quote(rules) + ","
                + new JSONObject().put("url", url).put("selector", selector) + ")");
    }
    void recordTimeout() {
        if (consecutiveTimeouts.incrementAndGet() >= 5) {
            failed = true;
        }
    }

    private CompletableFuture<JSONObject> evaluate(String source) {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        if (closed || failed) { result.completeExceptionally(new IllegalStateException("广告引擎不可用")); return result; }
        if (pending.incrementAndGet() > 256) {
            pending.decrementAndGet();
            result.completeExceptionally(new IllegalStateException("广告匹配队列繁忙")); return result;
        }
        try {
            ListenableFuture<String> call = isolate.evaluateJavaScriptAsync(source);
            result.whenComplete((value, error) -> { if (result.isCancelled()) call.cancel(false); });
            call.addListener(() -> {
                pending.decrementAndGet();
                try {
                    JSONObject value = new JSONObject(call.get());
                    consecutiveTimeouts.set(0);
                    if (value.has("error")) result.completeExceptionally(new IllegalArgumentException(value.optString("error")));
                    else result.complete(value);
                }
                catch (Exception failure) {
                    if (!(failure instanceof java.util.concurrent.CancellationException)) failed = true;
                    result.completeExceptionally(failure);
                }
            }, Runnable::run);
        } catch (Exception failure) { pending.decrementAndGet(); failed = true; result.completeExceptionally(failure); }
        return result;
    }
    void maintenance(Consumer<Exception> onFailure) {
        if (closed || failed || pending.get() != 0 || !maintenanceQueued.compareAndSet(false, true)) return;
        try {
            ListenableFuture<String> call = isolate.evaluateJavaScriptAsync("ChromeAdblock.maintenance()");
            call.addListener(() -> {
                try { call.get(); }
                catch (Exception failure) { onFailure.accept(failure); failed = true; }
                finally { maintenanceQueued.set(false); }
            }, Runnable::run);
        } catch (Exception failure) {
            onFailure.accept(failure); failed = true; maintenanceQueued.set(false);
        }
    }
    private static final String[] CORE_RESOURCES = {
            "engine.js",
            "public_suffix_list.dat",
            "page.js",
            "scriptlet-bootstrap.js",
            "redirect-resources.json"
    };
    private static final ConcurrentHashMap<String, String> RESOURCE_CACHE = new ConcurrentHashMap<>();

    static void preloadCoreResources() {
        for (String name : CORE_RESOURCES) {
            try { resource(name); }
            catch (Exception ignored) { }
        }
    }

    @Override public void close() { if (!closed) { closed = true; matchCache.clear(); isolate.close(); } }
    static String resource(String name) throws Exception {
        String cached = RESOURCE_CACHE.get(name);
        if (cached != null) return cached;
        try (InputStream input = AdBlockEngine.class.getResourceAsStream("/io/github/chromix/adblock/" + name)) {
            if (input == null) {
                throw new IllegalStateException("缺少广告引擎资源：" + name + "（若刚更新了 chromix，请重启 Chrome 后重试）");
            }
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            byte[] bytes = new byte[16384]; int count;
            while ((count = input.read(bytes)) != -1) output.write(bytes, 0, count);
            String content = output.toString(StandardCharsets.UTF_8.name());
            RESOURCE_CACHE.putIfAbsent(name, content);
            return content;
        }
    }
}
