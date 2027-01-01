// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static org.junit.Assert.assertEquals;
import io.github.chromix.host.BrowserTabs.Group;
import java.util.List;
import org.junit.Test;

public final class TabGroupColorsTest {
    @Test public void suggestionFollowsPickerOrderAndCountsGroupsRatherThanTabs() {
        List<Integer> order = List.of(2, 0, 1);
        Group a = new Group("a", "A", 2, 20);
        Group b = new Group("b", "", 0, 1);
        Group c = new Group("c", "", 1, 2);
        Group missing = new Group("d", "", -1, 1);
        assertEquals(2, TabGroupColors.leastUsed(order, List.of(missing)));
        assertEquals(0, TabGroupColors.leastUsed(order, List.of(a)));
        assertEquals(1, TabGroupColors.leastUsed(order, List.of(a, b)));
        assertEquals(2, TabGroupColors.leastUsed(order, List.of(a, b, c)));
    }
}
