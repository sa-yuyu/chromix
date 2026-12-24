// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static org.junit.Assert.*;
import org.junit.Test;

public final class ScriptFirstTargetRetryTest {
    @Test public void waitingForTheServicePreservesRestoredTabDiscovery() {
        var retry = new ScriptEarlyRuntime.FirstTargetRetry();
        long elapsed = 0;
        for (int i = 0; i < 10; i++) {
            long wait = retry.nextWaitMs(true, elapsed, 1000 + elapsed, 0);
            if (wait == 0) break;
            elapsed += wait;
        }
        // Cover the observed startup gap even when the native callback is unavailable.
        assertTrue(elapsed >= 160 && elapsed <= 500);
        assertEquals(0, retry.nextWaitMs(true, elapsed, 1000 + elapsed, 0));
        assertEquals(40, retry.nextWaitMs(false, elapsed, 1000 + elapsed, 0));
        assertEquals(40, retry.nextWaitMs(false, elapsed + 40, 1040 + elapsed, 0));
        assertEquals(0, retry.nextWaitMs(false, elapsed + 80, 1080 + elapsed, 0));
    }

    @Test public void immediateWakeupsCannotCauseAnUnboundedLoop() {
        var retry = new ScriptEarlyRuntime.FirstTargetRetry();
        for (int i = 0; i < 10; i++) {
            if (retry.nextWaitMs(true, 20, 1020, 2820) == 0) return;
        }
        fail("immediate service wakeups exhausted neither attempts nor deadline");
    }

    @Test public void theEarlierOfNavigationAndRuntimeLimitsApplies() {
        for (boolean unavailable : new boolean[]{true, false}) {
            var retry = new ScriptEarlyRuntime.FirstTargetRetry();
            assertEquals(9, retry.nextWaitMs(unavailable, 10, 1010, 1019));
            assertEquals(0, retry.nextWaitMs(unavailable, 19, 1019, 1019));
            assertEquals(3, retry.nextWaitMs(unavailable, 3997, 4997, 6000));
            assertEquals(0, retry.nextWaitMs(unavailable, 4000, 5000, 6000));
        }
    }
}
