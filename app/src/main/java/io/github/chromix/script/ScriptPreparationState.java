// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.util.Set;

/** Immutable per-connection snapshot shared by the main thread and the registration worker. */
record ScriptPreparationState(Set<String> ids, String message, int attempts, long retryAtMs, boolean retryable) {
    static final ScriptPreparationState NONE = new ScriptPreparationState(Set.of(), null, 0, Long.MAX_VALUE, false);

    ScriptPreparationState {
        ids = Set.copyOf(ids);
    }

    boolean retryDue(long nowMs) {
        return retryable && nowMs >= retryAtMs;
    }

    boolean shouldRefreshForWriters(boolean hasHealthyWriter, long transportRetryAfter, long nowMs) {
        return nowMs >= transportRetryAfter && (hasHealthyWriter || retryDue(nowMs));
    }

    // Publish pending writes first, even when a dependency retry just became due.
    boolean shouldDefer(long nowMs, boolean valuesChanged, boolean hasWriters) {
        return this != NONE && (!retryDue(nowMs) || valuesChanged && hasWriters);
    }

    void deferScripts(Set<String> selected, Set<String> failedIds) {
        failedIds.addAll(ids);
        selected.removeAll(ids);
    }

    record Update(ScriptPreparationState state, boolean report, long delayMs) {
        boolean scheduleRefresh() {
            return delayMs > 0 && delayMs < 1000L;
        }
    }

    Update failed(Set<String> failedIds, ScriptPreparation.PrepareResult error, long nowMs) {
        int nextAttempts = error.attempts() > 0 ? error.attempts() : attempts + 1;
        boolean report = error.reportFailure();
        long deadline = Long.MAX_VALUE;
        long delay = -1L;
        if (error.retryable()) {
            deadline = error.retryAtMs() > 0 ? error.retryAtMs()
                    : nowMs + ScriptRetryPolicy.backoffMs(nextAttempts);
            delay = Math.max(0L, deadline - nowMs);
        } else if (this != NONE && !retryable && ids.equals(failedIds)) {
            report = false;
        }
        var next = new ScriptPreparationState(failedIds, error.message(), nextAttempts, deadline, error.retryable());
        return new Update(next, report, delay);
    }
}
