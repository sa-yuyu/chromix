// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.view.Gravity;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BottomAddressBarHooksTest {
    @Test public void shortListsKeepHorizontalAlignmentAndAnchorAtBottom() {
        assertEquals(Gravity.START | Gravity.BOTTOM, BottomAddressBarHooks.bottomGravity(-1));
        assertEquals(Gravity.END | Gravity.BOTTOM, BottomAddressBarHooks.bottomGravity(Gravity.END | Gravity.TOP));
        assertEquals(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM, BottomAddressBarHooks.bottomGravity(Gravity.CENTER));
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
