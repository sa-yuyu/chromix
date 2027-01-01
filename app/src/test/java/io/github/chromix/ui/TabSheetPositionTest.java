// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static org.junit.Assert.*;
import io.github.chromix.ui.TabSheetPosition.Mode;
import io.github.chromix.ui.TabSheetPosition.Sort;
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
        assertEquals(Mode.REGULAR, TabSheetPosition.initial(false, null).mode());
        Object token = new Object();
        assertEquals(new TabSheetPosition(Mode.GROUPS, token, Sort.ORIGINAL, 0, 0),
                TabSheetPosition.initial(false, token));
        assertEquals(new TabSheetPosition(Mode.PRIVATE, null, Sort.ORIGINAL, 0, 0),
                TabSheetPosition.initial(true, token));
    }

    @Test public void restoreInsideGroupOrReturnToSortedFoldersWhenGone() {
        Object token = new Object();
        var saved = new TabSheetPosition(Mode.GROUPS, token, Sort.NAME, 7, -15);
        assertEquals(saved, saved.restore(true, 12));
        assertEquals(new TabSheetPosition(Mode.GROUPS, token, Sort.NAME, 2, 0), saved.restore(true, 3));
        assertEquals(new TabSheetPosition(Mode.GROUPS, null, Sort.NAME, 0, 0), saved.restore(false, 10));
    }

    @Test public void rootPagesRetainScrollAndHandleEmptyLists() {
        for (Mode mode : Mode.values()) {
            var saved = new TabSheetPosition(mode, null, Sort.COUNT, 4, -10);
            assertEquals(saved, saved.restore(false, 9));
            assertEquals(new TabSheetPosition(mode, null, Sort.COUNT, 0, 0), saved.restore(false, 0));
        }
    }
}
