package io.github.chromix.script;

import io.github.chromix.selftest.SelfTestResult;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ScriptFrameTestStageTest {
    private Map<String, SelfTestResult> rows(boolean menu) {
        Map<String, SelfTestResult> result = new LinkedHashMap<>();
        for (String id : ScriptFrameTestStage.CASES)
            result.put(id, new SelfTestResult("passed", "received"));
        if (!menu) result.put("iframe_menu", new SelfTestResult("pending", "未收到菜单回调：cross"));
        return result;
    }
    @Test public void acceptedMenuCommandDoesNotReleaseTheNavigationBarrier() {
        ScriptFrameTestStage stage = new ScriptFrameTestStage();
        assertTrue(stage.begin("first", 100));
        assertFalse(stage.observe(rows(false), 1000));
        assertTrue(stage.active());
        assertEquals("pending", stage.results().get("iframe_menu").status);
        assertTrue(stage.observe(rows(true), 1500));
        assertFalse(stage.active());
        assertEquals("passed", stage.results().get("iframe_menu").status);
    }
    @Test public void refreshStartsAnIndependentStageAndRequiresNewEvidence() {
        ScriptFrameTestStage stage = new ScriptFrameTestStage();
        stage.begin("first", 0); stage.observe(rows(true), 50);
        assertTrue(stage.begin("second", 100));
        assertFalse(stage.observe(rows(false), 150));
        assertEquals("pending", stage.results().get("iframe_menu").status);
        assertTrue(stage.observe(rows(true), 200));
    }
    @Test public void timeoutNamesTheMissingCallbackAndRemainsFailedAfterRefresh() {
        ScriptFrameTestStage stage = new ScriptFrameTestStage();
        stage.begin("first", 0);
        assertFalse(stage.observe(rows(false), 11999));
        assertTrue(stage.observe(rows(false), 12000));
        assertTrue(stage.results().get("iframe_menu").detail.contains("首次加载：未收到菜单回调：cross"));
        assertEquals("passed", stage.results().get("iframe_cross").status);
        stage.begin("second", 13000); stage.observe(rows(true), 13100);
        assertEquals("failed", stage.results().get("iframe_menu").status);
    }
    @Test public void completedStageIsNotRetestedDuringHistoryTraversal() {
        ScriptFrameTestStage stage = new ScriptFrameTestStage();
        stage.begin("first", 0); stage.observe(rows(true), 100);
        assertFalse(stage.begin("first", 200));
        assertFalse(stage.observe(rows(false), 13000));
        assertEquals("passed", stage.results().get("iframe_menu").status);
        stage.begin("second", 14000); stage.observe(rows(true), 14100);
        assertFalse(stage.begin("first", 15000));
        assertEquals("second", stage.generation());
    }
    @Test public void timeoutCannotBeExtendedByRepeatedPolling() {
        ScriptFrameTestStage stage = new ScriptFrameTestStage();
        stage.begin("first", 0);
        assertFalse(stage.begin("first", 11000));
        assertTrue(stage.observe(rows(false), 12000));
    }
    @Test public void unexpectedNavigationCannotDiscardAnUnfinishedStage() {
        ScriptFrameTestStage stage = new ScriptFrameTestStage();
        stage.begin("first", 0);
        assertThrows(IllegalStateException.class, () -> stage.begin("second", 100));
    }
}
