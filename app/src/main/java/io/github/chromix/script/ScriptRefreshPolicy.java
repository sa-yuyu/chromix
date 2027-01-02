// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

/** One refresh attempt. The connection owns target checks, visibility and scheduling. */
record ScriptRefreshPolicy(boolean connected, boolean configChanged, ScriptPreparationState previous, long nowMs) {
    private static final long VALUES_REFRESH_DEBOUNCE_MS = 1500L;

    static ScriptRefreshPolicy start(boolean connected, long appliedConfig, long config,
            ScriptPreparationState state, long nowMs) {
        boolean changed = !connected || appliedConfig != config;
        return new ScriptRefreshPolicy(connected, changed, changed ? ScriptPreparationState.NONE : state, nowMs);
    }

    // Only scan targets when a repair is the last reason to refresh.
    boolean checkTargets(long appliedRevision, long revision) {
        return connected && appliedRevision == revision && !previous.retryDue(nowMs);
    }

    boolean backingOff(long retryAfter) {
        return nowMs < retryAfter;
    }

    record Values(boolean valuesOnly, boolean deferFailed, long dirtySince, boolean debounce) {}

    Values values(long appliedValues, long values, boolean hasWriters, long dirtySince) {
        boolean changed = !connected || appliedValues != values;
        boolean valuesOnly = !configChanged && changed;
        boolean deferFailed = previous.shouldDefer(nowMs, changed, hasWriters);
        // A waiting writer needs the new snapshot even when a dependency retry is due.
        if (!valuesOnly || hasWriters || previous.retryDue(nowMs)) {
            return new Values(valuesOnly, deferFailed, dirtySince, false);
        }
        long since = dirtySince == 0 ? nowMs : dirtySince;
        long age = nowMs - since;
        return new Values(true, deferFailed, since, age >= 0 && age < VALUES_REFRESH_DEBOUNCE_MS);
    }
}
