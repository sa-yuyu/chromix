package io.github.chromix.ui;

import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HookStatusFixture;
import io.github.chromix.script.ChromeFlag;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Test;
import static io.github.chromix.host.HookStatus.Health.*;
import static io.github.chromix.ui.ChromeCompatibility.*;
import static org.junit.Assert.*;

public final class ChromeCompatibilityTest {
    @Test public void siteControlsPlacementIsIndependentOfModuleShortcuts() {
        var group = HookStatus.Group.PAGE_INFO;
        assertTrue(enabled("site_controls", group, false, false, flag -> flag == ChromeFlag.KEEP_SITE_CONTROLS));
        assertFalse(enabled("site_controls", group, true, true, flag -> flag == ChromeFlag.PAGE_INFO_ENTRY));
        assertFalse(enabled("page_info", group, true, true, flag -> flag == ChromeFlag.KEEP_SITE_CONTROLS));
        assertTrue(enabled("page_info", group, false, false, flag -> flag == ChromeFlag.PAGE_INFO_ENTRY));
        for (var hidden : List.of(ChromeFlag.HIDE_SITE_ABOUT, ChromeFlag.HIDE_SITE_HISTORY)) {
            assertTrue(enabled("page_info", group, false, false, flag -> flag == hidden));
            assertFalse(enabled("site_controls", group, false, false, flag -> flag == hidden));
        }
    }

    @Test public void newWindowsAreVisibleWithEitherConsumer() {
        for (String id : List.of("created_window", "created_window_resume")) {
            for (boolean scripts : List.of(false, true)) {
                for (boolean filter : List.of(false, true)) {
                    assertEquals(scripts || filter, enabled(id, HookStatus.Group.PAGE, scripts, filter, flag -> false));
                }
            }
        }
    }

    @After public void reset() { HookStatusFixture.resetHooks(); }

    @Test public void initializedCoreCanUseFallbackWhileOtherCallbacksWaitForUserInput() {
        HookStatusFixture.populate();
        var hooks = List.of(HookStatus.entry("document_dom"), HookStatus.entry("menu_click"));
        assertEquals(Status.UNKNOWN, classify(false, hooks, List.of(), PENDING, List.of()));
        assertEquals(Status.UNKNOWN, classify(true, List.of(), List.of(), OFF, List.of()));
        assertEquals(Status.FULL, classify(true, hooks, List.of(), OFF, List.of()));
        assertEquals(Status.FULL, classify(true, hooks, List.of(), OK, List.of(port(true, true), port(false, true))));
        assertEquals(Status.PARTIAL, classify(true, hooks, List.of(), OK, List.of(port(true, true), port(false, false))));
        assertEquals("core", port(true, true).bucket());
        assertEquals("core", port(false, false).bucket());
        assertEquals(Status.PARTIAL, classify(true, hooks, List.of(), DEGRADED, List.of()));
        assertEquals(Status.NONE, classify(true, HookStatus.all(), List.of(), DEGRADED, List.of()));
    }

    @Test public void navigationFailureDegradesOnlyItsOwnCapability() {
        HookStatusFixture.populate();
        HookStatus.failed("document_navigation", new IllegalStateException());
        var dom = HookStatus.entry("document_dom");
        var navigation = HookStatus.entry("document_navigation");
        assertEquals(ERROR, navigation.health);
        assertEquals(Status.PARTIAL, classify(true, List.of(dom, navigation), List.of(), OK, List.of()));
        assertEquals(Status.FULL, classify(true, List.of(dom), List.of(), OK, List.of()));
        HookStatus.failed("document_page", new IllegalStateException());
        assertEquals(Status.NONE, classify(true, List.of(dom, navigation, HookStatus.entry("document_page")),
                List.of(), OK, List.of()));
    }

    @Test public void serviceCallbackIsSharedAndOnlyInstalledCallbacksCountAsAvailable() {
        HookStatusFixture.populate();
        var hooks = List.of(HookStatus.entry("document_dom"));
        var caps = new ArrayList<Capability>();
        addNativeCapabilities(caps, OFF, false, "install_failed", "");
        assertTrue(caps.isEmpty());
        for (var status : List.of("installed_dynamic", "installed_cached")) {
            caps.clear();
            addNativeCapabilities(caps, OK, false, status, "pageRestore=signature_mismatch");
            assertEquals(1, caps.size());
            assertEquals(Status.FULL, classify(true, hooks, List.of(), OK, caps));
        }
        for (var status : List.of("disabled", "install_failed", "jni_unavailable", "located", "unknown")) {
            caps.clear();
            addNativeCapabilities(caps, OK, true, status, "pageRestore=ready");
            assertEquals(DEGRADED, caps.get(0).health());
            assertEquals("core", caps.get(0).bucket());
            assertEquals(OK, caps.get(1).health());
            assertEquals("adblock", caps.get(1).bucket());
            assertEquals(Status.PARTIAL, classify(true, hooks, List.of(), OK, caps));
        }
    }

    @Test public void pageRestorationRequiresAnActiveBridgeAndAnExactCapabilityResult() {
        HookStatusFixture.populate();
        var hooks = List.of(HookStatus.entry("document_dom"));
        var caps = new ArrayList<Capability>();
        addNativeCapabilities(caps, PENDING, true, "preparing", "");
        assertEquals(2, caps.size());
        assertTrue(caps.stream().allMatch(c -> c.health() == PENDING));
        assertEquals("core", caps.get(0).bucket());
        assertEquals("adblock", caps.get(1).bucket());
        assertEquals(Status.UNKNOWN, classify(true, hooks, List.of(), PENDING, caps));
        caps.clear();
        addNativeCapabilities(caps, OK, true, "installed_cached", "status=installed pageRestore=ready pageSeeded=0 pageSkipped=1");
        assertEquals(Status.FULL, classify(true, hooks, List.of(), OK, caps));
        for (var status : List.of("", "pageRestore=disabled", "pageRestore=page_detector_unavailable",
                "pageRestore=ready_later", "otherpageRestore=ready", "pageRestore=signature_mismatch")) {
            caps.clear();
            addNativeCapabilities(caps, OK, true, "installed_dynamic", status);
            assertEquals(DEGRADED, caps.get(1).health());
            assertEquals(Status.PARTIAL, classify(true, hooks, List.of(), OK, caps));
        }
        caps.clear();
        addNativeCapabilities(caps, DEGRADED, true, "installed_dynamic", "pageRestore=ready");
        assertEquals(OK, caps.get(0).health());
        assertEquals(DEGRADED, caps.get(1).health());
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
        assertTrue(enabled("bottom_bar_activation", HookStatus.Group.BOTTOM_BAR, false, false, flag -> false));
        assertFalse(enabled("bottom_bar_layout", HookStatus.Group.BOTTOM_BAR, true, true, flag -> false));
        assertTrue(enabled("bottom_bar_layout", HookStatus.Group.BOTTOM_BAR, false, false,
                flag -> flag == ChromeFlag.BOTTOM_TOOLBAR_CUSTOM));
    }

    @Test public void downloadsUseTheMenuClickEvenWhenScriptEntriesAreHidden() {
        var group = HookStatus.Group.MENU;
        assertTrue(enabled("menu_click", group, false, false, flag -> flag == ChromeFlag.DOWNLOADER_ENABLED));
        assertFalse(enabled("menu_build", group, false, false, flag -> flag == ChromeFlag.DOWNLOADER_ENABLED));
        assertFalse(enabled("menu_click", group, false, false, flag -> false));
    }

    @Test public void bottomControlsCanBeEnabledIndependently() {
        var group = HookStatus.Group.BOTTOM_BAR;
        for (int mask = 0; mask < 512; mask++) {
            var flags = java.util.EnumSet.noneOf(ChromeFlag.class);
            ChromeFlag[] options = { ChromeFlag.BOTTOM_TOOLBAR_CUSTOM, ChromeFlag.BOTTOM_ADDRESS_CUSTOM,
                    ChromeFlag.BOTTOM_TOOLBAR_TABS, ChromeFlag.BOTTOM_TOOLBAR_MENU,
                    ChromeFlag.BOTTOM_ADDRESS_TABS, ChromeFlag.BOTTOM_ADDRESS_MENU, ChromeFlag.BOTTOM_ADDRESS_INPUT,
                    ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK, ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU };
            for (int i = 0; i < options.length; i++) if ((mask & (1 << i)) != 0) flags.add(options[i]);
            boolean toolbar = (mask & 1) != 0;
            boolean address = (mask & 2) != 0;
            boolean toolbarMenu = toolbar && (mask & 8) != 0;
            boolean addressTabs = address && (mask & 16) != 0;
            boolean addressMenu = address && (mask & 32) != 0;
            java.util.function.Predicate<ChromeFlag> on = flags::contains;
            assertEquals(toolbar, enabled("bottom_bar_layout", group, false, false, on));
            assertEquals(toolbar && (mask & 384) != 0, enabled("bottom_bar_top_hide", group, false, false, on));
            assertEquals(address, enabled("bottom_address_content", group, false, false, on));
            assertEquals(address, enabled("bottom_address_ntp", group, false, false, on));
            assertEquals(address, enabled("bottom_address_inset", group, false, false, on));
            assertEquals(address && (mask & 64) != 0, enabled("bottom_address_input", group, false, false, on));
            assertEquals(addressTabs, enabled("bottom_address_tabs", group, false, false, on));
            assertEquals(addressTabs, enabled("bottom_address_swipe", group, false, false, on));
            assertEquals(addressTabs, enabled("bottom_address_animation", group, false, false, on));
            assertEquals(addressMenu, enabled("bottom_address_menu", group, false, false, on));
            assertEquals(toolbarMenu || addressMenu, enabled("menu_build", HookStatus.Group.MENU, false, false, on));
        }
    }

    @Test public void startupNtpSystemInstallAndSettingsVisibilityMatchActualLifecycle() {
        assertTrue(enabled("ui_intent", HookStatus.Group.SYSTEM, false, false, flag -> false));
        assertTrue(enabled("settings_main", HookStatus.Group.SETTINGS, false, false, flag -> false));
        assertFalse(enabled("install_link", HookStatus.Group.INSTALL, false, true, flag -> false));
        assertTrue(enabled("install_link", HookStatus.Group.INSTALL, true, false, flag -> false));

        assertFalse(enabled("startup_view", HookStatus.Group.STARTUP, false, false, flag -> false));
        assertTrue(enabled("startup_view", HookStatus.Group.STARTUP, true, false, flag -> false));
        assertTrue(enabled("startup_view", HookStatus.Group.STARTUP, false, true, flag -> false));
        assertTrue(enabled("startup_view", HookStatus.Group.STARTUP, false, false,
                flag -> flag == ChromeFlag.STARTUP_NEW_TAB));
        assertFalse(enabled("webrtc_profile", HookStatus.Group.STARTUP, true, true, flag -> false));
        assertTrue(enabled("webrtc_profile", HookStatus.Group.STARTUP, false, false,
                flag -> flag == ChromeFlag.DISABLE_WEB_RTC));
        assertTrue(enabled("webrtc_profile", HookStatus.Group.STARTUP, false, false,
                flag -> flag == ChromeFlag.DISABLE_QUIC));
        assertTrue(enabled("startup_new_tab", HookStatus.Group.STARTUP, false, false,
                flag -> flag == ChromeFlag.STARTUP_NEW_TAB));
        assertFalse(enabled("startup_new_tab", HookStatus.Group.STARTUP, true, true, flag -> false));

        assertFalse(enabled("plus_homepage", HookStatus.Group.NTP, true, true, flag -> false));
        assertTrue(enabled("plus_homepage", HookStatus.Group.NTP, false, false,
                flag -> flag == ChromeFlag.PLUS_HOMEPAGE));
        assertTrue(enabled("ntp_grid", HookStatus.Group.NTP, false, false,
                flag -> flag == ChromeFlag.NTP_GRID));
        assertTrue(enabled("ntp_limit", HookStatus.Group.NTP, false, false,
                flag -> flag == ChromeFlag.NTP_GRID));
        assertTrue(enabled("manual_ntp_shortcuts_only", HookStatus.Group.NTP, false, false,
                flag -> flag == ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY));
        assertFalse(enabled("unknown_ntp", HookStatus.Group.NTP, true, true, flag -> true));

        for (String id : List.of("startup_frame", "startup_first_draw")) {
            HookStatus.disabled(id);
            assertFalse(id, visible(HookStatus.entry(id), true, true, flag -> true));
            HookStatusFixture.attempting(id, "Host#draw()");
            assertTrue(id, visible(HookStatus.entry(id), false, false, flag -> false));
            HookStatus.removed(id);
            assertTrue(id, visible(HookStatus.entry(id), false, false, flag -> false));
            HookStatus.failed(id, new IllegalStateException("fail"));
            assertTrue(id, visible(HookStatus.entry(id), false, false, flag -> false));
        }

        HookStatus.disabled("ntp_grid");
        assertTrue(visible(HookStatus.entry("ntp_grid"), false, false, flag -> flag == ChromeFlag.NTP_GRID));
        assertFalse(visible(HookStatus.entry("ntp_grid"), false, false, flag -> false));
    }
}
