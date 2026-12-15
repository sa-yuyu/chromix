package io.github.chromix.host;

import org.junit.Test;
import static org.junit.Assert.*;

public class NavigationGuardTest {
    public static class Params {
        public boolean replace;
        public String other;
    }

    @Test public void onlyWritableBooleanFieldCanMarkAReplacement() throws Exception {
        Params params = new Params();
        assertTrue(StartupScriptNavigation.markReplacement(null, params));
        assertFalse(params.replace);
        assertFalse(StartupScriptNavigation.markReplacement(Params.class.getField("other"), params));
        assertFalse(StartupScriptNavigation.markReplacement(Params.class.getField("replace"), new Object()));
        assertNull(params.other);
        assertTrue(StartupScriptNavigation.markReplacement(Params.class.getField("replace"), params));
        assertTrue(params.replace);
    }

    @Test public void unknownDexCannotAuthorizeNavigationFlagWrites() {
        assertFalse(ChromeDexIndex.verifiedWarmupDex(new byte[32]));
    }
}
