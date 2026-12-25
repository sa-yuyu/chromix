// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.LongSupplier;
import org.json.JSONObject;

/**
 * Shares transient dependency failure backoff and coalesces concurrent loads across tabs.
 * Never performs disk or network I/O while holding its monitor.
 */
final class ScriptDependencyCoordinator {
    static final long[] BACKOFF_MS = {5_000L, 15_000L, 30_000L, 60_000L};

    record Outcome(JSONObject assets, Throwable failure, boolean retryable,
            long retryAtMs, int attempts, boolean reportFailure) {}

    @FunctionalInterface
    interface CacheRead {
        JSONObject read(ScriptStore.Entry entry) throws Exception;
    }

    @FunctionalInterface
    interface Loader {
        JSONObject load(ScriptStore.Entry entry, ScriptNetwork.Cancellation cancellation) throws Exception;
    }

    private record FailureState(ScriptStore.Entry entry, Throwable failure, int attempts,
            long nextRetryAtMs, boolean retryable) {}

    private record SharedResult(JSONObject assets, Throwable failure, boolean retryable,
            long retryAtMs, int attempts, AtomicBoolean reportClaim) {
        Outcome forCaller(boolean allowReport) {
            boolean report = allowReport && reportClaim != null && reportClaim.compareAndSet(false, true);
            return new Outcome(assets, failure, retryable, retryAtMs, attempts, report);
        }
    }

    private static final class InFlight {
        final ScriptStore.Entry entry;
        final ScriptNetwork.Cancellation cancel = new ScriptNetwork.Cancellation();
        final CompletableFuture<SharedResult> future = new CompletableFuture<>();
        int waiters = 1;

        InFlight(ScriptStore.Entry entry) {
            this.entry = entry;
        }
    }

    private final LongSupplier clock;
    private final Map<String, FailureState> failures = new HashMap<>();
    private final Map<String, InFlight> inFlight = new HashMap<>();

    ScriptDependencyCoordinator() {
        this(System::currentTimeMillis);
    }

    ScriptDependencyCoordinator(LongSupplier clock) {
        this.clock = clock;
    }

    static long backoffMs(int attempts) {
        if (attempts <= 1) return BACKOFF_MS[0];
        if (attempts >= BACKOFF_MS.length) return BACKOFF_MS[BACKOFF_MS.length - 1];
        return BACKOFF_MS[attempts - 1];
    }

    Outcome load(ScriptStore.Entry entry, ScriptNetwork.Cancellation callerCancel,
            CacheRead cacheRead,
            BiConsumer<ScriptStore.Entry, JSONObject> cacheWrite,
            Loader loader) throws Exception {
        callerCancel.check();
        JSONObject cached = cacheRead.read(entry);
        if (cached != null) {
            synchronized (this) {
                FailureState existing = failures.get(entry.id);
                if (existing != null && existing.entry.sameContent(entry)) failures.remove(entry.id);
            }
            return new Outcome(cached, null, false, 0L, 0, false);
        }

        InFlight owner = null;
        InFlight join = null;
        long now = clock.getAsLong();
        synchronized (this) {
            FailureState existing = failures.get(entry.id);
            if (existing != null) {
                if (!existing.entry.sameContent(entry)) {
                    failures.remove(entry.id);
                } else if (!existing.retryable || now < existing.nextRetryAtMs) {
                    return new Outcome(null, existing.failure, existing.retryable,
                            existing.nextRetryAtMs, existing.attempts, false);
                }
            }
            InFlight active = inFlight.get(entry.id);
            if (active != null && active.entry.sameContent(entry)) {
                active.waiters++;
                join = active;
            } else {
                owner = new InFlight(entry);
                inFlight.put(entry.id, owner);
            }
        }

        if (join != null) {
            return awaitInFlight(join, callerCancel);
        }
        return runLeader(owner, entry, callerCancel, cacheWrite, loader);
    }

    private Outcome awaitInFlight(InFlight target, ScriptNetwork.Cancellation callerCancel) throws IOException {
        CompletableFuture<SharedResult> local = new CompletableFuture<>();
        AtomicBoolean released = new AtomicBoolean(false);
        Runnable releaseWaiter = () -> {
            if (!released.compareAndSet(false, true)) return;
            boolean abortShared;
            synchronized (this) {
                target.waiters = Math.max(0, target.waiters - 1);
                abortShared = target.waiters == 0 && !target.future.isDone();
            }
            if (abortShared) target.cancel.abort();
        };
        target.future.whenComplete((res, err) -> {
            if (err != null) local.completeExceptionally(err);
            else local.complete(res);
        });
        callerCancel.onAbort(() -> {
            releaseWaiter.run();
            local.completeExceptionally(new IOException("请求已取消"));
        });
        try {
            SharedResult result = local.get();
            callerCancel.check();
            return result.forCaller(true);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            releaseWaiter.run();
            throw new IOException("请求已取消", interrupted);
        } catch (ExecutionException execution) {
            releaseWaiter.run();
            Throwable cause = execution.getCause();
            if (cause instanceof IOException io) throw io;
            throw new IOException("请求已取消", cause);
        } finally {
            releaseWaiter.run();
        }
    }

    private Outcome runLeader(InFlight owner, ScriptStore.Entry entry,
            ScriptNetwork.Cancellation callerCancel,
            BiConsumer<ScriptStore.Entry, JSONObject> cacheWrite,
            Loader loader) throws IOException {
        AtomicBoolean released = new AtomicBoolean(false);
        callerCancel.onAbort(() -> {
            if (!released.compareAndSet(false, true)) return;
            boolean abortShared;
            synchronized (this) {
                owner.waiters = Math.max(0, owner.waiters - 1);
                abortShared = owner.waiters == 0 && !owner.future.isDone();
            }
            if (abortShared) owner.cancel.abort();
        });
        SharedResult shared;
        try {
            JSONObject assets = loader.load(entry, owner.cancel);
            cacheWrite.accept(entry, assets);
            synchronized (this) {
                if (inFlight.get(entry.id) == owner) inFlight.remove(entry.id);
                FailureState existing = failures.get(entry.id);
                if (existing != null && existing.entry.sameContent(entry)) failures.remove(entry.id);
            }
            shared = new SharedResult(assets, null, false, 0L, 0, null);
        } catch (Throwable error) {
            boolean cancelled = owner.cancel.cancelled;
            if (cancelled) {
                synchronized (this) {
                    if (inFlight.get(entry.id) == owner) inFlight.remove(entry.id);
                }
                owner.future.completeExceptionally(new IOException("请求已取消"));
                throw new IOException("请求已取消", error);
            }
            boolean retryable = ScriptDependencies.isRetryable(error);
            int attempts;
            long retryAt;
            synchronized (this) {
                if (inFlight.get(entry.id) == owner) inFlight.remove(entry.id);
                FailureState prev = failures.get(entry.id);
                attempts = prev != null && prev.entry.sameContent(entry) ? prev.attempts + 1 : 1;
                retryAt = retryable ? clock.getAsLong() + backoffMs(attempts) : Long.MAX_VALUE;
                failures.put(entry.id, new FailureState(entry, error, attempts, retryAt, retryable));
            }
            shared = new SharedResult(null, error, retryable, retryAt, attempts, new AtomicBoolean(false));
        } finally {
            released.set(true);
        }
        if (callerCancel.cancelled) {
            owner.future.complete(shared);
            throw new IOException("请求已取消");
        }
        Outcome leaderOutcome = shared.forCaller(true);
        owner.future.complete(shared);
        return leaderOutcome;
    }

    synchronized void clear() {
        for (InFlight active : inFlight.values()) {
            active.cancel.abort();
            active.future.completeExceptionally(new IOException("请求已取消"));
        }
        inFlight.clear();
        failures.clear();
    }
}
