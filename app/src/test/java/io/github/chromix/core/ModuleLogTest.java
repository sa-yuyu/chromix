package io.github.chromix.core;

import io.github.chromix.adblock.AdBlockLogDetails;
import org.junit.Test;
import static org.junit.Assert.*;
import static io.github.chromix.core.ModuleLog.Source.*;

public class ModuleLogTest {
    private final ModuleLog log = new ModuleLog();

    @Test public void verboseTransferDetailsAreOptInWhileFailuresAndScriptOutputRemainVisible() {
        log.diagnostic(MODULE, "外部下载器", "已交付链接", "detail");
        log.diagnostic(SCRIPT, "GM 下载", "已保存", "file");
        assertTrue(log.isEmpty());
        log.error(ADBLOCK, "engine", "过滤失败", "IOException", 1);
        log.scriptOutput("script", "", "output");
        assertEquals(2, log.recent(null).size());
        log.enabled(ModuleLog.Scope.MODULE, true);
        log.diagnostic(SCRIPT, "GM 下载", "已保存", "file");
        log.enabled(ModuleLog.Scope.MODULE, false);
        log.diagnostic(MODULE, "外部下载器", "已交付链接", "detail");
        assertEquals(3, log.recent(null).size());
    }

    private static final ModuleLog.Filter MODULES = new ModuleLog.Filter(ModuleLog.Scope.MODULE, "", null, null, null, "");
    private static final ModuleLog.Filter NETWORK = new ModuleLog.Filter(ModuleLog.Scope.NETWORK, null, null, null, null, "");
    private static final ModuleLog.Filter SCRIPTS = new ModuleLog.Filter(ModuleLog.Scope.SCRIPT, "", null, null, null, "");

    @Test public void diagnosticAndNetworkSwitchesAreIndependentIncludingHttpErrors() {
        for (int flags = 0; flags < 4; flags++) {
            log.clear();
            boolean debug = (flags & 1) != 0, network = (flags & 2) != 0;
            log.enabled(ModuleLog.Scope.MODULE, debug);
            log.enabled(ModuleLog.Scope.NETWORK, network);
            log.diagnostic(MODULE, "detail", "", "");
            log.networkResult("GM", 404, "missing");
            log.networkResult("GM", 500, "unavailable");
            log.networkResult("GM", 200, "ok");
            log.scriptOutput("id", "name", "", "output");
            assertEquals(debug ? 1 : 0, log.count(MODULES));
            assertEquals(network ? 3 : 0, log.count(NETWORK));
            assertEquals(network ? 2 : 0, log.count(new ModuleLog.Filter(ModuleLog.Scope.NETWORK, null,
                    SCRIPT, null, null, null, ModuleLog.RequestStatus.FAILED, "xhr")));
            assertEquals(1, log.count(SCRIPTS));
        }
    }

    @Test public void perScriptFilteringAndClearingUseIdentityAndRetainUnassignedHistory() {
        log.scriptOutput("one", "same", "https://example.org/private-path", "first");
        log.scriptOutput("two", "same", "", "second");
        log.scriptOutput("same", "", "legacy");
        log.scriptOutput("one", "renamed", "", "new");
        log.scriptError("one", "renamed", "TypeError", 2);
        log.scriptError("one", "renamed", "TypeError", 1);
        log.failure(SCRIPT, "one", "host failure", "", new IllegalStateException());
        var errors = new ModuleLog.Filter(ModuleLog.Scope.SCRIPT, "one", null, null, ModuleLog.Kind.ERROR, null);
        var outputs = new ModuleLog.Filter(ModuleLog.Scope.SCRIPT, "one", null, null, ModuleLog.Kind.OUTPUT, "");
        assertEquals(1, log.count(errors));
        assertEquals(3, log.query(errors, 0, 1).get(0).count());
        assertEquals(2, log.count(outputs));
        assertEquals("first", log.query(outputs, 1, Integer.MAX_VALUE).get(0).scriptText());
        assertFalse(log.exportLog("", null, MODULES).contains("first"));
        String exported = log.exportLog("host header", null, outputs);
        assertTrue(exported.contains("total=2"));
        assertTrue(exported.contains("first"));
        assertFalse(exported.contains("private-path"));
        assertFalse(exported.contains("second"));
        assertFalse(exported.contains("host header"));
        assertFalse(exported.contains("TypeError"));
        log.clear(errors);
        assertEquals(2, log.count(SCRIPTS));
        assertEquals(0, log.count(outputs));
        assertEquals(1, log.count(MODULES));
        log.clear(MODULES);
        assertEquals(2, log.count(SCRIPTS));
    }

    @Test public void networkClearRejectsLateGmAndAdBlockCompletionsEvenWhenEmpty() {
        log.recording(true);
        long ticket = log.networkTicket();
        log.clear(NETWORK);
        log.networkResult(ticket, "old", 404, "", "old");
        assertTrue(log.isEmpty());
        long pending = request();
        log.clear(NETWORK);
        log.complete(pending, "已放行", "");
        assertTrue(log.isEmpty());
        long next = request();
        log.complete(next, ModuleLog.RequestStatus.BLOCKED, "rule", "", ModuleLog.Level.INFO);
        var blocked = new ModuleLog.Filter(ModuleLog.Scope.NETWORK, "", ADBLOCK, null, null,
                "example", ModuleLog.RequestStatus.BLOCKED, "Script");
        assertEquals(1, log.count(blocked));
        assertFalse(log.exportLog("", null, blocked).contains("file.js"));
        assertTrue(log.recording());
    }

    @Test public void requestKeepsIdentityAndCompletesAfterRecordingStops() {
        assertEquals(0, request());
        log.recording(true);
        long id = request();
        log.event(MODULE, "模块已加载", "版本");
        log.recording(false);
        log.complete(id, "已放行", "原因");
        assertEquals(2, log.recent(null).size());
        ModuleLog.Entry row = log.recent(null).get(0);
        assertEquals(id, row.id());
        assertEquals("已放行", row.status());
        assertEquals("example.org", row.title());
        assertFalse(row.toString().contains("secret"));
        log.clear();
        log.complete(id, "未确认", "");
        assertTrue(log.isEmpty());
    }
    private long request() {
        return log.begin(42, "https://login:secret@example.org/file.js?auth=secret#secret",
                "https://example.org/page?k=secret", "https://example.org/page?k=secret", "script");
    }

    @Test public void buffersAndFiltersAreIndependentAndRepeatedErrorsMoveToTop() {
        log.recording(true);
        for (int i = 0; i < ModuleLog.LIMIT_EVENTS + 10; i++) log.event(MODULE, "事件", Integer.toString(i));
        log.error(SCRIPT, "id", "脚本", "TypeError", 2);
        long id = log.recent(SCRIPT).get(0).id();
        for (int i = 0; i < ModuleLog.LIMIT_REQUESTS + 10; i++) request();
        log.error(SCRIPT, "id", "脚本", "TypeError", 3);
        assertEquals(id, log.recent(null).get(0).id());
        assertEquals(5, log.recent(SCRIPT).get(0).count());
        assertEquals(ModuleLog.LIMIT_EVENTS - 1, log.recent(MODULE).size());
        assertEquals(ModuleLog.LIMIT_REQUESTS, log.recent(ADBLOCK).size());
        assertEquals(ModuleLog.LIMIT_EVENTS + ModuleLog.LIMIT_REQUESTS, log.recent(null).size());
    }

    @Test public void levelsNativeSourcePaginationClearRequestsAndDotLogExportWork() {
        log.recording(true);
        log.nativeEvent(ModuleLog.Level.INFO, "原生 DevTools 桥接", "已激活", "状态　installed");
        log.warn(MODULE, "配置警告", "降级", "测试警告");
        log.error(SCRIPT, "s1", "脚本异常", "ReferenceError", 1);
        long reqId = request();
        log.complete(reqId, "已拦截", "||ads.example^$script", "原因　命中拦截规则", ModuleLog.Level.INFO);
        log.scriptOutput("demo", "https://example.org/p", "hello log");

        ModuleLog.Counts counts = log.counts();
        assertEquals(5, counts.total());
        assertEquals(1, counts.errors());
        assertEquals(1, counts.warnings());
        assertEquals(1, counts.outputs());
        assertEquals(1, counts.requests());

        assertEquals(1, log.query(NATIVE, null, null, "", 0, 50).size());
        assertEquals(1, log.query(null, ModuleLog.Level.ERROR, null, "", 0, 50).size());
        assertEquals(1, log.query(null, null, null, "ads.example", 0, 50).size());
        assertEquals(2, log.query(null, null, null, "", 0, 2).size());
        assertEquals(3, log.query(null, null, null, "", 2, 10).size());

        String exported = log.exportLog("Module: 0.4.78");
        assertTrue(exported.contains("# chromix Diagnostic Log"));
        assertTrue(exported.contains("# Module: 0.4.78"));
        assertTrue(exported.contains("[ERROR] [用户脚本] 脚本异常"));
        assertTrue(exported.contains("rule: ||ads.example^$script"));
        assertTrue(exported.contains("[INFO] [原生桥] 原生 DevTools 桥接"));
        assertFalse(exported.contains("secret"));

        log.clearRequests();
        assertEquals(0, log.counts().requests());
        assertEquals(4, log.counts().total());
    }

    @Test public void unusualUrlsAndRulesFailClosed() {
        for (String url : new String[]{"data:text/plain,secret", "blob:https://example.org/secret",
                "https://bad host/secret", "file:///secret", "//user:secret@host"}) {
            assertFalse(ModuleLog.safeUrl(url).contains("secret"));
        }
        assertEquals("https://[::1]:8080/a%2Fb", ModuleLog.safeUrl("https://[::1]:8080/a%2Fb?q=a#b"));
        assertEquals("||ads.test^$script", AdBlockLogDetails.safeRule("||ads.test^$script"));
        assertFalse(AdBlockLogDetails.safeRule("||ads.test/x?k=secret").contains("secret"));
        assertFalse(AdBlockLogDetails.safeRule("*$header=Cookie:secret").contains("secret"));
    }

    @Test public void remoteFailuresAggregateWithoutRecordingOrRetainingSecrets() {
        Exception cause = new java.io.IOException("secret body");
        log.remoteFailure(ADBLOCK, "订阅检查失败", "https://user:secret@example.org/list?key=secret",
                new java.util.concurrent.ExecutionException(new java.util.concurrent.CompletionException(cause)));
        long first = log.recent(ADBLOCK).get(0).id();
        log.remoteFailure(ADBLOCK, "订阅检查失败", "https://example.org/list?v=2#secret", cause);
        assertEquals(1, log.recent(ADBLOCK).size());
        ModuleLog.Entry row = log.recent(ADBLOCK).get(0);
        assertEquals(first, row.id());
        assertEquals(2, row.count());
        assertEquals("异常", row.status());
        assertTrue(row.details().startsWith("https://example.org\nIOException\n位置　"));
        assertFalse(row.toString().contains("secret"));
    }

    @Test
    public void levelLabelResUsesSingularLogLabels() {
        assertEquals(io.github.chromix.R.string.log_info,
                io.github.chromix.ui.ModuleLogPage.levelLabelRes(ModuleLog.Level.INFO));
        assertEquals(io.github.chromix.R.string.log_debug,
                io.github.chromix.ui.ModuleLogPage.levelLabelRes(ModuleLog.Level.DEBUG));
        assertEquals(io.github.chromix.R.string.log_warn,
                io.github.chromix.ui.ModuleLogPage.levelLabelRes(ModuleLog.Level.WARN));
        assertEquals(io.github.chromix.R.string.log_error,
                io.github.chromix.ui.ModuleLogPage.levelLabelRes(ModuleLog.Level.ERROR));
    }

    @Test public void scriptFailuresDistinguishScriptStageAndCause() {
        String name = ModuleLog.scriptName("A\nB\tC\u2028D" + "x".repeat(120));
        assertTrue(name.startsWith("A B C D"));
        assertEquals(121, name.length());
        Exception io = new java.io.IOException("secret");
        log.failure(SCRIPT, "a", "检查失败", name, io);
        log.failure(SCRIPT, "b", "检查失败", name, io);
        log.failure(SCRIPT, "a", "下载失败", name, io);
        log.failure(SCRIPT, "a", "检查失败", name, new IllegalArgumentException("secret"));
        assertEquals(4, log.recent(SCRIPT).size());
        assertTrue(log.recent(SCRIPT).get(0).details().startsWith(name + "\nIllegalArgumentException\n位置　"));
    }

    @Test public void diagnosticsKeepCausesAndLocationsWithoutPrivateMessages() {
        Exception cause = new java.net.UnknownHostException("secret.example?token=secret");
        log.failure(MODULE, "download", "外部下载器失败", "接收入口　example/Activity", new IllegalStateException("private", cause));
        String detail = log.recent(MODULE).get(0).details();
        assertTrue(detail.contains("IllegalStateException → UnknownHostException（域名解析失败）"));
        assertTrue(detail.contains("位置　core.ModuleLogTest."));
        assertFalse(detail.contains("secret")); assertFalse(detail.contains("private"));
        log.event(MODULE, "外部下载器", "已交付链接", "Android 接受启动，不表示下载成功");
        assertEquals("已交付链接", log.recent(MODULE).get(0).status());
    }

    @Test public void scriptOutputRetainsExplicitTextButSanitizesPageAndName() {
        log.scriptOutput("A\nB", "https://user:secret@example.org/page?secret=1#secret", "explicit output\n中文");
        ModuleLog.Entry entry = log.recent(SCRIPT).get(0);
        assertEquals("A B", entry.title());
        assertEquals("输出", entry.status());
        assertEquals("GM_log", entry.context());
        assertEquals("页面　https://example.org\n\nexplicit output\n中文", entry.details());
        assertTrue(log.recent(MODULE).isEmpty());
        assertFalse(log.isEmpty());
        log.scriptOutputDropped("A", "", 12);
        assertEquals("省略", log.recent(SCRIPT).get(0).status());
        assertTrue(log.recent(SCRIPT).get(0).details().contains("12"));
        log.clear();
        assertTrue(log.isEmpty());
    }

    @Test public void scriptFloodKeepsDiagnosticEventsAndBoundsTextMemory() {
        log.event(MODULE, "重要事件", "保留");
        log.error(SCRIPT, "failed", "失败脚本", "TypeError", 1);
        for (int i = 0; i < ModuleLog.LIMIT_OUTPUTS + 100; i++) log.scriptOutput("日志脚本", "", Integer.toString(i));
        assertEquals(1, log.recent(MODULE).size());
        assertEquals(ModuleLog.LIMIT_OUTPUTS + 1, log.recent(SCRIPT).size());
        assertEquals(Integer.toString(ModuleLog.LIMIT_OUTPUTS + 99), log.recent(SCRIPT).get(0).details());
        for (int i = 0; i < 200; i++) log.scriptOutput("日志脚本", "", "大".repeat(20000));
        assertEquals(1, log.recent(MODULE).size());
        java.util.List<ModuleLog.Entry> rows = log.recent(SCRIPT);
        assertEquals(8192, rows.get(0).details().length());
        assertTrue(rows.get(0).details().endsWith("… [truncated]"));
        assertTrue(rows.stream().filter(row -> row.context().equals("GM_log"))
                .mapToInt(row -> row.title().length() + row.details().length()).sum() <= ModuleLog.LIMIT_OUTPUT_CHARS);
        assertTrue(rows.stream().anyMatch(row -> row.status().equals("异常")));
        log.clear();
        for (int i = 0; i < ModuleLog.LIMIT_OUTPUTS; i++) log.scriptOutput("after clear", "", "ok");
        assertEquals(ModuleLog.LIMIT_OUTPUTS, log.recent(SCRIPT).size());
    }

    @Test public void adBlockSourceFoldedEventsWarnFailureAndHistoryRestorePreserveKindAndFolding() {
        log.foldedInfo(ADBLOCK, "engine_ready", "广告规则已就绪", "运行中", "规则数　10");
        log.foldedInfo(ADBLOCK, "engine_ready", "广告规则已就绪", "运行中", "规则数　10");
        assertEquals(1, log.recent(ADBLOCK).size());
        assertEquals(2, log.recent(ADBLOCK).get(0).count());
        assertEquals(ModuleLog.Level.INFO, log.recent(ADBLOCK).get(0).level());

        log.foldedWarn(ADBLOCK, "subscription_update", "部分订阅更新失败", "已降级", "失败订阅数　1");
        log.foldedWarn(ADBLOCK, "subscription_update", "部分订阅更新失败", "已降级", "失败订阅数　1");
        IllegalStateException fallback = new IllegalStateException("secret token");
        log.warnFailure(MODULE, "download", "外部下载器启动失败", "已回退 Chrome", fallback);
        log.warnFailure(MODULE, "download", "外部下载器启动失败", "已回退 Chrome", fallback);

        log.nativeEvent(ModuleLog.Level.INFO, "原生 DevTools 桥接", "已激活", "状态　installed");
        log.nativeEvent(ModuleLog.Level.INFO, "原生 DevTools 桥接", "已激活", "状态　installed");

        ModuleLog.Counts counts = log.counts();
        assertEquals(4, counts.total());
        assertEquals(0, counts.errors());
        assertEquals(2, counts.warnings());
        assertEquals(2, log.counts(ADBLOCK).total());
        assertEquals(1, log.counts(ADBLOCK).warnings());
        assertEquals(1, log.counts(NATIVE).total());
        assertEquals(0, log.counts(NATIVE).warnings());
        assertEquals(2, log.recent(ADBLOCK).size());
        assertEquals(1, log.recent(NATIVE).size());
        assertEquals(2, log.recent(NATIVE).get(0).count());
        assertFalse(log.recent(MODULE).get(0).details().contains("secret"));
        assertTrue(log.exportLog("Test").contains("[广告拦截] 广告规则已就绪"));

        ModuleLog.History saved = log.history();
        ModuleLog restored = new ModuleLog();
        restored.restore(saved);
        assertEquals(4, restored.counts().total());
        assertEquals(0, restored.counts().errors());
        assertEquals(2, restored.counts().warnings());
        assertEquals(ModuleLog.Kind.EVENT, restored.recent(NATIVE).get(0).kind());
        assertEquals(ModuleLog.Kind.EVENT, restored.recent(ADBLOCK).get(0).kind());

        restored.nativeEvent(ModuleLog.Level.INFO, "原生 DevTools 桥接", "已激活", "状态　installed");
        restored.foldedWarn(ADBLOCK, "subscription_update", "部分订阅更新失败", "已降级", "失败订阅数　1");
        assertEquals(4, restored.counts().total());
        assertEquals(3, restored.recent(NATIVE).get(0).count());
        assertEquals(3, restored.query(ADBLOCK, ModuleLog.Level.WARN, null, "", 0, 10).get(0).count());
    }

    @org.junit.Test public void listenerCanUnsubscribeOutsideTheLogLock() throws Exception {
        try (ModuleLog log = new ModuleLog()) {
            var done = new java.util.concurrent.CompletableFuture<Boolean>();
            log.observe(new Runnable() {
                @Override public void run() {
                    log.removeObserver(this);
                    done.complete(Thread.holdsLock(log));
                }
            });
            log.recording(true);
            org.junit.Assert.assertFalse(done.get(3, java.util.concurrent.TimeUnit.SECONDS));
        }
    }
}
