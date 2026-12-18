// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix;

import org.junit.Test;
import static org.junit.Assert.*;

public final class StartupRestoreReloadTest {
    @Test public void replayRequiresTheOriginalTabAndALiveWindow() {
        Object tab = new Object();
        assertTrue(StartupRestoreReload.stillSelected(tab, () -> tab));
        assertFalse(StartupRestoreReload.stillSelected(tab, Object::new));
        assertFalse(StartupRestoreReload.stillSelected(tab, () -> null));
        assertFalse(StartupRestoreReload.stillSelected(tab, () -> { throw new IllegalStateException("window closed"); }));
        assertFalse(StartupRestoreReload.stillSelected(tab, () -> { throw new NoSuchMethodError(); }));
    }
}
