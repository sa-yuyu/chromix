package io.github.chromix.selftest;

public final class SelfTestResult {
    public final String status, detail;
    public final long durationMs;
    public SelfTestResult(String status, String detail) { this(status, detail, -1L); }
    public SelfTestResult(String status, String detail, long durationMs) {
        this.status = status; this.detail = detail; this.durationMs = durationMs;
    }
    public String label() {
        return switch (status) {
            case "passed" -> "通过"; case "failed" -> "失败"; case "skipped" -> "未覆盖";
            case "cancelled" -> "已停止"; default -> "待运行";
        };
    }
    public String labelWithDuration(android.content.res.Resources strings) {
        String label = strings.getString(switch (status) {
            case "passed" -> io.github.chromix.R.string.test_pass;
            case "failed" -> io.github.chromix.R.string.test_fail;
            case "cancelled" -> io.github.chromix.R.string.test_stop;
            case "skipped" -> io.github.chromix.R.string.test_skip;
            default -> io.github.chromix.R.string.test_pending;
        });
        return withDuration(label);
    }
    public String labelWithDuration() { return withDuration(label()); }
    private String withDuration(String label) {
        if (durationMs < 0 || !("passed".equals(status) || "failed".equals(status))) return label;
        return label + " (" + durationMs + " ms)";
    }
}
