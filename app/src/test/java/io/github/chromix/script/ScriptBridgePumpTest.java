// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptBridgePumpTest {
    @Test public void hiddenPagesDeliverBufferedRepliesWithoutWaitingForPoll() {
        assertEquals(0, ScriptBridgePump.delayMs(false, true, true, true, false));
        assertEquals(0, ScriptBridgePump.delayMs(true, true, false, true, false));
        long busy = ScriptBridgePump.delayMs(false, true, false, false, true);
        long idle = ScriptBridgePump.delayMs(false, true, false, false, false);
        long hidden = ScriptBridgePump.delayMs(false, true, false, true, true);
        long noBridge = ScriptBridgePump.delayMs(false, false, false, false, false);
        assertTrue(busy > 0 && busy < idle);
        assertTrue(idle < hidden);
        assertTrue(hidden < noBridge);
    }

    @Test public void resumeRejectsOldCallbacksAndReplayedRequests() {
        var instance = new ScriptEngine.Instance(null, null, "https://example.test/", true);
        int epoch = instance.epoch;
        assertTrue(instance.active(epoch));
        assertTrue(instance.accept(2));
        instance.suspended = true;
        assertFalse(instance.active(epoch));
        instance.epoch++;
        instance.suspended = false;
        assertFalse(instance.active(epoch));
        assertTrue(instance.active(instance.epoch));
        assertFalse(instance.accept(2));
        assertFalse(instance.accept(1));
        assertTrue(instance.accept(3));
        instance.stopped = true;
        assertFalse(instance.active(instance.epoch));
    }
}
