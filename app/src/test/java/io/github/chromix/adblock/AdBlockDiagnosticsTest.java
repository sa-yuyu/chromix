// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.ModuleLog;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockDiagnosticsTest {
    @Test public void verboseRetryDetailsAreIndependentOfRequestRecording() {
        ModuleLog log = new ModuleLog();
        AdBlockDiagnostics d = new AdBlockDiagnostics(log, 773);
        log.enabled(ModuleLog.Scope.NETWORK, true);
        d.failed("cause=unavailable", 100, 500, true);
        assertTrue(log.isEmpty());
        log.enabled(ModuleLog.Scope.NETWORK, false);
        log.enabled(ModuleLog.Scope.MODULE, true);
        d.failed("cause=unavailable", 600, 500, true);
        log.enabled(ModuleLog.Scope.MODULE, false);
        d.failed("cause=unavailable", 1100, 500, true);
        var rows = log.recent(ModuleLog.Source.ADBLOCK);
        assertEquals(1, rows.size());
        assertEquals(ModuleLog.Level.DEBUG, rows.get(0).level());
        assertTrue(rows.get(0).context().contains("retryMs=500"));
    }

    @Test public void quietAttemptsDoNotCreateOutagesAndRecoveryUsesActualAttempts() {
        ModuleLog log = new ModuleLog();
        AdBlockDiagnostics d = new AdBlockDiagnostics(log, 765);
        d.failed("cause=unavailable", 100, 500, true);
        d.connecting();
        d.ready(800);
        assertTrue(log.isEmpty());
        d.failed("cause=unavailable", 2000, 500, false);
        for (int i = 1; i <= 4; i++) {
            d.connecting();
            d.failed("cause=unavailable", 2000 + 500L * i, 500, false);
        }
        d.connecting();
        d.ready(4700);
        d.ready(5000);
        var rows = log.recent(ModuleLog.Source.ADBLOCK);
        assertEquals(2, rows.size());
        assertEquals(ModuleLog.Level.WARN, rows.get(1).level());
        assertEquals(ModuleLog.Level.INFO, rows.get(0).level());
        assertEquals(5, rows.get(1).count());
        String restored = rows.get(0).context();
        assertTrue(restored, restored.contains("tab=765"));
        assertTrue(restored, restored.contains("attempts=5"));
        assertTrue(restored, restored.contains("durationMs=2700"));
        assertEquals(trace(rows.get(1)), trace(rows.get(0)));
    }

    @Test public void closingTheTabDoesNotLogRecovery() {
        ModuleLog log = new ModuleLog();
        AdBlockDiagnostics d = new AdBlockDiagnostics(log, 777);
        d.failed("cause=unavailable", 0, 300, false);
        d.connecting();
        d.end(AdBlockDiagnostics.End.DESTROYED, 999);
        d.end(AdBlockDiagnostics.End.DISABLED, 1000);
        d.ready(1000);
        var rows = log.recent(ModuleLog.Source.ADBLOCK);
        assertEquals(2, rows.size());
        assertTrue(rows.get(0).context().contains("code=AD-END"));
        assertTrue(rows.get(0).context().contains("reason=DESTROYED"));
        assertEquals(trace(rows.get(1)), trace(rows.get(0)));
        assertFalse(log.diagnosticReport(false, false).contains("AD-RECOVERED"));
    }

    @Test public void registrationFailureKeepsKnownTabAndNeverCopiesExceptionText() {
        ModuleLog log = new ModuleLog();
        var registrations = new AdBlockDiagnostics.Registrations();
        for (int id : new int[]{0, 773, 773})
            registrations.failed(log, id, AdBlockDiagnostics.Registration.LOOKUP,
                    new IllegalStateException("private path"), "engine=ready managed=3");
        var rows = log.recent(ModuleLog.Source.ADBLOCK);
        assertEquals(2, rows.size());
        assertTrue(rows.get(0).context().contains("tab=773"));
        assertTrue(rows.get(1).context().contains("tab=-1"));
        for (var row : rows) {
            assertTrue(row.context().contains("stage=LOOKUP"));
            assertTrue(row.context().contains("error=IllegalStateException"));
            assertTrue(row.context().contains("location="));
            assertTrue(row.context().contains("engine=ready managed=3"));
        }
        assertEquals(2, rows.get(0).count());
        registrations.registered(log, 773);
        assertEquals(trace(rows.get(0)), trace(log.recent(ModuleLog.Source.ADBLOCK).get(0)));
        assertFalse(log.diagnosticReport(false, false).contains("private"));
    }

    @Test public void concurrentOutagesAndLaterFailuresHaveSeparateTraces() {
        ModuleLog log = new ModuleLog();
        var a = new AdBlockDiagnostics(log, 71);
        var b = new AdBlockDiagnostics(log, 72);
        a.connecting();
        b.connecting();
        a.failed("stage=fetch", 0, 500, false);
        b.failed("cause=eof", 0, 500, false);
        a.hidden();
        a.hidden();
        a.connecting();
        a.ready(1000);
        a.failed("cause=eof", 2000, 1500, false);
        var rows = log.recent(ModuleLog.Source.ADBLOCK);
        assertEquals(5, rows.size());
        assertEquals(trace(rows.get(4)), trace(rows.get(1)));
        assertEquals(trace(rows.get(2)), trace(rows.get(1)));
        assertNotEquals(trace(rows.get(3)), trace(rows.get(1)));
        assertNotEquals(trace(rows.get(0)), trace(rows.get(1)));
        assertTrue(rows.get(1).context().contains("generation=2"));
        assertTrue(rows.get(2).context().contains("reason=hidden"));
        assertFalse(rows.get(3).context().contains("stage=fetch"));
    }

    @Test public void failOpenKeepsSessionBoundariesAndSkipsPrivateSessions() {
        ModuleLog log = new ModuleLog();
        var s = new AdBlockSession(22, () -> null, () -> null, log, null, null, null);
        try {
            s.failOpen("queue_full");
            assertTrue(log.isEmpty());
            s.generation = 9;
            s.failOpen("match-timeout");
            s.failOpen("match-timeout");
            var rows = log.recent(ModuleLog.Source.ADBLOCK);
            assertEquals(1, rows.size());
            assertEquals(2, rows.get(0).count());
            assertTrue(rows.get(0).context().contains("generation=9 reason=match-timeout"));
        } finally {
            s.loop.shutdownNow();
        }
    }

    @Test public void writeDisconnectTriggersClosingTabRecheckUnlikeLocalClose() throws Exception {
        ModuleLog log = new ModuleLog();
        var s = new AdBlockSession(23, () -> null, () -> null, log, null, null, null);
        try (var failing = io.github.chromix.core.RecordingCdp.failingWrite();
             var local = new io.github.chromix.core.RecordingCdp().client) {
            s.cdp = failing;
            assertFalse(s.mayBeClosingTab());
            failing.commandAsync("", "CSS.setStyleSheetText", new org.json.JSONObject(), 2000, false)
                    .handle((v, e) -> e).get(2, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(failing.closeFields().startsWith("cause=write"));
            assertTrue(s.mayBeClosingTab());

            s.cdp = local;
            local.close();
            assertEquals("cause=local_close", local.closeFields());
            assertFalse(s.mayBeClosingTab());
        } finally {
            s.loop.shutdownNow();
        }
    }

    private static long trace(ModuleLog.Entry entry) {
        long id = Long.parseLong(entry.context().split(" trace=")[1].split(" ")[0]);
        assertTrue(id > 0);
        return id;
    }
}
