// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockSubscriptionStateTest {
    @Test public void retryClearsOnlyTheRequestedSourceAndKeepsCachedDates() {
        var state = new AdBlockSubscriptionState();
        state.dates(java.util.Map.of("one", 17L));
        state.failed("one", "offline");
        state.failed("two", "invalid");
        state.begin(java.util.Set.of("one"));
        assertTrue(state.updating("one"));
        assertFalse(state.updating("two"));
        assertEquals("", state.sourceNote("one"));
        assertTrue(state.sourceNote("two").contains("invalid"));
        state.finish();
        assertFalse(state.updating("one"));
        assertEquals(17L, state.updatedAt("one"));
        assertEquals(-1, state.sourceRuleCount("one"));
    }
}
