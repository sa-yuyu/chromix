package io.github.chromix.script;

import io.github.chromix.selftest.SelfTestResult;
import io.github.chromix.selftest.SelfTestReport;
import io.github.chromix.core.CdpErrors;

import io.github.chromix.adblock.AdBlockPageLog;
import io.github.chromix.adblock.AdBlockSelfTest;
import io.github.chromix.adblock.AdBlockSelfTestRecords;
import java.util.*;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class SelfTestFrameworkTest {
    @Test public void adBlockGroupsForCasesMapsMinimalGroups() {
        assertEquals(Set.of(AdBlockSelfTest.Group.OFFLINE),
                AdBlockSelfTest.groupsForCases(List.of("origins", "rollback")));
        assertEquals(Set.of(AdBlockSelfTest.Group.SCRIPTLET_OOPIF),
                AdBlockSelfTest.groupsForCases(List.of("web_oopif_churn", "web_scriptlet_frames")));
        assertEquals(Set.of(AdBlockSelfTest.Group.OFFLINE, AdBlockSelfTest.Group.WEB_FILTER),
                AdBlockSelfTest.groupsForCases(List.of("includes", "web_block")));
    }

    @Test public void userscriptGroupsForCasesMapsMinimalGroups() {
        assertEquals(Set.of(ScriptSelfTest.Group.CORE),
                ScriptSelfTest.groupsForCases(List.of("early_page", "csp_auto")));
        assertEquals(Set.of(ScriptSelfTest.Group.FRAMES, ScriptSelfTest.Group.LIFECYCLE),
                ScriptSelfTest.groupsForCases(List.of("iframe_nested", "bfcache")));
    }

    @Test public void reportPlacesFailuresFirstAndSupportsFailuresOnlyMode() {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("a", "用例 A");
        cases.put("b", "用例 B");
        cases.put("c", "用例 C");
        Map<String, SelfTestResult> results = new LinkedHashMap<>();
        results.put("a", new SelfTestResult("passed", "通过", 42));
        results.put("b", new SelfTestResult("failed", "拦截失效", 125));
        results.put("c", new SelfTestResult("skipped", "本次未包含"));

        String full = SelfTestReport.formatReport("测试标题", "0.4.104", "158.0", "arm64-v8a", "已激活",
                0L, 1600L, "摘要", cases, results, "桥接=原生已激活", List.of("TypeError: boom"), false);
        assertTrue(full.contains("耗时：1.6 s"));
        assertTrue(full.indexOf("失败 (125 ms) · 用例 B") < full.indexOf("通过 (42 ms) · 用例 A"));
        assertTrue(full.contains("JS异常：TypeError: boom"));

        String onlyFail = SelfTestReport.formatReport("测试标题", "0.4.104", "158.0", "arm64-v8a", "已激活",
                0L, 1600L, "摘要", cases, results, "桥接=原生已激活", List.of("TypeError: boom"), true);
        assertTrue(onlyFail.contains("失败 (125 ms) · 用例 B"));
        assertFalse(onlyFail.contains("用例 A"));
        assertFalse(onlyFail.contains("用例 C"));
        assertTrue(onlyFail.contains("JS异常：TypeError: boom"));
    }

    @Test public void jsExceptionFormattingIncludesIframeTagAndLineNumber() throws Exception {
        JSONObject details = new JSONObject()
                .put("text", "Uncaught")
                .put("url", "http://127.0.0.1:8080/path/early-bootstrap.js")
                .put("lineNumber", 24)
                .put("exception", new JSONObject().put("description", "TypeError: call is not a function\n    at line 25"));
        String main = CdpErrors.formatJsException("", details);
        assertEquals("TypeError: call is not a function @early-bootstrap.js:25", main);
        String child = CdpErrors.formatJsException("sid-1", details);
        assertEquals("[iframe] TypeError: call is not a function @early-bootstrap.js:25", child);
    }

    @Test public void resultLabelIncludesDurationOnlyForCompletedStatuses() {
        assertEquals("通过 (15 ms)", new SelfTestResult("passed", "ok", 15).labelWithDuration());
        assertEquals("失败 (80 ms)", new SelfTestResult("failed", "err", 80).labelWithDuration());
        assertEquals("未覆盖", new SelfTestResult("skipped", "skip", 10).labelWithDuration());
        assertEquals("通过", new SelfTestResult("passed", "ok").labelWithDuration());
    }

    @Test public void adBlockRecordsAcceptsCompactCanonicalXhrAndDetailedXmlHttpRequest() {
        String root = "http://127.0.0.1:45678/__chromix_test__/";
        String cross = "http://localhost:45678/__chromix_test__/";

        AdBlockPageLog compactLog = new AdBlockPageLog();
        compactLog.navigate("doc1", root + "page");
        compactLog.blocked("doc1", root + "blocked-v2", "xmlhttprequest", "|" + root + "blocked-v2$xhr", "内置测试订阅",
                "订阅来源　内置测试订阅\n命中规则　|" + root + "blocked-v2$xhr");
        compactLog.blocked("doc1", root + "frame-blocked?case=same", "xmlhttprequest", "|" + root + "frame-blocked$xhr", "内置测试订阅",
                "订阅来源　内置测试订阅\n命中规则　|" + root + "frame-blocked$xhr");
        compactLog.blocked("doc1", root + "frame-blocked?case=nested", "xmlhttprequest", "|" + root + "frame-blocked$xhr", "内置测试订阅",
                "订阅来源　内置测试订阅\n命中规则　|" + root + "frame-blocked$xhr");
        compactLog.blocked("doc1", cross + "frame-blocked?case=cross", "xmlhttprequest", "|" + cross + "frame-blocked$xhr", "内置测试订阅",
                "订阅来源　内置测试订阅\n命中规则　|" + cross + "frame-blocked$xhr");
        AdBlockSelfTestRecords.Check compactCheck = AdBlockSelfTestRecords.inspect(4, compactLog.snapshot(), root);
        assertTrue(compactCheck.detail(), compactCheck.passed());

        AdBlockPageLog detailedLog = new AdBlockPageLog();
        detailedLog.navigate("doc2", root + "page");
        detailedLog.blocked("doc2", root + "blocked-v2", "xmlhttprequest", "|" + root + "blocked-v2$xmlhttprequest", "内置测试订阅",
                "订阅来源　内置测试订阅\n子列表　" + root + "rules/child.txt · 第 2 行\n命中规则　|" + root + "blocked-v2$xmlhttprequest");
        detailedLog.blocked("doc2", root + "frame-blocked?case=same", "xmlhttprequest", "|" + root + "frame-blocked$xmlhttprequest", "内置测试订阅",
                "订阅来源　内置测试订阅\n子列表　" + root + "rules/child.txt · 第 12 行\n命中规则　|" + root + "frame-blocked$xmlhttprequest");
        detailedLog.blocked("doc2", root + "frame-blocked?case=nested", "xmlhttprequest", "|" + root + "frame-blocked$xmlhttprequest", "内置测试订阅",
                "订阅来源　内置测试订阅\n子列表　" + root + "rules/child.txt · 第 12 行\n命中规则　|" + root + "frame-blocked$xmlhttprequest");
        detailedLog.blocked("doc2", cross + "frame-blocked?case=cross", "xmlhttprequest", "|" + cross + "frame-blocked$xmlhttprequest", "内置测试订阅",
                "订阅来源　内置测试订阅\n子列表　" + root + "rules/child.txt · 第 17 行\n命中规则　|" + cross + "frame-blocked$xmlhttprequest");
        AdBlockSelfTestRecords.Check detailedCheck = AdBlockSelfTestRecords.inspect(4, detailedLog.snapshot(), root);
        assertTrue(detailedCheck.detail(), detailedCheck.passed());

        // Structured rule/sourceTitle mismatches must fail even if details text mentions the expected title.
        AdBlockPageLog wrongRuleLog = new AdBlockPageLog();
        wrongRuleLog.navigate("doc3", root + "page");
        wrongRuleLog.blocked("doc3", root + "blocked-v2", "xmlhttprequest", "||other.test^", "内置测试订阅",
                "订阅来源　内置测试订阅\n命中规则　|" + root + "blocked-v2$xhr");
        wrongRuleLog.blocked("doc3", root + "frame-blocked?case=same", "xmlhttprequest", "|" + root + "frame-blocked$xhr", "内置测试订阅", "");
        wrongRuleLog.blocked("doc3", root + "frame-blocked?case=nested", "xmlhttprequest", "|" + root + "frame-blocked$xhr", "内置测试订阅", "");
        wrongRuleLog.blocked("doc3", cross + "frame-blocked?case=cross", "xmlhttprequest", "|" + cross + "frame-blocked$xhr", "内置测试订阅", "");
        AdBlockSelfTestRecords.Check wrongRuleCheck = AdBlockSelfTestRecords.inspect(4, wrongRuleLog.snapshot(), root);
        assertFalse(wrongRuleCheck.passed());
        assertTrue(wrongRuleCheck.detail().contains("来源规则 3/4"));
    }

    @Test public void parseGroupAndFormatDebugStatusSupportHeadlessRunner() {
        assertEquals(ScriptSelfTest.Group.ALL, ScriptSelfTest.parseGroup(null));
        assertEquals(ScriptSelfTest.Group.CORE, ScriptSelfTest.parseGroup("core"));
        assertEquals(ScriptSelfTest.Group.STORAGE_NET, ScriptSelfTest.parseGroup("STORAGE_NET"));
        assertThrows(IllegalArgumentException.class, () -> ScriptSelfTest.parseGroup("missing"));

        assertEquals(AdBlockSelfTest.Group.ALL, AdBlockSelfTest.parseGroup(""));
        assertEquals(AdBlockSelfTest.Group.OFFLINE, AdBlockSelfTest.parseGroup("offline"));
        assertEquals(AdBlockSelfTest.Group.SCRIPTLET_OOPIF, AdBlockSelfTest.parseGroup("SCRIPTLET_OOPIF"));
        assertThrows(IllegalArgumentException.class, () -> AdBlockSelfTest.parseGroup("missing"));

        Map<String, SelfTestResult> snap = new LinkedHashMap<>();
        snap.put("a", new SelfTestResult("passed", "ok\nline2", 12));
        snap.put("b", new SelfTestResult("failed", "x".repeat(300), 45));
        snap.put("c", new SelfTestResult("skipped", "skip"));
        JSONObject status = SelfTestReport.formatDebugStatus(true, false, "waiting",
                "http://127.0.0.1:9999/warmup", 57L, List.of("b", "a", "c"), snap);
        assertTrue(status.optBoolean("busy"));
        assertFalse(status.optBoolean("running"));
        assertEquals("http://127.0.0.1:9999/warmup", status.optString("launchUrl"));
        assertEquals(1L, status.optLong("passed"));
        assertEquals(1L, status.optLong("failed"));
        assertEquals(1L, status.optLong("skipped"));
        assertEquals(3, status.optJSONArray("results").length());
        assertEquals("ok line2", status.optJSONArray("results").optJSONObject(1).optString("detail"));
        assertTrue(status.optJSONArray("results").optJSONObject(0).optString("detail").endsWith("..."));
    }
}
