package io.github.chromix.ui;

import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HookStatusFixture;
import io.github.chromix.script.ChromeFlag;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import static io.github.chromix.host.HookStatus.Health.*;
import static io.github.chromix.ui.ChromeCompatibility.*;
import static org.junit.Assert.*;

public final class ChromeCompatibilityTest {
    @After public void reset() { HookStatusFixture.resetHooks(); }

    @Test public void initializedCoreCanUseFallbackWhileOtherCallbacksWaitForUserInput() {
        HookStatusFixture.populate();
        var hooks = List.of(HookStatus.entry("document_dom"), HookStatus.entry("menu_click"));
        assertEquals(Status.UNKNOWN, classify(false, hooks, List.of(), PENDING, List.of()));
        assertEquals(Status.UNKNOWN, classify(true, List.of(), List.of(), OFF, List.of()));
        assertEquals(Status.FULL, classify(true, hooks, List.of(), OFF, List.of()));
        assertEquals(Status.FULL, classify(true, hooks, List.of(), OK, List.of(port(true, true), port(false, true))));
        assertEquals(Status.PARTIAL, classify(true, hooks, List.of(), OK, List.of(port(true, true), port(false, false))));
        assertEquals(Status.PARTIAL, classify(true, hooks, List.of(), DEGRADED, List.of()));
        assertEquals(Status.NONE, classify(true, HookStatus.all(), List.of(), DEGRADED, List.of()));
    }

    @Test public void disabledFeaturesDoNotReportStaleErrorsAndSharedHooksStayInScope() {
        assertFalse(enabled("script_port", HookStatus.Group.PAGE, false, true, flag -> false));
        assertFalse(enabled("script_visibility", HookStatus.Group.PAGE, false, true, flag -> false));
        assertTrue(enabled("script_visibility", HookStatus.Group.PAGE, true, false, flag -> false));
        assertTrue(enabled("document_dom", HookStatus.Group.PAGE, false, true, flag -> false));
        assertFalse(enabled("document_dom", HookStatus.Group.PAGE, false, false, flag -> false));
        assertFalse(enabled("download_delegate", HookStatus.Group.DOWNLOAD, true, true, flag -> false));
        assertTrue(enabled("download_delegate", HookStatus.Group.DOWNLOAD, false, false,
                flag -> flag == ChromeFlag.CONFIRM_DOWNLOAD));
        assertFalse(enabled("page_info", HookStatus.Group.PAGE_INFO, true, true, flag -> false));
    }
}
