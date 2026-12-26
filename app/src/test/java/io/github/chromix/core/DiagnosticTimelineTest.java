// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.core;

import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.chromix.core.ModuleLog.Source.*;
import static io.github.chromix.core.ModuleLog.Level.*;

public class DiagnosticTimelineTest {
    @Test public void onlyRecentMarksFromTheRightTabSurvive() {
        DiagnosticTimeline timeline = new DiagnosticTimeline();
        timeline.mark(0, 7, "EXPIRED", "");
        timeline.mark(10, 7, "VISIBLE", "managed=33");
        timeline.mark(11, 8, "UNRELATED", "");
        String details = timeline.context(30_000_000_001L, "AD-DOWN", 1, 7, 5, "", true);
        assertTrue(details.contains("event=VISIBLE managed=33"));
        assertFalse(details.contains("EXPIRED"));
        assertFalse(details.contains("UNRELATED"));
    }

    @Test public void outageAndRecoverySurviveRestartAndRespectClear() {
        ModuleLog log = new ModuleLog();
        long id = log.nextTrace();
        log.mark(7, "VISIBLE", "managed=33");
        log.trace(SCRIPT, DEBUG, "SM-TRY", id, 7, "retry", "", "");
        for (int i = 0; i < 2; i++)
            log.trace(SCRIPT, WARN, "SM-DOWN", id, 7, "down", "", "attempt=" + i);
        log.trace(SCRIPT, INFO, "SM-UP", id, 7, "up", "", "elapsedMs=330");
        ModuleLog copy = new ModuleLog();
        copy.restore(log.history());
        String report = copy.diagnosticReport(false, false);
        assertFalse(report.contains("SM-TRY"));
        assertTrue(report.contains("count=2"));
        assertTrue(report.contains("event=VISIBLE"));
        assertTrue(report.contains("code=SM-DOWN trace=" + id + " tab=7"));
        assertTrue(report.contains("code=SM-UP trace=" + id + " tab=7"));
        log.clear();
        log.trace(SCRIPT, WARN, "SM-DOWN", 0, 7, "down", "", "");
        assertFalse(log.diagnosticReport(false, false).contains("VISIBLE"));
    }

    @Test public void reportExcludesUntrustedTextEvenWithOptionalSummaries() {
        ModuleLog log = new ModuleLog();
        log.warn(MODULE, "secret", "secret", "secret\nAuthorization: secret");
        log.recording(true);
        log.begin(1, "https://secret.invalid/path", "secret", "secret", "secret");
        log.scriptOutput("secret", "https://secret.invalid", "secret");
        log.trace(SCRIPT, WARN, "GM-FAIL", 0, 7, "secret", "secret",
                "stage=queue cookie=secret url=https://secret.invalid token=secret Authorization=secret"
                        + " reason=secret managed=secret method=secret" + DiagnosticTimeline.command("CSS.setStyleSheetText")
                        + DiagnosticTimeline.command("secret"));
        String base = log.diagnosticReport(false, false);
        assertFalse(base.contains("# Network"));
        assertFalse(base.contains("# Script"));
        String extended = log.diagnosticReport(true, true);
        assertTrue(extended.contains("# Network rows=1"));
        assertTrue(extended.contains("# Script rows=1"));
        assertTrue(extended.contains("stage=queue"));
        assertTrue(extended.contains("method=CSS.setStyleSheetText"));
        assertFalse(extended.contains("secret"));
    }

    @Test public void debugChurnProtectsWarnings() {
        ModuleLog log = new ModuleLog();
        log.enabled(ModuleLog.Scope.MODULE, true);
        log.warn(MODULE, "warning", "", "");
        for (int i = 0; i < ModuleLog.LIMIT_EVENTS + 8; i++)
            log.diagnostic(MODULE, "debug", "", "");
        assertEquals(1, log.counts().warnings());
        assertTrue(log.diagnosticReport(false, false).contains("moduleEvicted=9"));
    }

    @Test public void documentTimeoutAllowlistFiltersUntrustedValues() {
        ModuleLog log = new ModuleLog();
        log.trace(ADBLOCK, WARN, "AD-ALLOW", 1, 7, "drop", "allow",
                "reason=document_timeout target=root wait=navigating network=false");
        log.trace(ADBLOCK, WARN, "AD-ALLOW", 2, 8, "drop", "allow",
                "reason=document_timeout target=child wait=tree network=true");
        log.trace(ADBLOCK, WARN, "AD-ALLOW", 3, 9, "drop", "allow",
                "reason=document_timeout target=secret wait=secret network=secret");
        String report = log.diagnosticReport(false, false);
        assertTrue(report.contains("target=root wait=navigating network=false"));
        assertTrue(report.contains("target=child wait=tree network=true"));
        assertFalse(report.contains("secret"));
    }
}
