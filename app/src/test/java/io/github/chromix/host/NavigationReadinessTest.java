// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import static io.github.chromix.host.NavigationReadiness.*;
import static org.junit.Assert.*;

import java.util.function.BooleanSupplier;
import org.junit.Test;

public class NavigationReadinessTest {
    private static final BooleanSupplier UNUSED = () -> { throw new AssertionError("unexpected readiness probe"); };

    @Test public void disabledServicesAndReadyNavigationsNeverWait() {
        assertEquals(READY, check(false, UNUSED, false, UNUSED));
        assertEquals(READY, check(true, () -> true, false, UNUSED));
        assertFalse(check(false, UNUSED, true, () -> true).shouldWait(UNUSED));
    }

    @Test public void scriptsTakePriorityAndOnlyFilterWaitCanBeSkipped() {
        assertTrue(check(true, () -> false, true, UNUSED).shouldWait(UNUSED));
        var state = check(true, () -> true, true, () -> false);
        assertEquals(FILTER_PENDING, state);
        assertFalse(state.shouldWait(() -> false));
        assertTrue(state.shouldWait(() -> true));
        assertEquals(READY, check(true, () -> true, true, () -> true));
    }
}
