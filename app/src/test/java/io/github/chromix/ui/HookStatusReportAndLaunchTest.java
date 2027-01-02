// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import io.github.chromix.host.HookStatus;
import java.util.List;
import org.junit.Test;

import static io.github.chromix.host.HookStatus.Health.*;
import static org.junit.Assert.*;

public final class HookStatusReportAndLaunchTest {

    public static final class NoArgSupplier {
        Object value;
        public NoArgSupplier() {}
        public void set(Object next) { value = next; }
    }

    public static final class InitialValueSupplier {
        final Object value;
        public InitialValueSupplier(Object initial) { value = initial; }
    }

    @Test public void reportOmitsNormalEntriesAndIncludesOnlyDegradedAndErrorItems() {
        String header = "chromix Hook 状态\n框架：LSPosed 2.2.3\nChrome：161.0.8219.7 (821900704)\n正常 2 · 待验证 1 · 降级 1 · 异常 1";
        List<HookStatusPage.Item> items = List.of(
                new HookStatusPage.Item("主文档加载完成", "回调正常", "回调正常\nHook ID：document_dom", OK, "正常"),
                new HookStatusPage.Item("Application.attach", "已结束", "已结束\nHook ID：attach", DONE, "已结束"),
                new HookStatusPage.Item("网站控件快捷入口", "入口可用 · 待触发验证", "入口可用\nHook ID：page_info", PENDING, "待验证"),
                new HookStatusPage.Item("已关闭项", "已关闭", "已关闭", OFF, "已关闭"),
                new HookStatusPage.Item("无规则项", "已停用", "已停用", NO_RULES, "已停用"),
                new HookStatusPage.Item("iframe 传输", "使用 CDP 传输二进制数据", "使用 CDP 传输二进制数据", DEGRADED, "降级"),
                new HookStatusPage.Item("网页安装链接拦截", "入口不可用", "入口不可用\nHook ID：install_link\n异常：IllegalStateException", ERROR, "异常")
        );

        String report = HookStatusPage.formatReport(header, items, "未发现异常或降级项");

        assertTrue(report.startsWith(header));
        assertTrue(report.contains("[降级] iframe 传输\n使用 CDP 传输二进制数据"));
        assertTrue(report.contains("[异常] 网页安装链接拦截\n入口不可用\nHook ID：install_link"));
        assertFalse(report.contains("主文档加载完成"));
        assertFalse(report.contains("Application.attach"));
        assertFalse(report.contains("网站控件快捷入口"));
        assertFalse(report.contains("已关闭项"));
        assertFalse(report.contains("无规则项"));
        assertFalse(report.contains("未发现异常或降级项"));
    }

    @Test public void reportAppendsNoIssuesSummaryWhenEverythingIsHealthyOrPending() {
        String header = "chromix hook status\nChrome: 159.0.8154.112";
        List<HookStatusPage.Item> items = List.of(
                new HookStatusPage.Item("Main document", "OK", "details", OK, "OK"),
                new HookStatusPage.Item("Attach", "Finished", "details", DONE, "Finished"),
                new HookStatusPage.Item("Page info", "Pending", "details", PENDING, "Pending")
        );

        String report = HookStatusPage.formatReport(header, items, "No errors or degraded items");

        assertEquals(header + "\n\nNo errors or degraded items", report);
    }

    @Test public void externalLaunchVerifiesCallerPackageAndRouteAllowlist() {
        assertEquals("module", ModuleSettingsLaunch.verifyRoute(
                "io.github.sa_yuyu.chromix", "io.github.sa_yuyu.chromix", "module"));
        assertEquals("hooks", ModuleSettingsLaunch.verifyRoute(
                "io.github.sa_yuyu.chromix", "io.github.sa_yuyu.chromix", "hooks"));
        assertNull(ModuleSettingsLaunch.verifyRoute(
                "com.evil.spoof", "io.github.sa_yuyu.chromix", "module"));
        assertNull(ModuleSettingsLaunch.verifyRoute(
                null, "io.github.sa_yuyu.chromix", "module"));
        assertNull(ModuleSettingsLaunch.verifyRoute(
                "io.github.sa_yuyu.chromix", "io.github.sa_yuyu.chromix", "editor"));
        assertNull(ModuleSettingsLaunch.verifyRoute(
                "io.github.sa_yuyu.chromix", "io.github.sa_yuyu.chromix", ""));
        assertEquals("module", ModuleSettingsLaunch.resolveRoute("unknown_route"));
        assertEquals("module", ModuleSettingsLaunch.resolveRoute(null));
        assertEquals("hooks", ModuleSettingsLaunch.resolveRoute("hooks"));
    }

    @Test public void titleSupplierSupportsNoArgAndInitialValueConstructors() {
        NoArgSupplier legacy = (NoArgSupplier) ChromeSettingsPages.newTitleSupplier(NoArgSupplier.class, "Module settings");
        assertEquals("Module settings", legacy.value);

        InitialValueSupplier chrome162 = (InitialValueSupplier) ChromeSettingsPages.newTitleSupplier(InitialValueSupplier.class, "chromix");
        assertEquals("chromix", chrome162.value);
    }

    @Test public void titleSupplierReusesInstancePerFragmentAndUpdatesValue() {
        Object fragmentA = new Object();
        Object fragmentB = new Object();
        int[] created = {0};

        NoArgSupplier first = (NoArgSupplier) ChromeSettingsPages.titleSupplier(fragmentA, "Chrome 设置", () -> {
            created[0]++;
            return ChromeSettingsPages.newTitleSupplier(NoArgSupplier.class, "Chrome 设置");
        });
        NoArgSupplier second = (NoArgSupplier) ChromeSettingsPages.titleSupplier(fragmentA, "Chrome settings", () -> {
            created[0]++;
            return ChromeSettingsPages.newTitleSupplier(NoArgSupplier.class, "Chrome settings");
        });
        NoArgSupplier other = (NoArgSupplier) ChromeSettingsPages.titleSupplier(fragmentB, "模块设置", () -> {
            created[0]++;
            return ChromeSettingsPages.newTitleSupplier(NoArgSupplier.class, "模块设置");
        });

        assertSame(first, second);
        assertEquals("Chrome settings", first.value);
        assertNotSame(first, other);
        assertEquals("模块设置", other.value);
        assertEquals(2, created[0]);
    }

    @Test public void healthCountsSeparateInactiveEntriesFromFinishedEntries() {
        List<HookStatusPage.Item> items = List.of(
                new HookStatusPage.Item("ok1", "", "", OK, ""),
                new HookStatusPage.Item("ok2", "", "", OK, ""),
                new HookStatusPage.Item("pending", "", "", PENDING, ""),
                new HookStatusPage.Item("degraded", "", "", DEGRADED, ""),
                new HookStatusPage.Item("error", "", "", ERROR, ""),
                new HookStatusPage.Item("done", "", "", DONE, ""),
                new HookStatusPage.Item("off", "", "", OFF, ""),
                new HookStatusPage.Item("norules", "", "", NO_RULES, "")
        );

        HookStatusPage.HealthCounts counts = HookStatusPage.countHealth(items);

        assertEquals(2, counts.ok());
        assertEquals(1, counts.pending());
        assertEquals(1, counts.degraded());
        assertEquals(1, counts.errors());
        assertEquals(1, counts.done());
        assertEquals(2, counts.inactive());
    }
}
