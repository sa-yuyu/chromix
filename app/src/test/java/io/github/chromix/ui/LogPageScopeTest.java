// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ModuleLog.Scope;
import io.github.chromix.ui.LogPageScope.Chip;
import org.junit.Test;

import static org.junit.Assert.*;

public class LogPageScopeTest {
    @Test public void scriptDetailLimitsSearchExportAndClearEvenWithRestoredPickerState() {
        ModuleLog log = new ModuleLog();
        log.scriptOutput("one", "same name", "", "matching first");
        log.scriptOutput("two", "same name", "", "matching second");
        log.scriptError("one", "same name", "TypeError", 1);
        log.event(ModuleLog.Source.SCRIPT, "engine", "module event");
        LogPageScope page = new LogPageScope(Scope.SCRIPT, "one");
        ModuleLog.Filter filtered = page.filter(Chip.OUTPUT, "two", ModuleLog.Source.ADBLOCK, "XHR", "MATCHING");
        assertEquals(1, log.count(filtered));
        assertEquals("matching first", log.query(filtered, 0, 100).get(0).scriptText());
        assertEquals(2, log.count(page.all()));
        String output = log.exportLog("", null, page.all());
        assertTrue(output.contains("matching first"));
        assertFalse(output.contains("matching second"));
        assertFalse(output.contains("module event"));
        log.clear(page.all());
        assertEquals(0, log.count(page.all()));
        assertEquals(1, log.count(new LogPageScope(Scope.SCRIPT, "two").all()));
        assertEquals(1, log.count(new LogPageScope(Scope.MODULE, "").all()));
    }

    @Test public void networkCombinesStatusTypeAndSourceWithoutRestrictingWholePageActions() {
        ModuleLog log = new ModuleLog();
        log.enabled(Scope.NETWORK, true);
        for (String type : new String[]{"Script", "Image"}) {
            long request = log.begin(7, "https://ads.example.org/a", "", "", type);
            log.complete(request, ModuleLog.RequestStatus.BLOCKED, "rule", "", ModuleLog.Level.INFO);
        }
        log.networkResult("xhr", 404, "");
        LogPageScope page = new LogPageScope(Scope.NETWORK, "");
        ModuleLog.Filter filtered = page.filter(Chip.BLOCKED, "", ModuleLog.Source.ADBLOCK, "Image", "example.org");
        assertEquals(1, log.count(filtered));
        assertEquals("Image", log.query(filtered, 0, 1).get(0).resourceType());
        assertEquals(1, log.count(page.filter(Chip.FAILED, "", ModuleLog.Source.SCRIPT, "XHR", "")));
        assertEquals(3, log.count(page.all()));
        assertEquals(page.all(), page.filter(Chip.ALL, "", null, "", "  "));
        log.clear(page.all());
        assertTrue(log.enabled(Scope.NETWORK));
        assertEquals(0, log.count(page.all()));
    }

    @Test public void scriptPickerLimitsResultsButKeepsAllScriptsAccessibleForExport() {
        LogPageScope page = new LogPageScope(Scope.SCRIPT, "");
        ModuleLog log = new ModuleLog();
        log.scriptOutput("one", "same name", "", "first");
        log.scriptOutput("two", "same name", "", "second");
        assertEquals(2, log.count(page.all()));
        assertEquals("second", log.query(page.filter(Chip.ALL, "two", null, "", ""), 0, 1)
                .get(0).scriptText());
    }
}
