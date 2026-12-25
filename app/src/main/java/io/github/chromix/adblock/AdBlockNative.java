package io.github.chromix.adblock;

import android.annotation.SuppressLint;
import android.content.pm.ApplicationInfo;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.PriorityBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** One candidate or published engine. All native state belongs to the executor thread. */
public final class AdBlockNative implements AutoCloseable {
    enum Decision { ALLOW, BLOCK, EXCEPTION }

    static final int PRIORITY_CONTROL = 0;
    static final int PRIORITY_DECISION = 1;
    static final int PRIORITY_SCRIPTS = 2;
    static final int PRIORITY_COSMETIC = 3;
    private static final int PRIORITY_CLOSE = 4;

    static final class PriorityExecutor {
        private static final class Task implements Runnable, Comparable<Task> {
            final int priority;
            final long sequence;
            final Runnable body;

            Task(int priority, long sequence, Runnable body) {
                this.priority = priority;
                this.sequence = sequence;
                this.body = body;
            }

            @Override public int compareTo(Task other) {
                int order = Integer.compare(priority, other.priority);
                return order != 0 ? order : Long.compare(sequence, other.sequence);
            }

            @Override public void run() { body.run(); }
        }

        private final AtomicLong sequences = new AtomicLong();
        private final ThreadPoolExecutor worker;
        private volatile boolean closed;
        private final CompletableFuture<Void> stopped = new CompletableFuture<>();

        PriorityExecutor(String threadName) {
            worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new PriorityBlockingQueue<>(), task -> {
                Thread thread = new Thread(() -> {
                    try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_MORE_FAVORABLE); }
                    catch (Throwable ignored) { /* Pure JVM unit tests have no Android Process runtime. */ }
                    task.run();
                }, threadName);
                thread.setPriority(Math.min(Thread.MAX_PRIORITY, Thread.NORM_PRIORITY + 1));
                return thread;
            });
        }

        synchronized <T> CompletableFuture<T> submit(int priority, Callable<T> operation) {
            CompletableFuture<T> result = new CompletableFuture<>();
            if (closed) {
                result.cancel(false);
                return result;
            }
            worker.execute(new Task(priority, sequences.getAndIncrement(), () -> {
                try {
                    if (closed || result.isCancelled()) { result.cancel(false); return; }
                    T value = operation.call();
                    if (closed) result.cancel(false);
                    else result.complete(value);
                } catch (Throwable error) { result.completeExceptionally(error); }
            }));
            return result;
        }

        CompletableFuture<Void> stopped() { return stopped; }

        synchronized void close(Runnable onDestroy) {
            if (closed) return;
            closed = true;
            worker.execute(new Task(PRIORITY_CLOSE, sequences.getAndIncrement(), () -> {
                try { onDestroy.run(); stopped.complete(null); }
                catch (Throwable error) { stopped.completeExceptionally(error); }
            }));
            worker.shutdown();
        }
    }

    private final PriorityExecutor executor = new PriorityExecutor("Chromix-adblock-rust");

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    AdBlockNative(ApplicationInfo module) {
        try {
            System.loadLibrary("chromix_filter");
        } catch (UnsatisfiedLinkError unavailable) {
            System.load(module.sourceDir + "!/lib/arm64-v8a/libchromix_filter.so");
        }
    }

    CompletableFuture<Void> start() { return start(false); }
    CompletableFuture<Void> start(boolean diagnostic) {
        return executor.submit(PRIORITY_CONTROL, () -> { begin(diagnostic); return null; });
    }

    CompletableFuture<Void> addList(byte[] utf8, boolean trusted) {
        return executor.submit(PRIORITY_CONTROL, () -> { add(utf8, trusted); return null; });
    }

    CompletableFuture<int[]> finishBuild() { return executor.submit(PRIORITY_CONTROL, AdBlockNative::compile); }

    CompletableFuture<String> restoreSnapshot(java.io.File file, String key) {
        return executor.submit(PRIORITY_CONTROL, () -> loadSnapshot(file.getPath(), key));
    }

    CompletableFuture<Void> writeSnapshot(java.io.File file, String key, String metadata) {
        return executor.submit(PRIORITY_COSMETIC, () -> { saveSnapshot(file.getPath(), key, metadata); return null; });
    }

    private static native String loadSnapshot(String path, String key);
    private static native void saveSnapshot(String path, String key, String metadata);

    CompletableFuture<org.json.JSONObject> cosmetic(String url, String survey) {
        return executor.submit(PRIORITY_COSMETIC, () -> new org.json.JSONObject(pagePlan(url, survey)));
    }

    /** Returns null on the common plain allow/no-match fast path without JSON allocation. */
    CompletableFuture<org.json.JSONObject> decision(String url, String source, String type, String method) {
        return executor.submit(PRIORITY_DECISION, () -> {
            String raw = check(url, source, type, method);
            return raw == null ? null : new org.json.JSONObject(raw);
        });
    }

    CompletableFuture<Decision> match(String url, String source, String type, String method) {
        return decision(url, source, type, method).thenApply(value -> value == null ? Decision.ALLOW
                : "block".equals(value.optString("action")) ? Decision.BLOCK
                : "exception".equals(value.optString("reason")) ? Decision.EXCEPTION : Decision.ALLOW);
    }

    CompletableFuture<org.json.JSONObject> scripts(String url) {
        return executor.submit(PRIORITY_SCRIPTS, () -> new org.json.JSONObject(programs(url)));
    }

    CompletableFuture<String> validatedRule(String rule) {
        return executor.submit(PRIORITY_COSMETIC, () -> { validateRule(rule); return rule; });
    }

    CompletableFuture<Void> stopped() { return executor.stopped(); }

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
                    || engine.match("https://ads.example/keep.js", "https://site.test", "script", "GET").get(2, seconds) != Decision.EXCEPTION
                    || engine.match("https://ok.example/a.js", "https://site.test", "script", "GET").get(2, seconds) != Decision.ALLOW)
                throw new IllegalStateException("Rust network fixture failed");
        } finally {
            engine.stopped().get(2, seconds);
        }
    }

    @Override public void close() {
        executor.close(AdBlockNative::destroy);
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
