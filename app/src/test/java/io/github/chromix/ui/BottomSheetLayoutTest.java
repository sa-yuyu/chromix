// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.ui.TabSheetActions.Placement;
import io.github.chromix.ui.TabSheetActions.Span;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BottomSheetLayoutTest {
    @Test public void cardFitsPhysicalInsetsBeforeCenteringAndCapping() {
        assertEquals(new BottomSheet.Bounds(60, 460), BottomSheet.Bounds.fit(520, 60, 0, 600));
        assertEquals(new BottomSheet.Bounds(0, 460), BottomSheet.Bounds.fit(520, 0, 60, 600));
        assertEquals(new BottomSheet.Bounds(230, 600), BottomSheet.Bounds.fit(1000, 80, 20, 600));
        assertEquals(new BottomSheet.Bounds(170, 600), BottomSheet.Bounds.fit(1000, 20, 80, 600));
        assertEquals(new BottomSheet.Bounds(0, 0), BottomSheet.Bounds.fit(0, 0, 0, 600));
    }

    @Test public void toolbarControlsStayAlignedWithinSheetForEitherDirection() {
        Span left = new Span(8, 68);
        Span right = new Span(251, 312);
        for (boolean rtl : new boolean[]{false, true}) {
            var actions = Placement.fit(320, 48, rtl, rtl ? right : left, rtl ? left : right);
            assertTrue(actions.aligned());
            assertEquals(rtl ? right : left, actions.first());
            assertEquals(rtl ? left : right, actions.last());
            assertEquals(new Span(62, 257), actions.add());
            assertEquals(-8, actions.offset(-12, 320));
            assertEquals(4, actions.offset(4, 320));
            assertEquals(8, actions.offset(15, 320));
        }
    }

    @Test public void childMapsTheThreeActionsAndReportsInvalidIndices() {
        var actions = Placement.fit(320, 48, false, null, null);
        assertEquals(actions.first(), actions.child(0));
        assertEquals(actions.add(), actions.child(1));
        assertEquals(actions.last(), actions.child(2));
        for (int index : new int[]{-1, 3}) {
            var error = assertThrows(IndexOutOfBoundsException.class, () -> actions.child(index));
            assertEquals(Integer.toString(index), error.getMessage());
        }
    }

    @Test public void widerToolbarFallsBackToTheSameAnchorsAsTheAddressBar() {
        for (boolean rtl : new boolean[]{false, true}) {
            var actions = Placement.fit(600, 48, rtl, new Span(0, 200), new Span(800, 1000));
            assertFalse(actions.aligned());
            assertEquals(Placement.fit(600, 48, rtl, null, null), actions);
            assertEquals(new Span(84, 516), actions.add());
            assertEquals(rtl ? 480 : 0, actions.first().left());
        }
    }

    @Test public void narrowSheetsKeepTapTargetsInBounds() {
        for (int width = 0; width <= 600; width++) {
            var actions = Placement.fit(width, 48, false, null, null);
            assertTrue(actions.first().width() >= Math.min(width / 3, 48));
            assertTrue(actions.last().width() >= Math.min(width / 3, 48));
            assertTrue(actions.add().width() >= Math.min(width / 3, 48));
            assertTrue(actions.add().left() >= 0);
            assertTrue(actions.add().right() <= width);
            assertEquals(width / 2, actions.add().center(), 1);
        }
    }
}
