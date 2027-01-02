// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.R;
import io.github.chromix.host.SearchEnginePolicy.ResetResult;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public final class ChromeSettingsPageTest {
    @Test public void resetSuccessRequiresRemovalAndScheduledRebuild() {
        assertEquals(R.string.reset_default_search_engine_partial,
                ChromeSettingsPage.resetMessage(new ResetResult("A", 1, 1, false, false, true)));
        assertEquals(R.string.reset_default_search_engine_not_scheduled,
                ChromeSettingsPage.resetMessage(new ResetResult("A", 2, 0, false, false, false)));
        assertEquals(R.string.reset_default_search_engine_done_cleared,
                ChromeSettingsPage.resetMessage(new ResetResult("A", 2, 0, false, false, true)));
        assertEquals(R.string.reset_default_search_engine_done,
                ChromeSettingsPage.resetMessage(new ResetResult("A", 0, 0, false, false, true)));
    }
}
