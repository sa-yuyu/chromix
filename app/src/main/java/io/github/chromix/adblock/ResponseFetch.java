// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

/** Per-target Fetch configuration. The session tick drives retries without extra timers. */
final class ResponseFetch {
    private Boolean confirmed, pending;
    private boolean initialized, desired;
    private int failures;
    private long retryAt;

    void initialized(boolean value) {
        initialized = true;
        confirmed = desired = value;
    }

    boolean start(boolean value, long now) {
        if (value != desired) {
            desired = value;
            failures = 0;
        }
        if (!initialized || pending != null || Boolean.valueOf(value).equals(confirmed)
                || failures >= 4 || (failures > 0 && now - retryAt < 0)) return false;
        pending = value;
        return true;
    }

    boolean finish(boolean success, long now) {
        boolean sent = pending;
        pending = null;
        confirmed = success ? sent : null;
        if (success || sent != desired) {
            failures = 0;
            return false;
        }
        retryAt = now + (250_000_000L << failures);
        return ++failures == 4;
    }
}
