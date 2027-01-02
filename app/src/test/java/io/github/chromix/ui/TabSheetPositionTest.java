// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static org.junit.Assert.*;
import io.github.chromix.ui.TabSheetPosition.Mode;
import org.junit.Test;

public final class TabSheetPositionTest {
    @Test public void swipesFollowVisualOrderWithoutWrapping() {
        assertEquals(Mode.REGULAR, Mode.PRIVATE.adjacent(1, false));
        assertEquals(Mode.PRIVATE, Mode.REGULAR.adjacent(-1, false));
        assertEquals(Mode.GROUPS, Mode.REGULAR.adjacent(1, false));
        assertEquals(Mode.REGULAR, Mode.GROUPS.adjacent(-1, false));
        assertEquals(Mode.PRIVATE, Mode.PRIVATE.adjacent(-1, false));
        assertEquals(Mode.GROUPS, Mode.GROUPS.adjacent(1, false));
        for (Mode mode : Mode.values()) {
            assertEquals(mode, mode.adjacent(0, false));
            assertEquals(mode.adjacent(-1, false), mode.adjacent(1, true));
            assertEquals(mode.adjacent(1, false), mode.adjacent(-1, true));
        }
    }

    @Test public void segmentOrderAndInitialLocation() {
        assertArrayEquals(new Mode[]{Mode.PRIVATE, Mode.REGULAR, Mode.GROUPS}, Mode.values());
        assertEquals(Mode.REGULAR, Mode.initial(false, null));
        assertEquals(Mode.GROUPS, Mode.initial(false, new Object()));
        assertEquals(Mode.PRIVATE, Mode.initial(true, new Object()));
    }

    @Test public void everyOpeningFollowsTheCurrentTab() {
        Object group = new Object();
        assertEquals(Mode.PRIVATE, Mode.initial(true, null));
        assertEquals(Mode.REGULAR, Mode.initial(false, null));
        assertEquals(Mode.GROUPS, Mode.initial(false, group));
        assertEquals(Mode.PRIVATE, Mode.initial(true, null));
    }
}
