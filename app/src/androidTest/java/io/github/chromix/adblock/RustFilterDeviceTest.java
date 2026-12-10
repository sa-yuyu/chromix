package io.github.chromix.adblock;

import android.test.AndroidTestCase;

public final class RustFilterDeviceTest extends AndroidTestCase {
    public void testReplaceQueryAndClose() throws Exception {
        AdBlockNative.verifyInHost(getContext().getApplicationInfo());
    }
}
