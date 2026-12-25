// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.core.ModuleLog;
import java.net.SocketTimeoutException;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptTraceTest {
    private final ModuleLog log = new ModuleLog();
    private final ScriptTrace regular = ScriptTrace.create(log, 7, false);

    private String report() { return log.diagnosticReport(false, false); }

    @Test public void closingIsQuietUnlessTheTabNeedsRecovery() {
        regular.disconnected("cause=target_closed");
        regular.finish(true);
        regular.needsReconnect();
        var dismissed = ScriptTrace.create(log, 6, false);
        dismissed.disconnected("cause=renderer_gone");
        dismissed.finish(true);
        dismissed.needsReconnect();
        assertTrue(log.isEmpty());
        var surviving = ScriptTrace.create(log, 8, false);
        surviving.lifecycle(ScriptTrace.Lifecycle.COMMIT);
        surviving.disconnected("cause=target_closed");
        surviving.needsReconnect();
        surviving.needsReconnect();
        surviving.retry();
        surviving.observe(1, 1);
        surviving.ready();
        assertTrue(report().contains("event=SM-COMMIT"));
        assertTrue(report().contains("code=SM-DISCONNECTED trace=1 tab=8"));
        assertTrue(report().contains("cause=target_closed"));
        assertTrue(report().contains("code=SM-READY trace=1 tab=8"));
        var recycled = ScriptTrace.create(log, 10, false);
        recycled.disconnected("cause=renderer_gone");
        recycled.needsReconnect();
        recycled.observe(1, 1);
        recycled.ready();
        assertTrue(report().contains("code=SM-DISCONNECTED trace=2 tab=10"));
        assertTrue(report().contains("cause=renderer_gone"));
        assertTrue(report().contains("code=SM-READY trace=2 tab=10"));
        assertEquals(5, log.recent(null).size());
    }

    @Test public void networkEvidenceSurvivesReportFiltering() {
        var transfer = new ScriptTrace.Transfer(regular, false);
        transfer.worker();
        transfer.transfer();
        transfer.timing.enter(ScriptNetwork.Timing.Phase.acquire);
        transfer.timing.acquired(true);
        transfer.timing.enter(ScriptNetwork.Timing.Phase.waitHeaders);
        var timeout = new SocketTimeoutException("private");
        timeout.initCause(new java.io.InterruptedIOException("private"));
        transfer.failure(true, timeout);
        String result = report();
        assertTrue(result, result.contains("phase=waitHeaders calls=1 connects=0 reused=true"));
        assertTrue(result.contains("inner=InterruptedIOException"));
        assertTrue(result.contains("waitHeadersMs="));
        assertFalse(result.contains("private"));
    }

    @Test public void privateOrUnknownOwnersCannotStartDiagnostics() throws Exception {
        assertNull(ScriptTrace.create(log, 7, true));
        assertNull(ScriptTrace.create(log, 7, null));
        assertNull(ScriptTrace.create(log, -1, false));
        var instance = new ScriptEngine.Instance(null, null, "", true);
        assertNull(instance.trace());
        log.enabled(ModuleLog.Scope.MODULE, true);
        var diagnostics = new ScriptDiagnostics(null, log);
        diagnostics.record(instance, new JSONObject());
        for (int i = 0; i < 4; i++) ScriptDiagnostics.missed(instance);
        assertEquals("等待页面恢复响应", instance.failure);
        ScriptDiagnostics.acknowledged(instance, new JSONObject());
        assertNull(instance.failure);
        diagnostics.instanceError(instance, "private");
        instance.transfers.begin("1", instance.trace(), false);
        instance.transfers.reply("1", new SocketTimeoutException("private"), true);
        instance.transfers.cancelAll("stopped");
        assertTrue(log.isEmpty());
    }

    @Test public void hiddenConnectionDefersOnceAndRecoversAcrossGenerations() {
        regular.observe(3, 32);
        regular.visibility(true);
        regular.ready();
        assertTrue(log.isEmpty());
        regular.lost(null);
        regular.skip("hidden_limit");
        regular.skip("hidden_limit");
        regular.visibility(false);
        regular.retry();
        regular.observe(4, 32);
        regular.ready();
        regular.ready();
        String report = report();
        assertTrue(report.contains("code=SM-DISCONNECTED"));
        assertTrue(report.contains("cause=unknown"));
        assertTrue(report.contains("event=SM-VISIBILITY"));
        assertTrue(report.contains("reason=hidden_limit"));
        assertTrue(report.contains("code=SM-READY"));
        assertTrue(report.contains("generation=4 managed=32 visibility=visible"));
        assertFalse(report.contains("private"));
        assertEquals(5, log.recent(null).size());
        for (var row : log.recent(null)) {
            assertEquals(1, row.count());
            assertTrue(row.context().contains("trace=1 tab=7 "));
        }
        regular.lost(null);
        regular.finish(true);
        regular.ready();
        assertTrue(report().contains("code=SM-END trace=2 tab=7"));
        assertFalse(report().contains("code=SM-READY trace=2"));
    }

    @Test public void retriesFoldWithinAnIncidentAndKeepTabsSeparate() {
        var other = ScriptTrace.create(log, 9, false);
        regular.failed("connect", 1, 300, "error=unknown");
        regular.failed("connect", 2, 1500, "error=unknown");
        other.failed("register", 1, 300, "error=unknown");
        other.finish(false);
        other.ready();
        assertEquals(3, log.recent(null).size());
        assertTrue(report().contains("attempts=2 delayMs=1500"));
        assertTrue(report().contains("code=SM-FAILED trace=1 tab=7"));
        assertTrue(report().contains("code=SM-END trace=2 tab=9"));
        assertTrue(report().contains("reason=disabled"));
        assertFalse(report().contains("SM-READY"));
    }

    @Test public void onlyTerminalAcknowledgementCompletesTheRightInstance() throws Exception {
        var first = new ScriptTransfers.State();
        var second = new ScriptTransfers.State();
        first.begin("42", regular, false);
        second.begin("42", regular, true);
        first.reply("42", new SocketTimeoutException("private"), true);
        second.reply("42", null, false);
        JSONObject terminal = new JSONObject().put("id", "42");
        first.acknowledge(List.of(new JSONObject().put("id", "42").put("more", true)));
        second.acknowledge(List.of(terminal));
        assertFalse(report().contains("GM-DELIVERED"));
        first.acknowledge(List.of(terminal));
        first.acknowledge(List.of(terminal));
        assertTrue(report().contains("code=GM-TIMEOUT trace=1 tab=7"));
        assertTrue(report().contains("code=GM-DELIVERED trace=1 tab=7"));
        assertTrue(report().contains("stage=delivery"));
        assertFalse(report().contains("private"));
        assertEquals(2, log.recent(null).size());
    }

    @Test public void distinguishBothQueuesTransferSaveAndLateWorkerAfterAbort() {
        var document = new ScriptTrace.Transfer(regular, false);
        document.queued();
        document.failure(true, null);
        var worker = new ScriptTrace.Transfer(regular, false);
        worker.worker();
        worker.failure(true, null);
        var download = new ScriptTrace.Transfer(regular, true);
        download.worker();
        download.transfer();
        download.failure(true, new SocketTimeoutException("private"));
        var saving = new ScriptTrace.Transfer(regular, true);
        saving.worker();
        saving.transfer();
        saving.saving();
        saving.failure(false, new IllegalStateException("private"));
        assertTrue(report().contains("kind=xhr stage=document"));
        assertTrue(report().contains("kind=xhr stage=worker"));
        assertTrue(report().contains("kind=download stage=transfer"));
        assertTrue(report().contains("kind=download stage=save"));
        assertFalse(report().contains("private"));
        assertEquals(4, log.recent(null).size());
        log.enabled(ModuleLog.Scope.MODULE, true);
        var aborted = new ScriptTrace.Transfer(regular, false);
        aborted.worker();
        aborted.finish("abort");
        aborted.transfer();
        aborted.failure(false, new IllegalStateException());
        aborted.finish("ack");
        assertTrue(report().contains("code=GM-CANCELLED"));
        assertFalse(report().contains("code=GM-TRANSFER"));
        assertFalse(report().contains("code=GM-DELIVERED"));
        assertEquals(6, log.recent(null).size());
    }

    @Test public void stalledReplyAndLateAcknowledgementShareAnIncident() throws Exception {
        var state = new ScriptTransfers.State();
        state.begin("17", regular, false);
        state.begin("18", regular, false);
        state.reply("17", null, false);
        state.stalled();
        state.stalled();
        state.acknowledge(List.of(new JSONObject().put("id", "17")));
        assertTrue(report().contains("code=GM-DELIVERY-STALLED trace=1 tab=7"));
        assertTrue(report().contains("code=GM-DELIVERED trace=1 tab=7"));
        assertEquals(2, log.recent(null).size());
    }

    @Test public void deliveryAfterSuspensionIsIgnoredAndErrorsContainOnlyTypes() throws Exception {
        log.enabled(ModuleLog.Scope.MODULE, true);
        var state = new ScriptTransfers.State();
        state.begin("123", regular, false);
        state.reply("123", null, false);
        state.cancelAll("suspended");
        state.acknowledge(List.of(new JSONObject().put("id", "123")));
        regular.operationFailed(null, new IllegalArgumentException("private"));
        regular.port("prepare", false, 0, 0, new IllegalStateException("private"));
        assertTrue(report().contains("reason=suspended"));
        assertTrue(report().contains("operation=unknown error=IllegalArgumentException"));
        assertTrue(report().contains("code=GM-PORT"));
        assertFalse(report().contains("private"));
        assertFalse(report().contains("GM-DELIVERED"));
    }
}
