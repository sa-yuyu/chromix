package io.github.chromix.core;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class DiagnosticMessagesTest {
    @Test public void hookCountsAndDependenciesTranslateWithoutChangingKeys() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/res/raw/diagnostic_messages.tsv"))) {
            var messages = new DiagnosticMessages.Catalog(reader);
            String zh = "已注册 8 个目标 · 已触发 3 个\n缺少可选依赖　turl_builtin_icon\n缺少必要依赖　turl_keyword";
            assertEquals(zh, messages.render(zh, false));
            assertEquals("Registered targets: 8 · Triggered targets: 3\nMissing optional dependencies: turl_builtin_icon"
                    + "\nMissing required dependencies: turl_keyword", messages.render(zh, true));
        }
    }

    @Test public void connectionFailuresTranslateWithSafeEvidence() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/res/raw/diagnostic_messages.tsv"))) {
            var messages = new DiagnosticMessages.Catalog(reader);
            String evidence = "标签页 765：请求入口不可用：打开标签页调试连接\n进程入口　建立本地连接 · ECONNREFUSED"
                    + "\n默认入口　校验服务归属 · 未知\n重连次数　3\n中断时长　900 ms";
            String expected = "Tab 765: Request interception unavailable: Opening the tab debugging connection"
                    + "\nProcess endpoint: Connecting to the local socket · ECONNREFUSED"
                    + "\nDefault endpoint: Checking service ownership · Unknown\nReconnect attempts: 3\nOutage duration: 900 ms";
            assertEquals(expected, messages.render(evidence, true));
            assertEquals(evidence, messages.render(evidence, false));
            assertEquals("Tab 773: CSS.setStyleSheetText write failed\nSystem error code: EPIPE",
                    messages.render("标签页 773：CSS.setStyleSheetText 写入失败\n系统错误码　EPIPE", true));
        }
    }

    @Test public void homepageBackupErrorsUseTheSelectedLanguage() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/res/raw/diagnostic_messages.tsv"))) {
            var messages = new DiagnosticMessages.Catalog(reader);
            for (var error : java.util.Map.of(
                    "备份中的启动时打开主页设置无效", "Invalid startup homepage setting in backup",
                    "备份中的点按加号打开主页设置无效", "Invalid plus button homepage setting in backup",
                    "备份中的保留标签页设置无效", "Invalid keep tabs setting in backup").entrySet()) {
                assertEquals(error.getValue(), messages.render(error.getKey(), true));
                assertEquals(error.getKey(), messages.render(error.getKey(), false));
            }
        }
    }

    @Test public void hookFailuresAndInterruptedRequestsKeepEvidenceInBothLanguages() throws Exception {
        Path catalog = Path.of("src/main/res/raw/diagnostic_messages.tsv");
        try (var reader = Files.newBufferedReader(catalog)) {
            var messages = new DiagnosticMessages.Catalog(reader);
            String evidence = "java.lang.IllegalStateException";
            String chinese = "不可用（前置失败）\n最近异常记录：" + evidence + "\n已中断";
            String english = "Unavailable (prerequisite failed)\nLatest error: " + evidence + "\nInterrupted";
            assertEquals(english, messages.render(chinese, true));
            assertEquals(chinese, messages.render(chinese, false));
            assertEquals("No applicable rules", messages.render("没有适用的规则", true));
        }
    }

    @Test public void downloadHandoffAndLogStorageMessagesTranslate() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/res/raw/diagnostic_messages.tsv"))) {
            var messages = new DiagnosticMessages.Catalog(reader);
            for (var pair : java.util.Map.of(
                    "下载转交失败，保留 Chrome 下载", "Download handoff failed. Keeping Chrome download.",
                    "日志存储失败 · 新记录暂存内存，稍后重试", "Could not save the log. New entries stay in memory until retry.").entrySet()) {
                assertEquals(pair.getValue(), messages.render(pair.getKey(), true));
                assertEquals(pair.getKey(), messages.render(pair.getKey(), false));
            }
        }
    }
}
