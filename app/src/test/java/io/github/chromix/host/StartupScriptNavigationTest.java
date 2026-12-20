package io.github.chromix.host;

import android.app.Activity;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public final class StartupScriptNavigationTest {
    private static StartupScriptNavigation.Delegate delegate(boolean startupNewTabEnabled) {
        return new StartupScriptNavigation.Delegate() {
            @Override public boolean isWebUrl(String url) { return false; }
            @Override public boolean hasEarlyScript(String url) { return false; }
            @Override public boolean earlyReady(Object contents) { return false; }
            @Override public boolean needsFilter(String url) { return false; }
            @Override public boolean filterReady(Object contents) { return false; }
            @Override public boolean canWaitForFilter(Object contents, String url, boolean observed) { return false; }
            @Override public void launcherStart(Activity activity) {}
            @Override public boolean startupNewTabEnabled() { return startupNewTabEnabled; }
            @Override public void prepareNavigation(Object contents, int tabId, long deadline,
                                                    boolean early, boolean filter, String url) {}
        };
    }

    @Before public void resetStartupNewTab() {
        HookStatus.attempting(StartupNewTab.ID, "");
    }

    @Test public void coldStartIsHandledOnceAndNotRetiredByLaterCallbacks() {
        var state = new StartupScriptNavigation.ColdStart();
        int[] retired = {0};
        assertTrue(state.begin(false, () -> retired[0]++));
        assertEquals(0, retired[0]);
        state.retire(() -> retired[0]++);
        assertEquals(0, retired[0]);
        assertFalse(state.begin(false, () -> retired[0]++));
        assertEquals(0, retired[0]);
    }

    @Test public void restoredLaunchRetiresStartupNewTabImmediately() {
        var enabledState = new StartupScriptNavigation.ColdStart();
        var enabledDelegate = delegate(true);
        assertFalse(enabledState.begin(true, () -> StartupScriptNavigation.retireStartupNewTab(enabledDelegate)));
        assertEquals(HookStatus.Health.DONE, HookStatus.entry(StartupNewTab.ID).health);

        HookStatus.attempting(StartupNewTab.ID, "");
        var disabledState = new StartupScriptNavigation.ColdStart();
        var disabledDelegate = delegate(false);
        assertFalse(disabledState.begin(true, () -> StartupScriptNavigation.retireStartupNewTab(disabledDelegate)));
        assertEquals(HookStatus.Health.OFF, HookStatus.entry(StartupNewTab.ID).health);
    }

    @Test public void backgroundTimeoutRetiresStartupNewTabOnce() {
        var state = new StartupScriptNavigation.ColdStart();
        int[] retired = {0};
        var enabledDelegate = delegate(true);
        state.retire(() -> {
            retired[0]++;
            StartupScriptNavigation.retireStartupNewTab(enabledDelegate);
        });
        state.retire(() -> retired[0]++);
        assertEquals(1, retired[0]);
        assertEquals(HookStatus.Health.DONE, HookStatus.entry(StartupNewTab.ID).health);

        HookStatus.attempting(StartupNewTab.ID, "");
        var disabledState = new StartupScriptNavigation.ColdStart();
        var disabledDelegate = delegate(false);
        disabledState.retire(() -> StartupScriptNavigation.retireStartupNewTab(disabledDelegate));
        assertEquals(HookStatus.Health.OFF, HookStatus.entry(StartupNewTab.ID).health);
    }

    @Test public void incognitoDefaultsToDisabledAndGatesEarlyAndFilterIndependently() {
        var defaultDelegate = delegate(true);
        assertFalse(defaultDelegate.incognitoScriptsEnabled());
        assertFalse(defaultDelegate.incognitoFilterEnabled());

        var matrix = new boolean[][]{
                {false, false},
                {true, false},
                {false, true},
                {true, true}
        };
        for (boolean[] flags : matrix) {
            boolean incScripts = flags[0];
            boolean incFilter = flags[1];
            StartupScriptNavigation.Delegate d = new StartupScriptNavigation.Delegate() {
                @Override public boolean isWebUrl(String url) { return true; }
                @Override public boolean hasEarlyScript(String url) { return true; }
                @Override public boolean earlyReady(Object contents) { return false; }
                @Override public boolean needsFilter(String url) { return true; }
                @Override public boolean filterReady(Object contents) { return false; }
                @Override public boolean canWaitForFilter(Object contents, String url, boolean observed) { return false; }
                @Override public void launcherStart(Activity activity) {}
                @Override public boolean incognitoScriptsEnabled() { return incScripts; }
                @Override public boolean incognitoFilterEnabled() { return incFilter; }
                @Override public void prepareNavigation(Object contents, int tabId, long deadline,
                                                        boolean early, boolean filter, String url) {}
            };
            // Regular tabs always evaluate host rules/scripts regardless of incognito toggles.
            assertTrue(StartupScriptNavigation.allowEarly(d, false, "https://example.com/"));
            assertTrue(StartupScriptNavigation.allowFilter(d, false, "https://example.com/"));
            // Incognito tabs are gated independently by each toggle.
            assertEquals(incScripts, StartupScriptNavigation.allowEarly(d, true, "https://example.com/"));
            assertEquals(incFilter, StartupScriptNavigation.allowFilter(d, true, "https://example.com/"));
        }
    }
}
