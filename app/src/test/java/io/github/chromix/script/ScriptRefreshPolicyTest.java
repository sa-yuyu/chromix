// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static io.github.chromix.script.ScriptPreparationState.NONE;
import static org.junit.Assert.*;

import java.util.Set;
import org.junit.Test;

public final class ScriptRefreshPolicyTest {
    private static final long NOW = 10_000L;
    private static final ScriptPreparationState FAILED =
            new ScriptPreparationState(Set.of("broken"), "dependency", 1, NOW, true);

    private static ScriptRefreshPolicy connected(ScriptPreparationState state, long now) {
        return ScriptRefreshPolicy.start(true, 3, 3, state, now);
    }

    @Test public void onlyUnchangedRevisionsWithoutDueRetriesNeedATargetScan() {
        var waiting = connected(FAILED, NOW - 1);
        assertTrue(waiting.checkTargets(7, 7));
        assertFalse(waiting.checkTargets(7, 8));
        assertFalse(connected(FAILED, NOW).checkTargets(7, 7));
        assertTrue(connected(NONE, NOW).checkTargets(7, 7));
    }

    @Test public void transportBackoffStillAppliesToDueRetriesAndPendingWrites() {
        var due = connected(FAILED, NOW);
        assertTrue(due.backingOff(NOW + 1));
        assertFalse(due.backingOff(NOW));
        assertFalse(due.backingOff(NOW - 1));
        assertTrue(due.values(4, 5, true, 0).deferFailed());
    }

    @Test public void valueChangesShareTheFirstDeadlineAndClockRollbackDoesNotExtendIt() {
        var first = connected(NONE, NOW).values(4, 5, false, 0);
        assertTrue(first.valuesOnly());
        assertTrue(first.debounce());
        assertEquals(NOW, first.dirtySince());
        var next = connected(NONE, NOW + 1499).values(4, 6, false, first.dirtySince());
        assertTrue(next.debounce());
        assertEquals(NOW, next.dirtySince());
        assertFalse(connected(NONE, NOW + 1500).values(4, 6, false, next.dirtySince()).debounce());
        assertFalse(connected(NONE, NOW - 1).values(4, 6, false, NOW).debounce());
        assertFalse(connected(NONE, NOW).values(4, 4, false, 0).debounce());
    }

    @Test public void writersBypassDebounceButOnlyNewValuesPreemptADueRetry() {
        var waiting = connected(FAILED, NOW - 1);
        assertTrue(waiting.values(4, 5, false, 0).debounce());
        var write = waiting.values(4, 5, true, 0);
        assertFalse(write.debounce());
        assertTrue(write.deferFailed());
        var due = connected(FAILED, NOW);
        var publish = due.values(4, 5, true, NOW - 1);
        assertTrue(publish.valuesOnly());
        assertFalse(publish.debounce());
        assertTrue(publish.deferFailed());
        var retry = due.values(5, 5, true, 0);
        assertFalse(retry.deferFailed());
        assertFalse(retry.valuesOnly());
        var noWriter = due.values(4, 5, false, NOW - 1);
        assertFalse(noWriter.debounce());
        assertFalse(noWriter.deferFailed());
    }

    @Test public void configurationChangeDropsFailuresBeforeEvaluatingPendingValues() {
        var changed = ScriptRefreshPolicy.start(true, 3, 4, FAILED, NOW - 1);
        assertSame(NONE, changed.previous());
        assertFalse(changed.values(4, 5, false, 0).debounce());
        var write = changed.values(4, 5, true, 0);
        assertFalse(write.valuesOnly());
        assertFalse(write.deferFailed());
    }

    @Test public void reopeningAfterShutdownRefreshesEvenWhenIdleRevisionsMatch() {
        var reopened = ScriptRefreshPolicy.start(false, 3, 3, FAILED, NOW - 1);
        assertFalse(reopened.checkTargets(7, 7));
        assertSame(NONE, reopened.previous());
        var values = reopened.values(4, 4, false, 0);
        assertFalse(values.valuesOnly());
        assertFalse(values.deferFailed());
        assertFalse(values.debounce());
    }
}
