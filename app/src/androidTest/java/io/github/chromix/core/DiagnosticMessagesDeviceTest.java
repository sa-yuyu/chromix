package io.github.chromix.core;

import android.content.res.Configuration;
import android.content.res.Resources;
import android.test.AndroidTestCase;

import java.util.Locale;

public final class DiagnosticMessagesDeviceTest extends AndroidTestCase {
    private Resources strings(Locale locale) {
        Configuration configuration = new Configuration();
        configuration.setLocale(locale);
        return getContext().createConfigurationContext(configuration).getResources();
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
