// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;


import io.github.chromix.core.ReloadWorkers;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Coalesces confirmed blocks into atomic database additions, off request and UI threads. */
final class AdBlockCounts implements AutoCloseable {
    interface Store extends AutoCloseable {
        long add(long delta);
        @Override void close();
    }
    private final Store store;
    private final Consumer<RuntimeException> failure;
    private final ScheduledThreadPoolExecutor writer;
    private long saved, pending;
    private boolean loaded, queued, closing;
    private int failures;

    AdBlockCounts(Store store, Consumer<RuntimeException> failure) {
        this(store, failure, new ScheduledThreadPoolExecutor(1, ReloadWorkers.named("Adblock-statistics")));
    }

    // The counter owns this single-threaded writer and shuts it down after the final flush.
    AdBlockCounts(Store store, Consumer<RuntimeException> failure, ScheduledThreadPoolExecutor writer) {
        this.store = store; this.failure = failure; this.writer = writer;
        writer.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        schedule(0);
    }
    synchronized long total() { return saved > Long.MAX_VALUE - pending ? Long.MAX_VALUE : saved + pending; }
    synchronized boolean loaded() { return loaded; }

    private synchronized void schedule(long delay) {
        if (closing || queued) return;
        queued = true;
        writer.schedule(() -> {
            boolean failed = false;
            try { persist(); failures = 0; }
            catch (RuntimeException error) {
                failed = true;
                if (failures < Integer.MAX_VALUE) failures++;
                if (failures == 1 || failures % 10 == 0) failure.accept(error);
            }
            finally {
                synchronized (this) {
                    queued = false;
                    if (failed || pending != 0) schedule(failed ? retryDelayMs(failures) : 0);
                }
            }
        }, delay, TimeUnit.MILLISECONDS);
    }

    static long retryDelayMs(int failures) {
        return failures >= 7 ? 60_000L : 1000L << Math.max(0, failures - 1);
    }

    private void persist() {
        long delta;
        synchronized (this) { delta = pending; }
        long total = store.add(delta);
        synchronized (this) {
            saved = total; pending -= delta; loaded = true;
        }
    }

    /** The writer owns the final flush even if the cleanup thread stops waiting. */
    @Override public void close() {
        synchronized (this) {
            if (!closing) {
                closing = true;
                writer.execute(() -> {
                    try { persist(); }
                    catch (RuntimeException error) { failure.accept(error); }
                    finally {
                        // Android can discard even zero-delay queued tasks on shutdown.
                        try { store.close(); }
                        finally { writer.shutdown(); }
                    }
                });
            }
        }
        try {
            if (!writer.awaitTermination(5, TimeUnit.SECONDS))
                android.util.Log.w("Chromix", "Statistics flush still pending after 5s");
        } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }

    // The service retains this counter across filter reconnects for the same tab.
    final class Tab {
        private final AtomicLong blocked = new AtomicLong();
        private final boolean persistent;
        Tab() { this(true); }
        Tab(boolean persistent) { this.persistent = persistent; }
        boolean persistent() { return persistent; }
        long blocked() { return blocked.get(); }
        void completed(String outcome) {
            if ("blocked".equals(outcome)) {
                if (!persistent) {
                    blocked.incrementAndGet();
                    return;
                }
                synchronized (AdBlockCounts.this) {
                    if (closing) return;
                    blocked.incrementAndGet();
                    if (pending < Long.MAX_VALUE) pending++;
                    schedule(0);
                }
            }
        }
    }
}
