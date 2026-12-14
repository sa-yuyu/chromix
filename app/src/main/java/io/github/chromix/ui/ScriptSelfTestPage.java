package io.github.chromix.ui;

import android.app.Activity;
import io.github.chromix.BuildConfig;
import io.github.chromix.R;
import io.github.chromix.core.DiagnosticMessages;
import io.github.chromix.script.ScriptSelfTest;
import io.github.chromix.selftest.SelfTestResult;
import java.util.Map;
import static io.github.chromix.ui.ModuleStrings.string;

final class ScriptSelfTestPage {
    private ScriptSelfTestPage() {}

    static void build(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs, ScriptSelfTest selfTest) {
        Activity activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        if (!BuildConfig.DEBUG) {
            prefs.row(prefs.screen, strings.getString(R.string.test_debug_only), strings.getString(R.string.test_release), null);
            return;
        }
        Object status = prefs.row(prefs.screen, string(activity, R.string.test_status), selfTest.summary(ModuleStrings.forHost(activity)), null);
        Object heavy = prefs.toggle(prefs.screen, string(activity, R.string.include_large_data_tests),
                string(activity, R.string.adds_a_32_mib_download_and_large_storage),
                selfTest::includeHeavy, selfTest::includeHeavy);
        Object savePicker = prefs.toggle(prefs.screen, string(activity, R.string.test_save_location_picker),
                string(activity, R.string.save_a_file_and_then_cancel_when_prompted),
                selfTest::includeSavePicker, selfTest::includeSavePicker);
        Object system = prefs.toggle(prefs.screen, string(activity, R.string.include_system_interactions),
                string(activity, R.string.temporarily_changes_and_restores_the_clipboard_allow_chrome),
                selfTest::includeSystem, selfTest::includeSystem);
        prefs.row(prefs.screen, string(activity, R.string.run_all_tests), string(activity, R.string.opens_a_dedicated_tab_keep_it_in_the),
                () -> {
                    if (ui.adblock.selfTest.busy()) throw new IllegalStateException(string(activity, R.string.wait_for_ad_blocking_tests_to_finish));
                    selfTest.start(activity);
                });
        prefs.row(prefs.screen, string(activity, R.string.run_a_group), string(activity, R.string.test_injection_cross_origin_frames_storage_and_networking), () -> {
            if (ui.adblock.selfTest.busy()) throw new IllegalStateException(string(activity, R.string.wait_for_ad_blocking_tests_to_finish));
            ScriptSelfTest.Group[] groups = ScriptSelfTest.Group.values();
            String[] labels = new String[groups.length];
            for (int i = 0; i < groups.length; i++) labels[i] = string(activity, groups[i].title);
            ui.showGroupPicker(activity, string(activity, R.string.choose_a_userscript_test_group), labels, idx -> selfTest.start(activity, groups[idx]));
        });
        prefs.row(prefs.screen, string(activity, R.string.retry_failed_tests), string(activity, R.string.run_the_groups_with_failed_tests_and_keep), () -> {
            if (ui.adblock.selfTest.busy()) throw new IllegalStateException(string(activity, R.string.wait_for_ad_blocking_tests_to_finish));
            if (!selfTest.retryFailed(activity)) ui.toast(activity, string(activity, R.string.no_failed_tests));
        });
        prefs.row(prefs.screen, string(activity, R.string.stop_tests), string(activity, R.string.keep_completed_results), selfTest::cancel);
        prefs.row(prefs.screen, string(activity, R.string.copy_full_report), string(activity, R.string.module_and_chrome_versions_native_bridge_timings_and), () -> {
            ui.copySelfTestReport(activity, string(activity, R.string.userscript_tests), selfTest.report(ModuleStrings.forHost(activity), false));
        });
        prefs.row(prefs.screen, string(activity, R.string.copy_failures_and_diagnostics), string(activity, R.string.environment_summary_failed_tests_and_js_exception_snapshots), () -> {
            ui.copySelfTestReport(activity, string(activity, R.string.userscript_diagnostics), selfTest.report(ModuleStrings.forHost(activity), true));
        });
        Object category = prefs.category(string(activity, R.string.test_results));
        Object failedSummary = prefs.row(category, string(activity, R.string.failed_tests), string(activity, R.string.no_failures), null);
        Map<String, Object> rows = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : ScriptSelfTest.CASES.entrySet()) {
            rows.put(entry.getKey(), prefs.row(category, string(activity, ScriptSelfTest.CASE_TITLES.get(entry.getKey())), "", null));
        }
        prefs.row(prefs.screen, string(activity, R.string.about_these_tests), string(activity, R.string.tests_use_temporary_data_test_scripts_are_excluded)
                + string(activity, R.string.results_last_until_the_next_run_or_chrome), null);
        page.refresh = () -> {
            if (!ui.alive(activity)) return;
            prefs.summary(status, selfTest.summary(ModuleStrings.forHost(activity)));
            prefs.checked(heavy, selfTest.includeHeavy());
            prefs.checked(savePicker, selfTest.includeSavePicker());
            prefs.checked(system, selfTest.includeSystem());
            java.util.List<String> failedNames = new java.util.ArrayList<>();
            for (Map.Entry<String, Object> entry : rows.entrySet()) {
                SelfTestResult result = selfTest.result(entry.getKey());
                if ("failed".equals(result.status)) failedNames.add(string(activity, ScriptSelfTest.CASE_TITLES.get(entry.getKey())));
                prefs.summary(entry.getValue(), result.labelWithDuration(ModuleStrings.forHost(activity)) + (result.detail.isEmpty() ? "" : " · " + DiagnosticMessages.display(ModuleStrings.forHost(activity), result.detail)));
            }
            prefs.summary(failedSummary, failedNames.isEmpty() ? string(activity, R.string.no_failures)
                    : string(activity, R.string.total) + failedNames.size() + string(activity, R.string.failed) + String.join("、", failedNames));
        };
        selfTest.observe(page.refresh); page.refresh.run();
    }
}
