// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import org.junit.Test;
import static org.junit.Assert.*;

public class BottomBarStartupTest {
    static boolean tablet(Object context) { return context.equals("tablet"); }
    static boolean car() { return true; }
    static boolean phone() { return false; }

    @Test public void onlyStableArm64ChromeExposesTheNativeSetting() {
        assertTrue(BottomBarStartup.supportedHost("com.android.chrome", true));
        assertFalse(BottomBarStartup.supportedHost("com.chrome.beta", true));
        assertFalse(BottomBarStartup.supportedHost("com.android.chrome", false));
    }

    @Test public void keepsHostDeviceRestrictions() throws Exception {
        var tablet = getClass().getDeclaredMethod("tablet", Object.class);
        var phone = getClass().getDeclaredMethod("phone");
        var car = getClass().getDeclaredMethod("car");
        assertTrue(BottomBarStartup.supportedPhone("phone", tablet, phone));
        assertFalse(BottomBarStartup.supportedPhone("tablet", tablet, phone));
        assertFalse(BottomBarStartup.supportedPhone("phone", tablet, car));
        assertFalse(BottomBarStartup.supportedPhone(null, tablet, phone));
    }
}
