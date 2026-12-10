package io.github.chromix.core;

import android.content.res.Configuration;
import android.content.res.Resources;
import android.test.AndroidTestCase;
import io.github.chromix.adblock.AdBlockSelfTest;
import io.github.chromix.script.ScriptSelfTest;

import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DiagnosticMessagesDeviceTest extends AndroidTestCase {
    private Resources strings(Locale locale) {
        Configuration configuration = new Configuration();
        configuration.setLocale(locale);
        return getContext().createConfigurationContext(configuration).getResources();
    }

    public void testSameFailureReportInBothLocales() {
        String reason = "测试准备失败：订阅缓存不完整";
        String evidence = "Error: 用户脚本 {0} @ demo.js:42";
        var results = Map.of("failed", new ScriptSelfTest.Result("failed", reason, 27),
                "passed", new ScriptSelfTest.Result("passed", "通过", 2));
        for (Locale locale : List.of(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH)) {
            Resources resources = strings(locale);
            String report = AdBlockSelfTest.formatReport(resources, "chromix", "test", "158", "arm64",
                    "CDP", 0, 29, "", Map.of("failed", "A", "passed", "B"), results,
                    "桥接=原生已激活(installed)；目标=2；句柄=3", List.of(evidence), true);
            boolean english = locale.equals(Locale.ENGLISH);
            assertTrue(report, report.contains(english ? "Test preparation failed: Incomplete subscription cache" : reason));
            assertTrue(report, report.contains(english ? "targets=2, handles=3" : "目标=2；句柄=3"));
            assertTrue(report, report.contains("27 ms"));
            assertTrue(report, report.contains(evidence));
            assertFalse(report, report.contains(" · B"));
        }
    }

    public void testStructuredFieldsAndRawEvidence() {
        Resources en = strings(Locale.ENGLISH);
        String rule = "||example.test/测试完成$xhr";
        assertEquals("Matched rule: " + rule, DiagnosticMessages.display(en, "命中规则　" + rule));
        assertEquals("Test complete · 11 passed, 2 failed, 1 skipped (4.0 s)",
                DiagnosticMessages.display(en, "测试完成 · 11 项通过，2 项失败，1 项跳过（4.0 s）"));
        assertEquals("Tab 5: Execution observed in 3 documents", DiagnosticMessages.display(en, "标签页 5：已观察 3 个文档执行"));
        assertEquals("Fetch acknowledged", DiagnosticMessages.display(en, "Fetch 已获确认"));
        assertEquals("cross network filtering failed: Error: request not blocked",
                DiagnosticMessages.display(en, "cross 网络过滤失败：Error: request not blocked"));
        assertEquals("cross 网络过滤失败：Error: 请求未被拦截", DiagnosticMessages.display(
                strings(Locale.SIMPLIFIED_CHINESE), "cross 网络过滤失败：Error: request not blocked"));
        String raw = "测试完成\n命中规则　{2}";
        var output = new ModuleLog.Entry(1, 1, 1, ModuleLog.Level.INFO, ModuleLog.Kind.OUTPUT,
                ModuleLog.Source.SCRIPT, "测试完成", "", "", "", "", raw, 1);
        assertEquals(raw, output.displayDetails(en));
    }
}
