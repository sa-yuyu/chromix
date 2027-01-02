package io.github.chromix.script;

import org.json.JSONObject;
import org.junit.Test;
import static io.github.chromix.script.ChromeFlag.*;
import static org.junit.Assert.*;

public final class ChromeBackupTest {
    @Test public void qrScannerIsOptInAndOlderBackupsLeaveItUntouched() throws Exception {
        assertFalse(QR_SCAN.defaultValue);
        JSONObject data = new JSONObject().put("disableWebRtc", false);
        assertFalse(ChromeBackup.parse(data).flags().containsKey(QR_SCAN));
        assertEquals(Boolean.TRUE, ChromeBackup.parse(data.put("qrScan", true)).flags().get(QR_SCAN));
        assertEquals(Boolean.FALSE, ChromeBackup.parse(data.put("qrScan", false)).flags().get(QR_SCAN));
    }

    @Test public void nativeMenuAndSiteShortcutsCanBothStayOff() throws Exception {
        for (boolean menu : new boolean[]{false, true}) {
            for (boolean site : new boolean[]{false, true}) {
                var flags = ChromeBackup.parse(new JSONObject().put("disableWebRtc", false)
                        .put("appMenuEntry", menu).put("pageInfoEntry", site)).flags();
                assertEquals(Boolean.valueOf(menu), flags.get(APP_MENU_ENTRY));
                assertEquals(Boolean.valueOf(site), flags.get(PAGE_INFO_ENTRY));
            }
        }
    }

    @Test public void hidingSiteRowsIsOptInAndIndependentOfShortcuts() throws Exception {
        assertFalse(HIDE_SITE_ABOUT.defaultValue);
        assertFalse(HIDE_SITE_HISTORY.defaultValue);
        JSONObject data = new JSONObject().put("disableWebRtc", false).put("pageInfoEntry", false);
        assertFalse(ChromeBackup.parse(data).flags().containsKey(HIDE_SITE_ABOUT));
        assertFalse(ChromeBackup.parse(data).flags().containsKey(HIDE_SITE_HISTORY));
        var flags = ChromeBackup.parse(data.put("hideSiteAbout", true).put("hideSiteHistory", false)).flags();
        assertTrue(flags.get(HIDE_SITE_ABOUT));
        assertFalse(flags.get(HIDE_SITE_HISTORY));
        assertFalse(flags.get(PAGE_INFO_ENTRY));
    }

    @Test public void legacySelectionOnlySuppliesAbsentSwitch() throws Exception {
        JSONObject data = new JSONObject().put("disableWebRtc", true);
        assertEquals(1, ChromeBackup.parse(data).flags().size());
        data.put("externalDownloader", "org.example.app");
        assertTrue(ChromeBackup.parse(data).flags().get(DOWNLOADER_ENABLED));
        data.put("externalDownloaderEnabled", false);
        assertFalse(ChromeBackup.parse(data).flags().get(DOWNLOADER_ENABLED));
        data.remove("externalDownloaderEnabled");
        data.put("externalDownloader", "");
        assertFalse(ChromeBackup.parse(data).flags().get(DOWNLOADER_ENABLED));
        assertThrows(IllegalArgumentException.class, () -> ChromeBackup.parse(data.put("externalDownloader", 1)));
    }

    @Test public void everySwitchRequiresBooleanAndMissingIsDistinctFromFalse() throws Exception {
        assertThrows(org.json.JSONException.class, () -> ChromeBackup.parse(new JSONObject()));
        for (ChromeFlag flag : values()) {
            JSONObject data = new JSONObject().put("disableWebRtc", false);
            if (flag != DISABLE_WEB_RTC) assertNull(ChromeBackup.parse(data).flags().get(flag));
            assertFalse(ChromeBackup.parse(data.put(flag.field, false)).flags().get(flag));
            assertThrows(IllegalArgumentException.class, () -> ChromeBackup.parse(data.put(flag.field, "true")));
            assertThrows(IllegalArgumentException.class, () -> ChromeBackup.parse(data.put(flag.field, JSONObject.NULL)));
        }
    }
}
