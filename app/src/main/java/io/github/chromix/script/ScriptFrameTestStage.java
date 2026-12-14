package io.github.chromix.script;

import io.github.chromix.selftest.SelfTestResult;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Each test document must finish its frame callbacks before the suite navigates away. */
final class ScriptFrameTestStage {
    static final String[] CASES = {"iframe_same", "iframe_cross", "iframe_nested", "iframe_noframes", "iframe_menu"};
    private final Set<String> completed = new HashSet<>();
    private final Map<String, SelfTestResult> failures = new LinkedHashMap<>();
    private Map<String, SelfTestResult> rows = new LinkedHashMap<>();
    private String generation = "";
    private long started;
    private boolean active;

    boolean begin(String next, long now) {
        if (next.isEmpty() || next.equals(generation) || completed.contains(next)) return false;
        if (active) throw new IllegalStateException("框架测试完成前测试文档发生变化");
        generation = next; started = now; active = true;
        rows = new LinkedHashMap<>();
        for (String id : CASES) rows.put(id, new SelfTestResult("pending", "等待当前测试文档的框架回写"));
        return true;
    }
    boolean active() { return active; }
    String generation() { return generation; }

    boolean observe(Map<String, SelfTestResult> observed, long now) {
        if (!active) return false;
        boolean pending = false;
        for (String id : CASES) {
            SelfTestResult row = observed.getOrDefault(id, new SelfTestResult("pending", "未收到框架结果"));
            if (row.status.equals("pending") && now - started >= 12000)
                row = new SelfTestResult("failed", row.detail + "（当前文档等待回写超时）");
            rows.put(id, row);
            pending |= row.status.equals("pending");
        }
        if (pending) return false;
        active = false;
        String phase = completed.isEmpty() ? "首次加载" : "刷新后";
        for (String id : CASES) if (rows.get(id).status.equals("failed"))
            failures.putIfAbsent(id, new SelfTestResult("failed", phase + "：" + rows.get(id).detail));
        completed.add(generation);
        return true;
    }
    Map<String, SelfTestResult> results() {
        Map<String, SelfTestResult> result = new LinkedHashMap<>(rows);
        result.putAll(failures); // A successful refresh cannot conceal a failure in the first document.
        return result;
    }
}
