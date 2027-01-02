// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public final class ScriptRetryPolicyTest {
    @Test public void ordinaryFailuresReachTheCapOnTheThirdAttempt() {
        assertEquals(300, ScriptRetryPolicy.backoffMs(0));
        assertEquals(300, ScriptRetryPolicy.backoffMs(1));
        assertEquals(1500, ScriptRetryPolicy.backoffMs(2));
        assertEquals(5000, ScriptRetryPolicy.backoffMs(3));
        assertEquals(5000, ScriptRetryPolicy.backoffMs(Integer.MAX_VALUE));
    }

    @Test public void startupTakesPriorityThroughTheDeadline() {
        assertEquals(80, ScriptRetryPolicy.reconnectDelayMs(20_000, 20_000, 0, 19_000, 3));
        assertEquals(250, ScriptRetryPolicy.reconnectDelayMs(20_001, 20_000, 0, 19_000, 3));
        assertEquals(80, ScriptRetryPolicy.reconnectDelayMs(20_000, 20_000, 0, 0, 3));
        assertEquals(5000, ScriptRetryPolicy.reconnectDelayMs(20_001, 20_000, 0, 0, 3));
    }

    @Test public void eitherWarmupWindowCanShortenTheDelayUntilItsExclusiveEnd() {
        assertEquals(250, ScriptRetryPolicy.reconnectDelayMs(14_999, 0, 0, 0, 2));
        assertEquals(1500, ScriptRetryPolicy.reconnectDelayMs(15_000, 0, 0, 0, 2));
        assertEquals(250, ScriptRetryPolicy.reconnectDelayMs(27_999, 0, 0, 20_000, 2));
        assertEquals(1500, ScriptRetryPolicy.reconnectDelayMs(28_000, 0, 0, 20_000, 2));
    }
}
