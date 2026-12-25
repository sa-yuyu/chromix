// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import io.github.chromix.core.CdpClient;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ModuleLog.Level;
import io.github.chromix.core.ModuleLog.Source;

/** One regular WebContents. Connection and visibility transitions run on the main thread. */
final class ScriptTrace {
    private final ModuleLog log;
    private final int tab;
    private long incident;
    private long lostAt, shownAt;
    private int generation, managed, readyGeneration = -1;
    private String visibility = "unknown", skipped = "";
    private boolean ended;
    private String pendingCloseCause;

    boolean recovering() { return incident != 0; }

    boolean observedLoss(int currentGeneration) {
        return disconnectedGeneration == currentGeneration;
    }

    private int disconnectedGeneration = -1;

    static ScriptTrace create(ModuleLog log, int tab, Boolean incognito) {
        return log != null && tab >= 0 && Boolean.FALSE.equals(incognito) ? new ScriptTrace(log, tab) : null;
    }

    private ScriptTrace(ModuleLog log, int tab) {
        this.log = log;
        this.tab = tab;
    }

    private String fields() {
        return "generation=" + generation + " managed=" + managed + " visibility=" + visibility;
    }

    void observe(int generation, int managed) {
        this.generation = generation;
        this.managed = managed;
    }

    enum Lifecycle {
        START("SM-START", "开始管理标签页"), PAGE("SM-PAGE", "主页面已切换"),
        COMMIT("SM-COMMIT", "主导航已提交"), DOM("SM-DOM", "主文档已加载"),
        DISPOSE("SM-DISPOSE", "已停止管理标签页");

        final String code, status;
        Lifecycle(String code, String status) { this.code = code; this.status = status; }
    }

    void lifecycle(Lifecycle step) {
        if (ended) return;
        log.mark(tab, step.code, fields());
        if (log.enabled(ModuleLog.Scope.MODULE)) event(Level.DEBUG, step.code, step.status, "");
    }

    void visibility(boolean hidden) {
        String next = hidden ? "hidden" : "visible";
        if (ended || next.equals(visibility)) return;
        visibility = next;
        shownAt = !hidden && incident != 0 ? System.nanoTime() : 0;
        log.mark(tab, "SM-VISIBILITY", fields());
        if (incident != 0 || log.enabled(ModuleLog.Scope.MODULE))
            event(incident == 0 ? Level.DEBUG : Level.INFO, hidden ? "SM-HIDDEN" : "SM-VISIBLE",
                    hidden ? "切到后台" : "回到前台", "");
    }

    void lost(CdpClient client) {
        disconnected(client == null ? "cause=unknown" : client.closeFields());
    }

    void disconnected(String fields) {
        if (ended) return;
        if (observedLoss(generation)) return;
        disconnectedGeneration = generation;
        // Both target_closed and renderer_gone can precede WebContents destruction by a tick.
        if (incident == 0 && (fields.equals("cause=target_closed") || fields.equals("cause=renderer_gone"))) {
            pendingCloseCause = fields;
            lostAt = System.nanoTime();
            log.mark(tab, "SM-DETACHED", fields);
            event(Level.DEBUG, "SM-DETACHED", "连接已断开", " " + fields);
            return;
        }
        fault("SM-DISCONNECTED", "连接已断开", " " + fields);
    }

    void needsReconnect() {
        if (pendingCloseCause == null) return;
        String cause = pendingCloseCause;
        pendingCloseCause = null;
        incident = log.nextTrace();
        fault("SM-DISCONNECTED", "连接已断开", " " + cause);
    }

    void failed(String stage, int attempts, long delay, String evidence) {
        if (ended) return;
        fault("SM-FAILED", "处理失败", " stage=" + stage + " attempts=" + attempts + " delayMs=" + delay + " " + evidence);
    }

    private void fault(String code, String status, String detail) {
        if (incident == 0) {
            incident = log.nextTrace();
            lostAt = System.nanoTime();
            shownAt = 0;
        }
        readyGeneration = -1;
        skipped = "";
        event(Level.WARN, code, status, detail);
    }

    void skip(String reason) {
        if (ended || incident == 0 || reason.equals(skipped)) return;
        skipped = reason;
        event(Level.INFO, "SM-DEFERRED", "暂缓重试", " reason=" + reason);
    }

    void retry() {
        if (ended || incident == 0) return;
        skipped = "";
        event(Level.INFO, "SM-RETRY", "正在重试", "");
    }

    void ready() {
        if (ended || readyGeneration == generation) return;
        readyGeneration = generation;
        long now = System.nanoTime();
        String elapsed = incident == 0 ? "" : " durationMs=" + (now - lostAt) / 1_000_000
                + (shownAt == 0 ? "" : " foregroundMs=" + (now - shownAt) / 1_000_000);
        event(incident == 0 ? Level.DEBUG : Level.INFO, "SM-READY", incident == 0 ? "已就绪" : "已恢复", elapsed);
        incident = 0;
    }

    void finish(boolean disposed) {
        if (ended) return;
        pendingCloseCause = null;
        if (incident != 0) event(Level.INFO, "SM-END", "停止重试", " reason=" + (disposed ? "disposed" : "disabled"));
        incident = 0;
        ended = disposed;
        readyGeneration = -1;
    }

    private void event(Level level, String code, String status, String detail) {
        log.trace(Source.SCRIPT, level, code, incident, tab, "早期脚本连接", status, fields() + detail);
    }

    long bridge(long trace, Level level, String code, String status, int missed, int pending) {
        if (ended) return 0;
        if (trace == 0) trace = log.nextTrace();
        log.trace(Source.SCRIPT, level, code, trace, tab, "脚本通信", status,
                fields() + " missed=" + missed + " pending=" + pending);
        return trace;
    }

    void operationFailed(ScriptOperation operation, Throwable failure) {
        if (!ended) log.trace(Source.SCRIPT, Level.ERROR, "GM-OPERATION", 0, tab, "GM 操作失败", "处理失败",
                fields() + " operation=" + (operation == null ? "unknown" : operation.name()) + error(failure));
    }

    void port(String stage, boolean ready, int pulls, int pushes, Throwable failure) {
        if (!ended && log.enabled(ModuleLog.Scope.MODULE))
            log.trace(Source.SCRIPT, Level.DEBUG, "GM-PORT", 0, tab, "GM MessagePort", "处理失败",
                    fields() + " stage=" + stage + " ready=" + ready + " pulls=" + pulls + " pushes=" + pushes + error(failure));
    }

    private static String error(Throwable failure) {
        return failure == null ? "" : " " + CdpErrors.fields(failure);
    }

    /** No instance, request data, renderer ID or browser objects survive in a transfer trace. */
    static final class Transfer {
        final ScriptNetwork.Timing timing = new ScriptNetwork.Timing();
        private final ModuleLog log;
        private final int tab, generation;
        private final boolean download;
        private final long id, started = System.nanoTime();
        private String stage = "document";
        private long workerQueued, networkStarted, replyQueued;
        private boolean finished, failed, stalled;

        Transfer(ScriptTrace owner, boolean download) {
            log = owner.log;
            tab = owner.tab;
            generation = owner.generation;
            id = log.nextTrace();
            this.download = download;
        }

        private void event(Level level, String code, String status, String details) {
            if (level == Level.DEBUG && !log.enabled(ModuleLog.Scope.MODULE)) return;
            long now = System.nanoTime();
            String fields = "generation=" + generation + " kind=" + (download ? "download" : "xhr")
                    + " stage=" + stage + " elapsedMs=" + (now - started) / 1_000_000
                    + " documentMs=" + ((workerQueued == 0 ? now : workerQueued) - started) / 1_000_000;
            if (workerQueued != 0) fields += " workerMs=" + ((networkStarted == 0 ? now : networkStarted) - workerQueued) / 1_000_000;
            if (networkStarted != 0) fields += " transferMs=" + ((replyQueued == 0 ? now : replyQueued) - networkStarted) / 1_000_000;
            if (replyQueued != 0) fields += " deliveryMs=" + (now - replyQueued) / 1_000_000;
            if ((failed && stage.equals("transfer")) || code.equals("GM-REPLY") || code.equals("GM-CANCELLED"))
                details += timing.fields();
            log.trace(Source.SCRIPT, level, code, id, tab, download ? "GM 下载" : "GM 请求", status, fields + details);
        }

        synchronized void queued() {
            event(Level.DEBUG, "GM-QUEUED", "等待名额", "");
        }

        synchronized void worker() {
            workerQueued = System.nanoTime();
            stage = "worker";
            event(Level.DEBUG, "GM-WORKER", "等待网络线程", "");
        }

        synchronized void transfer() {
            if (finished || failed) return;
            networkStarted = System.nanoTime();
            stage = "transfer";
            event(Level.DEBUG, "GM-TRANSFER", "正在传输", "");
        }

        synchronized void saving() {
            if (!finished && !failed) stage = "save";
        }

        synchronized void failure(boolean timeout, Throwable failure) {
            if (finished || failed) return;
            failed = true;
            String detail = error(failure);
            if (failure != null && failure.getCause() != null)
                detail += " inner=" + failure.getCause().getClass().getSimpleName();
            event(timeout ? Level.WARN : Level.ERROR, timeout ? "GM-TIMEOUT" : "GM-FAILED",
                    timeout ? "请求超时" : "处理失败", detail);
        }

        synchronized void reply() {
            if (finished || replyQueued != 0) return;
            replyQueued = System.nanoTime();
            stage = "delivery";
            event(Level.DEBUG, "GM-REPLY", "等待交付", "");
        }

        synchronized void stalled() {
            if (finished || stalled || replyQueued == 0) return;
            stalled = true;
            event(Level.WARN, "GM-DELIVERY-STALLED", "等待页面恢复响应", "");
        }

        synchronized void finish(String reason) {
            if (finished) return;
            finished = true;
            boolean delivered = reason.equals("ack");
            event(failed || stalled ? Level.INFO : Level.DEBUG, delivered ? "GM-DELIVERED" : "GM-CANCELLED",
                    delivered ? "已交付" : "操作已取消", " reason=" + reason);
        }
    }
}
