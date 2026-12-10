package io.github.chromix.adblock;

import android.annotation.SuppressLint;
import android.content.pm.ApplicationInfo;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** One candidate or published engine. All native state belongs to the executor thread. */
public final class AdBlockNative implements AutoCloseable {
    enum Decision { ALLOW, BLOCK, EXCEPTION }

    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "Chromix-adblock-rust"));
    private volatile boolean closed;
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    AdBlockNative(ApplicationInfo module) {
        try {
            System.loadLibrary("chromix_filter");
        } catch (UnsatisfiedLinkError unavailable) {
            System.load(module.sourceDir + "!/lib/arm64-v8a/libchromix_filter.so");
        }
    }

    CompletableFuture<Void> start() { return start(false); }
    CompletableFuture<Void> start(boolean diagnostic) { return submit(() -> { begin(diagnostic); return null; }); }

    CompletableFuture<Void> addList(byte[] utf8, boolean trusted) {
        return submit(() -> { add(utf8, trusted); return null; });
    }

    CompletableFuture<int[]> finishBuild() { return submit(AdBlockNative::compile); }

    CompletableFuture<String> restoreSnapshot(java.io.File file, String key) {
        return submit(() -> loadSnapshot(file.getPath(), key));
    }

    CompletableFuture<Void> writeSnapshot(java.io.File file, String key, String metadata) {
        return submit(() -> { saveSnapshot(file.getPath(), key, metadata); return null; });
    }

    private static native String loadSnapshot(String path, String key);
    private static native void saveSnapshot(String path, String key, String metadata);

    CompletableFuture<org.json.JSONObject> cosmetic(String url, String survey) {
        return submit(() -> new org.json.JSONObject(pagePlan(url, survey)));
    }

    CompletableFuture<org.json.JSONObject> decision(String url, String source, String type, String method) {
        return submit(() -> {
            var value = new org.json.JSONObject(check(url, source, type, method));
            return value;
        });
    }

    CompletableFuture<Decision> match(String url, String source, String type, String method) {
        return decision(url, source, type, method).thenApply(value -> "block".equals(value.optString("action"))
                ? Decision.BLOCK : "exception".equals(value.optString("reason")) ? Decision.EXCEPTION : Decision.ALLOW);
    }

    CompletableFuture<org.json.JSONObject> scripts(String url) {
        return submit(() -> new org.json.JSONObject(programs(url)));
    }

    CompletableFuture<String> validatedRule(String rule) {
        return submit(() -> { validateRule(rule); return rule; });
    }

    private synchronized <T> CompletableFuture<T> submit(Callable<T> operation) {
        CompletableFuture<T> result = new CompletableFuture<>();
        if (closed) {
            result.cancel(false);
            return result;
        }
        worker.execute(() -> {
            try {
                if (closed || result.isCancelled()) { result.cancel(false); return; }
                T value = operation.call();
                if (closed) result.cancel(false);
                else result.complete(value);
            } catch (Throwable error) { result.completeExceptionally(error); }
        });
        return result;
    }

    CompletableFuture<Void> stopped() { return stopped; }

    /** Fixed, offline fixture for explicit Debug host diagnostics. */
    public static void verifyInHost(ApplicationInfo module) throws Exception {
        AdBlockNative engine = new AdBlockNative(module);
        var seconds = java.util.concurrent.TimeUnit.SECONDS;
        try (engine) {
            engine.start().get(2, seconds);
            engine.addList("||ads.example^\n@@||ads.example/keep.js".getBytes(
                    java.nio.charset.StandardCharsets.UTF_8), false).get(2, seconds);
            engine.finishBuild().get(2, seconds);
            if (engine.match("https://ads.example/a", "https://site.test", "script", "GET").get(2, seconds) != Decision.BLOCK
                    || engine.match("https://ads.example/keep.js", "https://site.test", "script", "GET").get(2, seconds) != Decision.EXCEPTION)
                throw new IllegalStateException("Rust network fixture failed");
        } finally {
            engine.stopped().get(2, seconds);
        }
    }

    @Override public synchronized void close() {
        if (closed) return;
        closed = true;
        worker.execute(() -> {
            try { destroy(); stopped.complete(null); }
            catch (Throwable error) { stopped.completeExceptionally(error); }
        });
        worker.shutdown();
    }

    private static native void begin(boolean diagnostic);
    private static native void add(byte[] utf8, boolean trusted);
    private static native int[] compile();
    private static native String check(String url, String source, String type, String method);
    private static native void destroy();
    private static native String programs(String url);
    private static native void validateRule(String rule);
    private static native String pagePlan(String url, String survey);
}
