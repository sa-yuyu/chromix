// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import static io.github.chromix.script.ScriptPreparationState.NONE;
import static org.junit.Assert.*;

import java.util.HashSet;
import java.util.Set;
import org.junit.Test;

public final class ScriptPreparationStateTest {
    private static final Set<String> IDS = Set.of("broken");
    private static final long NOW = 10_000L;

    private static ScriptPreparation.PrepareResult error(boolean retryable, long deadline) {
        return new ScriptPreparation.PrepareResult("dependency", null, retryable, deadline, 0, true);
    }

    @Test public void preparationFailurePreventsRetryStormsForWritersAndDeterministicErrors() {
        var permanent = NONE.failed(IDS, error(false, 0), NOW).state();
        assertFalse(permanent.retryDue(Long.MAX_VALUE));
        assertFalse(permanent.shouldRefreshForWriters(false, 0, NOW));
        assertTrue(permanent.shouldRefreshForWriters(true, 0, NOW));
        assertFalse(NONE.shouldRefreshForWriters(false, 0, NOW));

        var transientError = NONE.failed(IDS, error(true, NOW), NOW - 500).state();
        assertFalse(transientError.retryDue(NOW - 1));
        assertTrue(transientError.retryDue(NOW));
        assertFalse(transientError.shouldRefreshForWriters(false, 0, NOW - 500));
        assertTrue(transientError.shouldRefreshForWriters(false, 0, NOW));
        assertFalse(transientError.shouldRefreshForWriters(true, NOW + 300, NOW));
        assertTrue(transientError.shouldRefreshForWriters(true, NOW, NOW));
    }

    @Test public void pendingValuesTakePriorityOnlyWhenWritersNeedNewValues() {
        var state = NONE.failed(IDS, error(true, NOW), NOW - 1).state();
        assertFalse(NONE.shouldDefer(NOW, true, true));
        assertTrue(state.shouldDefer(NOW - 1, false, false));
        assertTrue(state.shouldDefer(NOW, true, true));
        assertFalse(state.shouldDefer(NOW, true, false));
        assertFalse(state.shouldDefer(NOW, false, true));
        assertTrue(NONE.failed(IDS, error(false, 0), NOW).state().shouldDefer(Long.MAX_VALUE, false, false));
    }

    @Test public void deferredIdsSurviveNewFailuresWithoutMutatingTheEarlierSnapshot() {
        var failed = new HashSet<>(IDS);
        var previous = NONE.failed(failed, error(false, 0), NOW).state();
        failed.clear();
        var selected = new HashSet<>(Set.of("broken", "healthy", "another"));
        previous.deferScripts(selected, failed);
        assertEquals(Set.of("healthy", "another"), selected);
        failed.add("another");
        var update = previous.failed(failed, error(false, 0), NOW);
        assertEquals(IDS, previous.ids());
        assertEquals(Set.of("broken", "another"), update.state().ids());
        assertTrue(update.report());
    }

    @Test public void repeatedPermanentErrorsAreQuietUntilRetryabilityOrIdsChange() {
        var first = NONE.failed(IDS, error(false, NOW + 100), NOW);
        assertTrue(first.report());
        assertEquals(-1, first.delayMs());
        assertFalse(first.scheduleRefresh());
        assertFalse(first.state().failed(IDS, error(false, 0), NOW).report());
        var retry = first.state().failed(IDS, error(true, 0), NOW);
        assertTrue(retry.report());
        assertTrue(retry.state().failed(IDS, error(false, 0), NOW).report());
    }

    @Test public void backoffUsesPriorAttemptsUnlessTheDependencySuppliesItsOwn() {
        var first = NONE.failed(IDS, error(true, 0), NOW);
        assertEquals(1, first.state().attempts());
        assertEquals(300, first.delayMs());
        assertTrue(first.scheduleRefresh());
        var second = first.state().failed(IDS, error(true, 0), NOW + 300);
        assertEquals(2, second.state().attempts());
        assertEquals(1500, second.delayMs());
        assertFalse(second.scheduleRefresh());
        var cached = new ScriptPreparation.PrepareResult("cached", null, true, NOW + 2000, 7, false);
        var update = second.state().failed(IDS, cached, NOW + 1800);
        assertEquals("cached", update.state().message());
        assertEquals(7, update.state().attempts());
        assertEquals(200, update.delayMs());
        assertFalse(update.report());
        assertTrue(update.scheduleRefresh());
    }

    @Test public void onlyPositiveDelaysBelowOneSecondScheduleImmediateRefresh() {
        for (long delay : new long[]{-10, 0, 1, 999, 1000}) {
            var update = NONE.failed(IDS, error(true, NOW + delay), NOW);
            assertEquals(Math.max(0, delay), update.delayMs());
            assertEquals(delay == 1 || delay == 999, update.scheduleRefresh());
        }
    }
}
