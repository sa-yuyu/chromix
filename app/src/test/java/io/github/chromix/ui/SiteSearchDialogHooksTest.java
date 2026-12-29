// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.view.View;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SiteSearchDialogHooksTest {
    @Test public void matchesOnlyNativeAddSiteRowShape() {
        // site_search_add_item.xml: [ImageView(no id), TextView(@id/text)]
        assertTrue(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, View.NO_ID, true, false, false, false));

        // site_search_more_item.xml: [ImageView(@id/action_icon), TextView(@id/text)]
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, 0x7f0100a3, true, true, false, false));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, 0x7f0100a3, true, false, false, false));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, View.NO_ID, true, true, false, false));

        // site_search_engine_item.xml: [ImageView(@id/favicon), LinearLayout(@id/name, @id/shortcut), ListMenuButton]
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                3, true, 0x7f01056a, false, false, true, true));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, View.NO_ID, true, false, true, false));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, View.NO_ID, true, false, false, true));

        // Wrong child counts or widget types.
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                1, true, View.NO_ID, true, false, false, false));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                3, true, View.NO_ID, true, false, false, false));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, false, View.NO_ID, true, false, false, false));
        assertFalse(SiteSearchDialogHooks.matchesAddSiteRowShape(
                2, true, View.NO_ID, false, false, false, false));
    }
}
