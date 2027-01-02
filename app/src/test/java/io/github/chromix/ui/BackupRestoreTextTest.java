package io.github.chromix.ui;

import static io.github.chromix.core.BackupArchive.Part.*;
import static io.github.chromix.script.ScriptStore.RestoreMode.*;
import static org.junit.Assert.assertEquals;

import io.github.chromix.R;
import io.github.chromix.core.BackupArchive;
import java.util.EnumSet;
import java.util.function.IntFunction;
import org.junit.Test;

public class BackupRestoreTextTest {
    private static final IntFunction<String> LABEL = id -> {
        if (id == R.string.merged_summary) return "Merged %1$s.";
        if (id == R.string.restored_summary) return "Restored %1$s.";
        return String.valueOf(id);
    };

    @Test public void previewOnlyDescribesSelectedSections() {
        var selected = EnumSet.noneOf(BackupArchive.Part.class);
        assertEquals("", BackupPage.restoreHint(LABEL, selected, REPLACE));
        selected.add(SEARCH_ENGINES);
        assertEquals(String.valueOf(R.string.restore_engines_hint), BackupPage.restoreHint(LABEL, selected, REPLACE));
        selected.add(CHROME);
        String common = R.string.restore_chrome_hint + "\n" + R.string.restore_engines_hint;
        assertEquals(common, BackupPage.restoreHint(LABEL, selected, MERGE));
        assertEquals(common, BackupPage.restoreHint(LABEL, selected, REPLACE));
        selected.add(USERSCRIPTS);
        selected.add(ADBLOCK);
        assertEquals(R.string.restore_merge_hint + "\n" + common, BackupPage.restoreHint(LABEL, selected, MERGE));
        assertEquals(R.string.restore_replace_hint + "\n" + common, BackupPage.restoreHint(LABEL, selected, REPLACE));
    }

    @Test public void completionDistinguishesPageReloadAndBrowserRestart() {
        assertEquals("", BackupPage.restoreResult(LABEL, EnumSet.of(SEARCH_ENGINES), MERGE, ""));
        assertEquals("Restored Chrome. " + R.string.restore_restart,
                BackupPage.restoreResult(LABEL, EnumSet.of(CHROME), MERGE, "Chrome"));
        assertEquals("Merged scripts. " + R.string.restore_reload,
                BackupPage.restoreResult(LABEL, EnumSet.of(USERSCRIPTS), MERGE, "scripts"));
        assertEquals("Restored rules. " + R.string.restore_reload,
                BackupPage.restoreResult(LABEL, EnumSet.of(ADBLOCK), REPLACE, "rules"));
        assertEquals("Restored data. " + R.string.restore_reload_and_restart,
                BackupPage.restoreResult(LABEL, EnumSet.allOf(BackupArchive.Part.class), REPLACE, "data"));
    }
}
