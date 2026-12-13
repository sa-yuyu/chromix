package io.github.chromix.adblock;


import io.github.chromix.host.HookStatus;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public final class AdBlockHookStatusTest {
    @Test public void disabledAndUntriggeredRemainDistinct() {
        var disabled = AdBlockHookStatus.entries(false, false, false, "已关闭", 0, 0, List.of());
        assertEquals(5, disabled.size());
        assertTrue(disabled.stream().allMatch(row -> row.summary().equals("已关闭")));
        var pending = AdBlockHookStatus.entries(true, false, true, "已加载", 12, 0, List.of());
        assertEquals("等待网页连接", pending.get(1).summary());
        assertEquals("尚未观察到请求回调", pending.get(2).summary());
        assertEquals("没有适用的规则", pending.get(4).summary());
    }
    @Test public void confirmedCallbacksAndFailuresAreReportedWithoutHidingPartialFailure() {
        var tabs = List.of(new AdBlockHookStatus.Tab(1, true, null, 7, 6, 1, "样式已应用", "已预注册", false),
                new AdBlockHookStatus.Tab(2, false, "连接中断", 2, 1, 1, "未确认", "注册失败", true));
        var entries = AdBlockHookStatus.entries(true, true, true, "更新中", 20, 3, tabs);
        assertEquals("已连接 1 个标签页 · 1 个异常", entries.get(1).summary());
        assertEquals("已接收 9 · 已确认 7 · 故障放行 2", entries.get(2).summary());
        assertTrue(entries.get(1).details().contains("连接中断"));
        assertTrue(entries.get(4).summary().contains("异常"));
        assertTrue(entries.get(4).details().contains("已预注册"));
    }
    @Test public void preparationAndEngineFailureDoNotClaimConnectionSuccess() {
        var prep = AdBlockHookStatus.entries(true, true, false, "准备", 0, 0, List.of());
        assertEquals("规则准备中", prep.get(0).summary());
        assertEquals(HookStatus.Health.PENDING, prep.get(0).health());
        var fail = AdBlockHookStatus.entries(true, false, false, "故障", 0, 0, List.of());
        assertEquals("引擎未就绪", fail.get(0).summary());
        assertEquals(HookStatus.Health.ERROR, fail.get(0).health());
        assertEquals(HookStatus.Health.ERROR, fail.get(1).health());
        var disabled = AdBlockHookStatus.entries(false, false, false, "已关闭", 0, 0, List.of());
        assertTrue(disabled.stream().allMatch(row -> row.health() == HookStatus.Health.OFF));
    }
}
