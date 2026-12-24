// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.core.ModuleLog;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HookStatusFixture;
import org.junit.Test;

import static org.junit.Assert.*;

public class DiagnosticReportTest {
    @Test public void frameworkAndModelRejectUnexpectedTextAndDropProcessDetails() {
        String runtime = "框架：LSPosed 2.2.1 · API 102\n已加载模块：0.4.1 (1)\n进程：private · PID 765";
        assertEquals("LSPosed 2.2.1 API 102", DiagnosticReport.framework(runtime));
        assertEquals("unknown", DiagnosticReport.framework(runtime.replace("2.2.1", "2.2.1\nCookie: private")));
        assertEquals("unknown", DiagnosticReport.framework(runtime.replace("LSPosed", "private")));
        assertEquals("unknown", DiagnosticReport.framework("尚未收到框架加载回调"));
        assertEquals("Pixel 9 Pro", DiagnosticReport.device("Pixel 9 Pro"));
        assertEquals("unknown", DiagnosticReport.device("model\ncredential"));
        assertEquals("unknown", DiagnosticReport.device("https://private.test"));
    }

    @Test public void hookReportHasCheckedStateButNoTargetsOrErrorDetails() {
        HookStatusFixture.resetHooks();
        try {
            HookStatusFixture.populate();
            String hooks = DiagnosticReport.hooks(HookStatus.all());
            assertTrue(hooks.contains("document_dom OK checked=true"));
            assertTrue(hooks.contains("menu_click PENDING checked=true"));
            assertTrue(hooks.contains("settings_main ERROR checked=false"));
            assertFalse(hooks.contains("Host#"));
            assertFalse(hooks.contains("IllegalStateException"));
            assertFalse(hooks.contains("line1"));
        } finally {
            HookStatusFixture.resetHooks();
        }
    }

    @Test public void previewFreezesRedactedReportAndOnlyRequestedSummaries() {
        try (var log = new ModuleLog()) {
            log.enabled(ModuleLog.Scope.NETWORK, true);
            log.networkResult("private request", 200, "private body");
            log.scriptOutput("private script", "https://private.test", "private output");
            log.warn(ModuleLog.Source.MODULE, "private legacy title", "private status", "private details");
            for (boolean network : new boolean[]{false, true}) {
                for (boolean scripts : new boolean[]{false, true}) {
                    var snapshot = new DiagnosticReport("# Environment\n", log, network, scripts);
                    assertEquals(network, snapshot.text.contains("# Network rows=1"));
                    assertEquals(scripts, snapshot.text.contains("# Script rows=1"));
                    assertFalse(snapshot.text.contains("private"));
                    assertEquals(snapshot.text, String.join("\n", snapshot.lines));
                }
            }
            var before = new DiagnosticReport("", log, true, true);
            log.clear();
            assertNotEquals(log.diagnosticReport(true, true), before.text);
            assertEquals(before.text, String.join("\n", before.lines));
        }
    }
}
