package io.github.chromix.script;

import io.github.chromix.core.BackupArchive;
import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.Test;
import static io.github.chromix.core.BackupArchive.Part.CHROME;
import static org.junit.Assert.*;

public final class NtpShortcutsBackupTest {
    @Test public void oldShortcutLimitDoesNotAffectGridSwitch() throws Exception {
        var data = new JSONObject().put("disableWebRtc", false).put("ntpShortcutLimit", 8);
        assertFalse(ChromeBackup.parse(data).flags().containsKey(ChromeFlag.NTP_GRID));
        data.put("ntpGrid", true);
        assertEquals(Boolean.TRUE, ChromeBackup.parse(data).flags().get(ChromeFlag.NTP_GRID));
    }

    private Boolean read(Object value) throws Exception {
        var data = new JSONObject().put("disableWebRtc", false).put("manualNtpShortcutsOnly", value);
        var section = new JSONObject().put("format", "chrome-enhancements-section")
                .put("version", 1).put("section", CHROME.key).put("data", data);
        byte[] zip = BackupArchive.write(Map.of(CHROME, section.toString()));
        return ScriptBackupReader.read(new ByteArrayInputStream(zip), Set.of(CHROME)).chrome.flags().get(ChromeFlag.MANUAL_NTP_SHORTCUTS_ONLY);
    }

    @Test public void distinguishesDisabledFromMissingAndRejectsMalformedValues() throws Exception {
        assertNull(read(null));
        assertEquals(Boolean.TRUE, read(true));
        assertEquals(Boolean.FALSE, read(false));
        assertThrows(IllegalArgumentException.class, () -> read("false"));
        assertThrows(IllegalArgumentException.class, () -> read(JSONObject.NULL));
        assertThrows(IllegalArgumentException.class, () -> read(1));
    }
}
