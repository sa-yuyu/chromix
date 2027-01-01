// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class HostScanTimingTest {
    private long now;

    @Test public void sharedIndexIsExcludedFromCallingGroup() {
        HostScanTiming time = new HostScanTiming(() -> now);
        var dex = time.dexSteps();
        now = 4000;
        dex.accept("classes");
        now = 6000;
        dex.accept("indexStart");
        now = 26000;
        dex.accept("indexMethods");
        now = 29000;
        dex.accept("tabs");
        now = 30000;
        time.mark("theme");
        assertEquals("HOST_SCAN_US classes=4 indexMethods=20 tabs=5 theme=1 total=30", time.summary());
    }

    @Test public void cachedRunOmitsSkippedWorkAndStartsFresh() {
        now = 500000;
        HostScanTiming time = new HostScanTiming(() -> now);
        now += 2700;
        time.mark("fastRead");
        now += 1800;
        time.mark("fastBind");
        assertEquals("HOST_SCAN_US fastRead=2 fastBind=1 total=4", time.summary());
    }
}
