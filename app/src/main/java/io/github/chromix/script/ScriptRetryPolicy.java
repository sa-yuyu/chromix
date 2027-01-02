// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

/** Delay calculations only. The runtime owns the clocks, scheduling and connection generation. */
final class ScriptRetryPolicy {
    private ScriptRetryPolicy() {}

    // Registration, child discovery and preparation without a supplied retry deadline.
    static long backoffMs(int failureStreak) {
        if (failureStreak <= 1) return 300L;
        if (failureStreak == 2) return 1500L;
        return 5000L;
    }

    static long reconnectBackoffMs(boolean starting, boolean warmingUp, int failureStreak) {
        if (starting) return 80L;
        if (warmingUp) return 250L;
        return backoffMs(failureStreak);
    }

    static long reconnectDelayMs(long now, long startupDeadline, long startedAt, long createdAt, int failureStreak) {
        boolean warmingUp = now - startedAt < 15_000L || now - createdAt < 8_000L;
        return reconnectBackoffMs(now <= startupDeadline, warmingUp, failureStreak);
    }

    // The socket may appear before Chrome publishes a restored tab. Keep the
    // tab's two discovery retries independent of any wait for the service.
    static final class FirstTargetRetry {
        private static final long[] SERVICE_WAITS_MS = {40, 80, 160, 160};
        private int serviceRetries, targetRetries;

        long nextWaitMs(boolean serviceUnavailable, long runtimeAgeMs, long now, long navigationDeadline) {
            long remaining = 4000L - runtimeAgeMs;
            if (navigationDeadline > 0) remaining = Math.min(remaining, navigationDeadline - now);
            if (remaining <= 0) return 0;
            if (!serviceUnavailable) return targetRetries++ < 2 ? Math.min(40L, remaining) : 0;
            if (serviceRetries >= SERVICE_WAITS_MS.length) return 0;
            return Math.min(SERVICE_WAITS_MS[serviceRetries++], remaining);
        }
    }
}
