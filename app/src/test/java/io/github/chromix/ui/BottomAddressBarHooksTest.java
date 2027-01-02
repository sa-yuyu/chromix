// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.view.Gravity;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BottomAddressBarHooksTest {
    @Test public void bottomMenuAndTabsRequireTheSameVisibleAddressRow() {
        assertFalse(BottomAddressBarHooks.inBottomRow(90, 60, 120, 1200));
        assertFalse(BottomAddressBarHooks.inBottomRow(1100, 60, 120, 1200));
        assertTrue(BottomAddressBarHooks.inBottomRow(1100, 1080, 1140, 1200));
        assertTrue(BottomAddressBarHooks.inBottomRow(1080, 1080, 1140, 1200));
        assertFalse(BottomAddressBarHooks.inBottomRow(1140, 1080, 1140, 1200));
        assertFalse(BottomAddressBarHooks.inBottomRow(600, 550, 650, 1200));
    }

    @Test public void toolbarAnimationFollowsBothEdgesAndLeavesCenteredLaunchesAlone() {
        for (int start = -1; start <= 6; start++) {
            assertEquals(start >= 0 && start <= 3, BottomAddressBarHooks.toolbarStart(start));
        }
    }

    @Test public void anchorFollowsPhysicalButtonIncludingMirroredAndNarrowLayouts() {
        assertEquals(756, BottomAddressBarHooks.startLeft(884, 256, 1280));
        assertEquals(268, BottomAddressBarHooks.startLeft(396, 256, 1280));
        assertEquals(512, BottomAddressBarHooks.startLeft(640, 256, 1280));
        assertEquals(0, BottomAddressBarHooks.startLeft(7, 41, 203));
        assertEquals(162, BottomAddressBarHooks.startLeft(197, 41, 203));
    }

    @Test public void keyboardOpeningDoesNotDipBelowTheOriginalBar() {
        var opening = new BottomInputAnimation.Opening(0, 1046);
        assertFalse(opening.shouldDraw(703, 395, 182));
        assertFalse(opening.shouldDraw(703, 1098, 182));
        assertFalse(opening.shouldDraw(703, 1060, 182));
        assertTrue(opening.shouldDraw(703, 980, 182));
        assertTrue(opening.settled(703));
        assertFalse(opening.settled(0));
        assertTrue(opening.shouldDraw(0, 1046, 182));
        assertFalse(opening.shouldDraw(703, 1098, 182));
        assertTrue(opening.shouldDraw(703, 1030, 182));
    }

    @Test public void secondFrameJumpAfterDipIsStillDeferredUpToLimit() {
        var opening = new BottomInputAnimation.Opening(0, 1046);
        assertFalse(opening.shouldDraw(703, 1098, 182)); // frame 1: dip
        assertFalse(opening.shouldDraw(703, 395, 182));  // frame 2: premature jump
        assertFalse(opening.shouldDraw(703, 395, 182));  // frame 3: premature jump
        assertTrue(opening.shouldDraw(703, 395, 182));   // frame 4: cap reached
        assertTrue(opening.settled(703));
    }

    @Test public void stalledOrCancelledKeyboardCannotBlockDrawing() {
        var opening = new BottomInputAnimation.Opening(0, 1046);
        for (int i = 0; i < 3; i++) assertFalse(opening.shouldDraw(703, 1098, 182));
        assertTrue(opening.settled(703));
        assertTrue(opening.shouldDraw(703, 1098, 182));
        assertTrue(opening.shouldDraw(0, 1046, 182));
        assertFalse(opening.shouldDraw(703, 395, 182));
        assertTrue(opening.shouldDraw(0, 1046, 182));
        assertTrue(opening.shouldDraw(703, 990, 182));
    }

    @Test public void defersOnlyThePrematureKeyboardHeightJump() {
        assertFalse(new BottomInputAnimation.Opening(0, 1200).shouldDraw(1100, 160, 150));
        // Test the production frame gate, including the boundary where a rise is exactly half the IME.
        assertTrue(new BottomInputAnimation.Opening(1100, 1200).shouldDraw(1100, 160, 150));
        assertTrue(new BottomInputAnimation.Opening(0, 1200).shouldDraw(1100, 650, 150));
        assertTrue(new BottomInputAnimation.Opening(1100, 160).shouldDraw(0, 1200, 150));
        assertTrue(new BottomInputAnimation.Opening(0, 1200).shouldDraw(60, 1140, 150));
        assertTrue(new BottomInputAnimation.Opening(0, 1200).shouldDraw(0, 160, 150));
    }

    @Test public void shortListsKeepHorizontalAlignmentAndAnchorAtBottom() {
        assertEquals(Gravity.START | Gravity.BOTTOM, BottomSuggestions.bottomGravity(-1));
        assertEquals(Gravity.END | Gravity.BOTTOM, BottomSuggestions.bottomGravity(Gravity.END | Gravity.TOP));
        assertEquals(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, BottomSuggestions.bottomGravity(Gravity.CENTER));
    }

    @Test public void unsupportedPositionSignatureIsLeftAlone() {
        Object[] args = {true, true, false, true, false, false, false, false, false, 1};
        Object[] original = args.clone();
        BottomAddressBarHooks.adjustPosition(args, true);
        assertArrayEquals(original, args);
    }

    @Test public void editingOnlyOverridesFocusWithBottomPreferenceAndOptIn() {
        for (int mask = 0; mask < 256; mask++) {
            Object[] original = new Object[9];
            for (int i = 0; i < 8; i++) original[i] = (mask & (1 << i)) != 0;
            original[8] = mask & 1;
            for (boolean input : new boolean[]{false, true}) {
                Object[] args = original.clone();
                BottomAddressBarHooks.adjustPosition(args, input);
                for (int i = 0; i < args.length; i++) {
                    boolean ignore = (mask & 128) == 0 && (i == 1 || (input && i == 3));
                    assertEquals(ignore ? Boolean.FALSE : original[i], args[i]);
                }
            }
        }
    }
}
