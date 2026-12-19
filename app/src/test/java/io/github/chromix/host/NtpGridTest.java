// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import org.junit.Test;
import static org.junit.Assert.*;

public final class NtpGridTest {
    @Test public void wrapsOnlyOverflowAndMirrorsTheLastRow() {
        assertNull(NtpGrid.Cells.wrap(1176, 260, 267, 26, 4));
        assertNull(NtpGrid.Cells.wrap(0, 260, 267, 26, 8));
        assertNull(NtpGrid.Cells.wrap(500, 0, 267, 26, 8));
        var cells = NtpGrid.Cells.wrap(1176, 260, 267, 26, 9);
        assertEquals(4, cells.columns());
        assertEquals(853, cells.height());
        assertEquals(586, cells.top(8));
        assertEquals(147, cells.center(8, false));
        assertEquals(1029, cells.center(8, true));
        assertEquals(2, NtpGrid.Cells.wrap(600, 260, 310, 26, 9).columns());
    }

    @Test public void addButtonFollowsTwentyOneShortcuts() {
        var cells = NtpGrid.Cells.wrap(1176, 260, 267, 26, 22);
        assertEquals(6, cells.rows());
        assertEquals(cells.top(20), cells.top(21));
        assertEquals(cells.top(21) + 267, cells.height());
    }

    @Test public void mergesFeaturesWithoutRewritingUserOverrides() {
        String name = "NtpShortcutsRedesign";
        String feature = name + ":max_shortcuts_in_expanded_state/2147483647";
        assertArrayEquals(new String[]{"", "--enable-features=" + feature}, NtpGrid.withCapacity(null));
        String[] input = {"chrome", "--enable-features=Other", "--disable-features=Second"};
        assertArrayEquals(new String[]{"chrome", "--enable-features=Other," + feature,
                "--disable-features=Second"}, NtpGrid.withCapacity(input));
        assertEquals("--enable-features=Other", input[1]);
        for (String option : new String[]{"--disable-features=" + name, "--enable-features=" + name,
                "--enable-features=" + name + ":a/b", "--"}) {
            String[] original = {"chrome", option};
            assertSame(original, NtpGrid.withCapacity(original));
        }
    }
}
