package io.github.chromix.host;

import io.github.chromix.ui.HookStatusPage;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

public final class HookStatusTest {
    @Before public void resetEntries() {
        for (HookStatus.Entry entry : HookStatus.all()) {
            HookStatus.attempting(entry.id, ""); HookStatus.removed(entry.id);
        }
    }
    private HookStatus.Target active(String id, HookStatus.Check check) {
        HookStatus.attempting(id, "Host#event()");
        HookStatus.Target point = HookStatus.target(id, "Host#event()");
        HookStatus.registered(point, check); HookStatus.installed(id);
        return point;
    }
    @Test public void verifiedCacheSyncKeepsDependenciesWithoutRegisteringHooks() {
        String id = "omnibox_site_search_flag";
        HookStatus.synced(id, SiteSearchCache.KEY);
        HookStatus.checkDependencies(id, key -> !"turl_jni_remove".equals(key));
        assertEquals(HookStatus.Health.DEGRADED, HookStatus.entry(id).health);
        assertEquals(java.util.List.of("turl_jni_remove"), HookStatus.entry(id).missingOptional);
        HookStatus.checkDependencies(id, key -> true);
        assertEquals(HookStatus.Health.OK, HookStatus.entry(id).health);
        assertTrue(HookStatus.entry(id).checked);
        assertFalse(HookStatus.isInstalled(id));
        assertEquals(0, HookStatus.entry(id).registered);
        HookStatus.disabled(id);
        assertEquals(HookStatus.Health.OFF, HookStatus.entry(id).health);
    }

    @Test public void appendingTargetsPreservesChecksAndFailuresUntilReinstalled() {
        for (String id : java.util.List.of("omnibox_engine_bar", "omnibox_site_search_add", "ntp_limit")) {
            int[] checked = {0};
            HookStatus.Target first = active(id, () -> checked[0]++);
            HookStatus.completed(first, new IllegalArgumentException("private"));
            HookStatus.appending(id, "Host#second()");
            HookStatus.Target second = HookStatus.target(id, "Host#second()");
            HookStatus.registered(second, () -> checked[0]++);
            HookStatus.installed(id);
            HookStatus.check();
            var entry = HookStatus.entry(id);
            assertEquals(2, checked[0]);
            assertEquals(2, entry.registered);
            assertEquals(1, entry.triggered);
            assertEquals(HookStatus.Health.ERROR, entry.health);
            assertTrue(entry.details().contains("Host#event()\n回调异常"));
            assertTrue(entry.details().contains("Host#second()"));
            assertFalse(entry.details().contains("private"));
            HookStatus.completed(first, null);
            HookStatus.completed(second, null);
            assertEquals(HookStatus.Health.OK, HookStatus.entry(id).health);
            assertEquals(2, HookStatus.entry(id).triggered);
            active(id, () -> {});
            HookStatus.completed(second, new IllegalStateException());
            assertEquals(1, HookStatus.entry(id).registered);
            assertEquals(0, HookStatus.entry(id).triggered);
            HookStatus.removed(id);
        }
    }

    @Test public void failedRegistrationListsOnlyKnownMissingKeysAndKeepsEarlierTargets() {
        String id = "omnibox_engine_bar";
        HookStatus.completed(active(id, () -> {}), null);
        HookStatus.check();
        HookStatus.appending(id, "Host#second()");
        HookStatus.target(id, "Host#second()");
        HookStatus.failed(id, new ChromeHostResolver.MissingBinding("omnibox_med_provider", "private"));
        var entry = HookStatus.entry(id);
        assertEquals(1, entry.registered);
        assertEquals(1, entry.triggered);
        assertEquals(HookStatus.Health.ERROR, entry.health);
        assertTrue(entry.details().contains("Host#event()\n回调正常"));
        assertTrue(entry.details().contains("Host#second()\n注册失败"));
        assertTrue(entry.details().contains("缺少必要依赖　omnibox_med_provider"));
        HookStatus.failed(id, new ChromeHostResolver.MissingBinding("private", "private"));
        assertFalse(HookStatus.entry(id).details().contains("private"));
    }

    @Test public void dependenciesRespectFallbacksAndErrorPrecedence() {
        String id = "omnibox_engine_bar";
        var target = active(id, () -> {});
        HookStatus.completed(target, null);
        HookStatus.check();
        HookStatus.checkDependencies(id, key -> !key.equals("site_search_cat_list"));
        var snapshot = HookStatus.entry(id);
        assertEquals(HookStatus.Health.DEGRADED, snapshot.health);
        assertTrue(snapshot.details().contains("缺少可选依赖　site_search_cat_list"));
        assertEquals("部分功能已降级", HookStatus.summary());
        HookStatus.completed(target, new IllegalArgumentException());
        assertEquals(HookStatus.Health.ERROR, HookStatus.entry(id).health);
        HookStatus.completed(target, null);
        HookStatus.checkDependencies(id, key -> !key.equals("site_search_cat_list") && !key.equals("turl_jni_get_all"));
        assertEquals(java.util.List.of("site_search_cat_list", "turl_jni_get_all"),
                HookStatus.entry(id).missingRequired);
        assertEquals(HookStatus.Health.ERROR, HookStatus.entry(id).health);
        HookStatus.checkDependencies(id, key -> !key.equals("turl_jni_get_all"));
        assertEquals(HookStatus.Health.OK, HookStatus.entry(id).health);
        assertTrue(HookStatus.entry(id).missingRequired.isEmpty());
        assertEquals(HookStatus.Health.DEGRADED, snapshot.health);
        HookStatus.disabled(id);
        HookStatus.checkDependencies(id, key -> false);
        assertEquals(HookStatus.Health.OFF, HookStatus.entry(id).health);
    }

    @Test public void dependencyKeysArePartOfTheHostIndex() {
        var known = new java.util.HashSet<>(java.util.List.of(ChromeDexIndex.KEYS));
        known.addAll(java.util.List.of(ChromeDexSearchEngines.JNI_KEYS));
        for (String id : HookDependencies.IDS) {
            active(id, () -> {});
            HookStatus.checkDependencies(id, key -> {
                assertTrue(id + " -> " + key, known.contains(key));
                return false;
            });
            var entry = HookStatus.entry(id);
            assertTrue(java.util.Collections.disjoint(entry.missingRequired, entry.missingOptional));
            assertFalse(entry.missingRequired.isEmpty() && entry.missingOptional.isEmpty());
            for (var key : entry.missingRequired) assertTrue(key, known.contains(key));
            for (var key : entry.missingOptional) assertTrue(key, known.contains(key));
        }
    }

    @Test public void intentArgumentsCanBeReversedOrHaveAdditionalParameters() {
        for (Object[] args : new Object[][] {{"intent", 11}, {11, "intent"}, {null, 11, "intent", true}}) {
            HookInstaller.Call call = new HookInstaller.Call(null, args);
            assertEquals(Integer.valueOf(11), call.argument(Integer.class));
            assertEquals("intent", call.argument(CharSequence.class));
            assertNull(call.argument(Long.class));
        }
    }

    @Test public void resolvingAnEntryDoesNotClaimItsCallbackWorks() {
        int[] checks = {0};
        HookStatus.Target point = active("menu_click", () -> checks[0]++);
        assertEquals("待检查", HookStatus.entry("menu_click").state);
        HookStatus.check();
        assertEquals(1, checks[0]);
        assertEquals("入口可用 · 待触发验证", HookStatus.entry("menu_click").state);
        assertEquals("部分入口待触发验证", HookStatus.summary());
        HookStatus.completed(point, null);
        assertEquals("回调正常", HookStatus.entry("menu_click").state);
        assertEquals("回调正常", HookStatus.summary());
        assertFalse(HookStatus.entry("menu_click").details().contains("触发次数"));
        assertFalse(HookStatus.entry("menu_click").details().contains("已安装"));
    }
    @Test public void callbackFailureCanRecoverButKeepsSanitizedHistory() {
        HookStatus.Target point = active("menu_click", () -> {});
        HookStatus.check();
        HookStatus.error(point, new IllegalStateException("https://private.example/secret"));
        HookStatus.completed(point, new IllegalStateException());
        HookStatus.Entry failed = HookStatus.entry("menu_click");
        assertEquals("回调异常", failed.state);
        assertTrue(failed.error.contains("IllegalStateException"));
        assertFalse(failed.details().contains("private.example"));
        HookStatus.check();
        assertEquals("回调异常", HookStatus.entry("menu_click").state);
        HookStatus.completed(point, null);
        assertEquals("回调正常", HookStatus.entry("menu_click").state);
        assertEquals(failed.error, HookStatus.entry("menu_click").error);
        assertEquals("回调异常", failed.state);
    }
    @Test public void refreshDetectsTargetFailureEvenAfterASuccessfulCallback() {
        boolean[] fail = {false};
        HookStatus.Target point = active("menu_build", () -> {
            if (fail[0]) throw new NoSuchMethodException("private target data");
        });
        HookStatus.completed(point, null); HookStatus.check();
        assertEquals("回调正常", HookStatus.entry("menu_build").state);
        fail[0] = true; HookStatus.check();
        assertEquals("入口检查失败", HookStatus.entry("menu_build").state);
        assertTrue(HookStatus.entry("menu_build").details().contains("NoSuchMethodException"));
        assertFalse(HookStatus.entry("menu_build").details().contains("private target data"));
        assertEquals("存在异常 · 查看各入口状态", HookStatus.summary());
        fail[0] = false; HookStatus.check();
        assertEquals("回调正常", HookStatus.entry("menu_build").state);
    }
    @Test public void overlappingCallbacksUseTheLastCompletedOutcome() {
        HookStatus.Target point = active("menu_click", () -> {}); HookStatus.check();
        Throwable failure = new IllegalStateException();
        HookStatus.error(point, failure);
        HookStatus.completed(point, null);
        assertEquals("回调正常", HookStatus.entry("menu_click").state);
        HookStatus.completed(point, failure);
        assertEquals("回调异常", HookStatus.entry("menu_click").state);
    }
    @Test public void plusNeedsUrlAndOneButtonButChecksEveryButton() {
        String id = "plus_homepage";
        HookStatus.Target url = active(id, () -> {});
        HookStatus.Target toolbar = HookStatus.target(id, "toolbar");
        HookStatus.Target strip = HookStatus.target(id, "strip");
        toolbar.alternative = strip.alternative = true;
        HookStatus.registered(toolbar, () -> {});
        HookStatus.completed(url, null);
        HookStatus.check();
        assertEquals(HookStatus.Health.PENDING, HookStatus.entry(id).health);
        HookStatus.completed(toolbar, null);
        assertEquals(HookStatus.Health.PENDING, HookStatus.entry(id).health);
        HookStatus.registered(strip, () -> {});
        HookStatus.check();
        assertEquals(HookStatus.Health.OK, HookStatus.entry(id).health);
        assertTrue(HookStatus.entry(id).details().contains("strip\n入口可用 · 待触发验证"));
        HookStatus.completed(strip, new IllegalStateException("callback"));
        assertEquals(HookStatus.Health.ERROR, HookStatus.entry(id).health);
        HookStatus.completed(strip, null);
        assertEquals(HookStatus.Health.OK, HookStatus.entry(id).health);
    }

    @Test public void everyOverloadNeedsItsOwnCallbackEvidence() {
        HookStatus.Target first = active("ui_intent", () -> {});
        HookStatus.Target second = HookStatus.target("ui_intent", "Host#event(int)");
        HookStatus.registered(second, () -> {});
        HookStatus.completed(first, null); HookStatus.check();
        assertEquals("入口可用 · 部分重载待验证", HookStatus.entry("ui_intent").state);
        assertTrue(HookStatus.entry("ui_intent").details().contains("Host#event(int)\n入口可用 · 待触发验证"));
        HookStatus.completed(second, null);
        assertEquals("回调正常", HookStatus.entry("ui_intent").state);
    }
    @Test public void rollbackAndFailureHaveDifferentStatesAndSnapshotsDoNotMutate() {
        active("document_dom", () -> {}); HookStatus.check();
        HookStatus.Entry snapshot = HookStatus.entry("document_dom");
        HookStatus.failed("document_page", new NoSuchMethodException("missing"));
        HookStatus.unavailable(HookStatus.Group.PAGE, new NoSuchMethodException(), true);
        assertEquals("已回滚", HookStatus.entry("document_dom").state);
        assertEquals("入口不可用", HookStatus.entry("document_page").state);
        assertEquals("入口可用 · 待触发验证", snapshot.state);
    }
    @Test public void finishedListenersAreNotRecheckedOrRevivedByLateInstallation() {
        int[] checks = {0};
        HookStatus.Target point = active("loader", () -> checks[0]++);
        HookStatus.removed("loader"); HookStatus.installed("loader");
        HookStatus.completed(point, null); HookStatus.check();
        assertEquals("已结束（初始化完成）", HookStatus.entry("loader").state);
        assertEquals(0, checks[0]);
        assertTrue(HookStatus.all().stream().anyMatch(entry -> entry.id.equals("settings_result_host")));
        assertEquals(HookStatus.all().size(), HookStatus.all().stream().map(entry -> entry.id).distinct().count());
    }
    @Test public void removingOneShotHookPreservesOnlyCurrentCallbackFailure() {
        String id = "startup_new_tab";
        HookStatus.Target point = active(id, () -> {});
        Exception failure = new IllegalStateException("boom");
        HookStatus.error(point, failure);
        HookStatus.completed(point, failure);
        HookStatus.removed(id);
        HookStatus.check();
        assertEquals(HookStatus.Health.ERROR, HookStatus.entry(id).health);
        assertEquals("回调异常", HookStatus.entry(id).state);
        assertEquals("存在异常 · 查看各入口状态", HookStatus.summary());
        assertTrue(HookStatus.entry(id).error.contains("IllegalStateException"));

        HookStatus.Target next = active(id, () -> {});
        HookStatus.completed(next, null);
        HookStatus.removed(id);
        assertEquals(HookStatus.Health.DONE, HookStatus.entry(id).health);
        assertEquals("当前无运行中的入口", HookStatus.summary());
    }
    @Test public void rolledBackOnlyMarksSpecifiedActiveHook() {
        active("document_dom", () -> {});
        active("startup_tab_load", () -> {});
        HookStatus.rolledBack("document_dom", new NoSuchMethodException("missing"));
        assertEquals("已回滚", HookStatus.entry("document_dom").state);
        assertEquals("待检查", HookStatus.entry("startup_tab_load").state);
        HookStatus.unavailable(HookStatus.Group.PAGE, new NoSuchMethodException("missing"), false);
        assertEquals("待检查", HookStatus.entry("startup_tab_load").state);
    }
    @Test public void replacedCallbacksAndChecksCannotModifyNewEntry() {
        HookStatus.Target old = active("menu_click", () -> {
            active("menu_click", () -> {});
            throw new IllegalStateException("stale check");
        });
        HookStatus.check();
        HookStatus.error(old, new IllegalStateException()); HookStatus.completed(old, null);
        assertEquals("待检查", HookStatus.entry("menu_click").state);
        assertEquals("", HookStatus.entry("menu_click").error);
        HookStatus.check();
        assertEquals("入口可用 · 待触发验证", HookStatus.entry("menu_click").state);
    }
    @Test public void runtimeReportIncludesLoadedModuleVersionAndLogicalHookId() {
        HookStatus.runtime("LSPosed", "2.2.1", 102, "0.3.29", 38, "com.android.chrome", 123);
        String report = HookStatus.runtime();
        assertTrue(report.contains("API 102")); assertTrue(report.contains("0.3.29 (38)"));
        assertTrue(report.contains("PID 123"));
        assertTrue(HookStatus.entry("menu_build").details().contains("Hook ID：menu_build"));
    }
    @Test public void retiredAndConsolidatedHooksAreAbsentAndSteadyFastPathRecovers() {
        java.util.Set<String> ids = HookStatus.all().stream().map(entry -> entry.id)
                .collect(java.util.stream.Collectors.toSet());
        for (String removed : new String[]{"document_element", "download_menu_scope",
                "settings_title_preferences", "settings_preferences"}) {
            assertFalse(ids.contains(removed));
        }
        HookStatus.Target point = active("document_navigation", () -> {});
        HookStatus.check();
        assertFalse(point.steady);
        HookStatus.completed(point, null);
        assertTrue(point.steady);
        HookStatus.completed(point, null);
        assertEquals("回调正常", HookStatus.entry("document_navigation").state);
        HookStatus.error(point, new IllegalStateException("boom"));
        assertFalse(point.steady);
        HookStatus.completed(point, new IllegalStateException("boom"));
        assertFalse(point.steady);
        assertEquals("回调异常", HookStatus.entry("document_navigation").state);
        HookStatus.completed(point, null);
        assertTrue(point.steady);
        assertEquals("回调正常", HookStatus.entry("document_navigation").state);
    }

    @Test public void healthClassificationAndPageGroupingAreConsistent() {
        HookStatus.Target okPoint = active("document_dom", () -> {});
        HookStatus.Target pendingPoint = active("menu_click", () -> {});
        HookStatus.Target errPoint = active("settings_main", () -> {});
        HookStatus.check();
        HookStatus.completed(okPoint, null);
        HookStatus.error(errPoint, new IllegalStateException("boom"));

        assertEquals(HookStatus.Health.OK, HookStatus.entry("document_dom").health);
        assertEquals(HookStatus.Health.PENDING, HookStatus.entry("menu_click").health);
        assertEquals(HookStatus.Health.ERROR, HookStatus.entry("settings_main").health);
        assertEquals(HookStatus.Health.DONE, HookStatus.entry("loader").health);

        assertEquals("core", HookStatusPage.bucket(HookStatus.entry("document_dom")));
        assertEquals("core", HookStatusPage.bucket(HookStatus.entry("startup_tab_load")));
        assertEquals("core", HookStatusPage.bucket(HookStatus.entry("startup_tab_restore")));
        assertEquals("chrome", HookStatusPage.bucket(HookStatus.entry("menu_click")));
        assertEquals("settings", HookStatusPage.bucket(HookStatus.entry("settings_main")));
        assertEquals("init", HookStatusPage.bucket(HookStatus.entry("loader")));
        assertEquals("init", HookStatusPage.bucket(HookStatus.entry("startup_view")));
        assertEquals("init", HookStatusPage.bucket(HookStatus.entry("startup_new_tab")));

        assertEquals(io.github.chromix.R.string.ok_label, HookStatusPage.badgeFor(HookStatus.Health.OK));
        assertEquals(io.github.chromix.R.string.pending_label_text, HookStatusPage.badgeFor(HookStatus.Health.PENDING));
        assertEquals(io.github.chromix.R.string.degraded, HookStatusPage.badgeFor(HookStatus.Health.DEGRADED));
        assertEquals(io.github.chromix.R.string.error, HookStatusPage.badgeFor(HookStatus.Health.ERROR));
        assertEquals(io.github.chromix.R.string.finished_label, HookStatusPage.badgeFor(HookStatus.Health.DONE));
        assertEquals(io.github.chromix.R.string.off, HookStatusPage.badgeFor(HookStatus.Health.OFF));
        assertNotNull(pendingPoint);
    }

    @Test public void nativeBridgeFallbackDegradesWithoutReportingError() {
        assertEquals(HookStatus.Health.OK, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.ACTIVE, NativeDevToolsBridge.DegradeReason.NONE));
        assertEquals(HookStatus.Health.PENDING, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.PREPARING, NativeDevToolsBridge.DegradeReason.NONE));
        assertEquals(HookStatus.Health.PENDING, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.UNINITIALIZED, NativeDevToolsBridge.DegradeReason.NONE));
        assertEquals(HookStatus.Health.PENDING, HookStatusPage.nativeBridgeHealth(
                null, NativeDevToolsBridge.DegradeReason.NONE));

        assertEquals(HookStatus.Health.DEGRADED, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.DEGRADED, NativeDevToolsBridge.DegradeReason.UNVERIFIED_BUILD));
        assertEquals(HookStatus.Health.DEGRADED, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.DEGRADED, NativeDevToolsBridge.DegradeReason.UNSUPPORTED_ABI));
        assertEquals(HookStatus.Health.DEGRADED, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.DEGRADED, NativeDevToolsBridge.DegradeReason.MISSING_ARM64_LIBRARY));

        assertEquals(HookStatus.Health.ERROR, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.DEGRADED, NativeDevToolsBridge.DegradeReason.FAILURE));
        assertEquals(HookStatus.Health.ERROR, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.DEGRADED, NativeDevToolsBridge.DegradeReason.NONE));
        assertEquals(HookStatus.Health.ERROR, HookStatusPage.nativeBridgeHealth(
                NativeDevToolsBridge.State.DEGRADED, null));

        assertEquals(HookStatus.Health.PENDING, HookStatusPage.overallHealth(16, 17, 1, 0));
        assertEquals(HookStatus.Health.DEGRADED, HookStatusPage.overallHealth(33, 0, 1, 0));
        assertEquals(HookStatus.Health.OK, HookStatusPage.overallHealth(33, 0, 0, 0));
        assertEquals(HookStatus.Health.ERROR, HookStatusPage.overallHealth(16, 17, 1, 1));
        assertEquals(HookStatus.Health.DONE, HookStatusPage.overallHealth(0, 0, 0, 0));
    }

    @Test public void everyDefinedHookMapsToExpectedPageBucket() {
        java.util.Map<String, String> expected = new java.util.LinkedHashMap<>();
        for (String id : java.util.List.of("attach", "loader", "startup_frame", "startup_first_draw",
                "webrtc_profile", "startup_view", "startup_new_tab")) {
            expected.put(id, "init");
        }
        for (String id : java.util.List.of("document_dom", "document_page", "document_navigation",
                "script_visibility", "script_port", "created_window", "created_window_resume",
                "startup_tab_load", "startup_tab_restore", "install_link")) {
            expected.put(id, "core");
        }
        for (String id : java.util.List.of("plus_homepage", "ntp_grid", "ntp_limit", "manual_ntp_shortcuts_only",
                "menu_build", "menu_click", "site_controls", "page_info",
                "omnibox_basic", "omnibox_publish", "omnibox_build", "omnibox_show",
                "omnibox_site_search_native", "omnibox_site_search_flag",
                "omnibox_engine_bar", "omnibox_engine_enter", "omnibox_site_search_add",
                "bottom_bar_activation", "bottom_bar_layout", "bottom_bar_nav_sync", "bottom_bar_top_hide",
                "bottom_address_content", "bottom_address_input", "bottom_address_inset", "bottom_address_ntp",
                "bottom_address_menu", "bottom_address_tabs", "bottom_address_animation", "bottom_address_swipe",
                "download_delegate")) {
            expected.put(id, "chrome");
        }
        for (String id : java.util.List.of("ui_intent",
                "settings_title_view", "settings_view", "settings_view_created",
                "settings_resume", "settings_pause", "settings_destroy",
                "settings_back_activity", "settings_back_host", "settings_main",
                "settings_result_activity", "settings_result_host")) {
            expected.put(id, "settings");
        }

        var entries = HookStatus.all();
        assertEquals(expected.size(), entries.size());
        for (HookStatus.Entry entry : entries) {
            assertEquals(entry.id, expected.get(entry.id), HookStatusPage.bucket(entry));
        }
    }

    @Test public void pageGroupUnavailableDoesNotAffectNtpOrStartupHooks() {
        var ntpIds = java.util.List.of("plus_homepage", "ntp_grid", "ntp_limit", "manual_ntp_shortcuts_only");
        var startupIds = java.util.List.of("startup_frame", "startup_first_draw", "startup_view", "startup_new_tab");
        for (String id : ntpIds) assertEquals(id, HookStatus.Group.NTP, HookStatus.entry(id).group);
        for (String id : startupIds) assertEquals(id, HookStatus.Group.STARTUP, HookStatus.entry(id).group);

        active("document_dom", () -> {});
        for (String id : ntpIds) active(id, () -> {});
        for (String id : startupIds) active(id, () -> {});

        HookStatus.unavailable(HookStatus.Group.PAGE, new NoSuchMethodException("missing"), false);
        for (String id : ntpIds) assertNotEquals(id, "不可用（前置失败）", HookStatus.entry(id).state);
        for (String id : startupIds) assertNotEquals(id, "不可用（前置失败）", HookStatus.entry(id).state);

        HookStatus.unavailable(HookStatus.Group.PAGE, new NoSuchMethodException("missing"), true);
        assertEquals("已回滚", HookStatus.entry("document_dom").state);
        for (String id : ntpIds) assertTrue(id, HookStatus.isInstalled(id));
        for (String id : startupIds) assertTrue(id, HookStatus.isInstalled(id));
    }
}
