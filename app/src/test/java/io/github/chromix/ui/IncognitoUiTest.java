package io.github.chromix.ui;

import io.github.chromix.R;
import java.util.Map;
import java.util.function.IntFunction;
import org.junit.Test;
import static org.junit.Assert.*;

public class IncognitoUiTest {
    private static final IntFunction<String> EN = res -> Map.ofEntries(
            Map.entry(R.string.adblock, "Ad blocking"),
            Map.entry(R.string.userscripts, "Userscripts"),
            Map.entry(R.string.external_downloader, "External downloader"),
            Map.entry(R.string.incognito_master_on_none, "No features selected"),
            Map.entry(R.string.script_list_separator, ", "),
            Map.entry(R.string.backup_security_note, "For security, restore clears %1$s. Grant them again after restoring if needed."),
            Map.entry(R.string.backup_security_httponly, "HttpOnly cookie grants (%1$d)"),
            Map.entry(R.string.backup_security_incognito, "incognito mode grants (%1$d)"),
            Map.entry(R.string.backup_security_trusted, "trusted subscription flags (%1$d)")
    ).get(res);

    private static final IntFunction<String> ZH = res -> Map.ofEntries(
            Map.entry(R.string.adblock, "广告拦截"),
            Map.entry(R.string.userscripts, "用户脚本"),
            Map.entry(R.string.external_downloader, "外部下载器"),
            Map.entry(R.string.incognito_master_on_none, "尚未选择功能"),
            Map.entry(R.string.script_list_separator, "、"),
            Map.entry(R.string.backup_security_note, "为保障安全，恢复时将移除 %1$s。如有需要，请在恢复后重新授权。"),
            Map.entry(R.string.backup_security_httponly, "HttpOnly Cookie 授权（%1$d 项）"),
            Map.entry(R.string.backup_security_incognito, "无痕模式授权（%1$d 项）"),
            Map.entry(R.string.backup_security_trusted, "订阅信任标记（%1$d 项）")
    ).get(res);

    @Test public void incognitoSummaryWhenMasterOffIgnoresSubFlags() {
        assertEquals("", NativeScriptUi.incognitoSummary(EN, false, true, true, true));
        assertEquals("", NativeScriptUi.incognitoSummary(ZH, false, true, false, false));
    }

    @Test public void incognitoSummaryWhenMasterOnWithNoSubFlags() {
        assertEquals("No features selected",
                NativeScriptUi.incognitoSummary(EN, true, false, false, false));
        assertEquals("尚未选择功能",
                NativeScriptUi.incognitoSummary(ZH, true, false, false, false));
    }

    @Test public void incognitoSummaryListsEnabledFeaturesInOrder() {
        assertEquals("Ad blocking",
                NativeScriptUi.incognitoSummary(EN, true, true, false, false));
        assertEquals("Ad blocking, Userscripts",
                NativeScriptUi.incognitoSummary(EN, true, true, true, false));
        assertEquals("Userscripts, External downloader",
                NativeScriptUi.incognitoSummary(EN, true, false, true, true));
        assertEquals("Ad blocking, Userscripts, External downloader",
                NativeScriptUi.incognitoSummary(EN, true, true, true, true));
        assertEquals("广告拦截、用户脚本",
                NativeScriptUi.incognitoSummary(ZH, true, true, true, false));
        assertEquals("广告拦截、用户脚本、外部下载器",
                NativeScriptUi.incognitoSummary(ZH, true, true, true, true));
    }

    @Test public void incognitoSettingsRouteHasTitleResource() {
        assertEquals(R.string.incognito_settings,
                ChromeSettingsPages.titleResource("incognito_settings", false));
    }

    @Test public void backupSecurityNoteIncludesOnlyStrippedCategories() {
        assertEquals("", BackupPage.securityNote(EN, 0, 0, 0));
        assertEquals("For security, restore clears incognito mode grants (2). Grant them again after restoring if needed.",
                BackupPage.securityNote(EN, 0, 2, 0));
        assertEquals("为保障安全，恢复时将移除 HttpOnly Cookie 授权（1 项）、无痕模式授权（3 项）、订阅信任标记（2 项）。如有需要，请在恢复后重新授权。",
                BackupPage.securityNote(ZH, 1, 3, 2));
    }
}
