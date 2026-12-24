// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import static io.github.chromix.core.ModuleLog.Level.*;
import static io.github.chromix.core.ModuleLog.Source.ADBLOCK;

/** One outage per tab. Updated only by the main-thread owner of the current session. */
final class AdBlockDiagnostics {
    private final ModuleLog log;
    private final int tabId;
    private long firstFailure;
    private int attempts;
    private long trace;
    private long generation;
    private boolean connecting;
    private boolean deferred;

    enum Registration { CHECK, REUSE, LOOKUP, REGISTER }
    enum End { DESTROYED, DISABLED, ENGINE_FAILED, NO_RULES, SHUTDOWN }

    AdBlockDiagnostics(ModuleLog log, int tabId) {
        this.log = log;
        this.tabId = tabId;
    }

    /** Registration failures precede Tab ownership. Bound their lifetime and key by known tab. */
    static final class Registrations {
        private final java.util.LinkedHashMap<Integer, Long> failures = new java.util.LinkedHashMap<>();

        void failed(ModuleLog log, int id, Registration stage, Throwable error, String state) {
            int tab = id > 0 ? id : -1;
            long trace = failures.computeIfAbsent(tab, ignored -> log.nextTrace());
            if (failures.size() > 64) failures.remove(failures.keySet().iterator().next());
            log.trace(ADBLOCK, WARN, "AD-REGISTER-FAILED", trace, tab, "广告会话登记失败", "已放行",
                    "stage=" + stage + " action=allow " + state + " " + CdpErrors.fields(error));
        }

        void registered(ModuleLog log, int tab) {
            Long trace = failures.remove(tab);
            if (trace != null) log.trace(ADBLOCK, INFO, "AD-REGISTERED", trace, tab,
                    "广告会话登记已恢复", "已激活", "stage=REGISTER");
        }
    }

    long connecting() {
        connecting = true;
        deferred = false;
        generation++;
        if (trace != 0) attempts++;
        log.mark(tabId, "AD-CONNECT", state());
        return generation;
    }

    void failed(String fields, long now, long delay, boolean quiet) {
        connecting = false;
        if (trace == 0 && !quiet) {
            firstFailure = now;
            trace = log.nextTrace();
        }
        String retry = state() + " retryMs=" + delay + " action=allow " + fields;
        if (!quiet) {
            log.trace(ADBLOCK, WARN, "AD-DISCONNECT", trace, tabId, "过滤连接中断", "重连中", retry);
        }
        log.mark(tabId, "AD-RETRY", retry);
        log.trace(ADBLOCK, DEBUG, "AD-RETRY", trace, tabId, "过滤连接重试计划", "重连中", retry);
    }

    void hidden() {
        if (deferred) return;
        deferred = true;
        String fields = state() + " reason=hidden background=true";
        log.mark(tabId, "AD-DEFER", fields);
        log.trace(ADBLOCK, trace == 0 ? DEBUG : INFO, "AD-DEFER", trace, tabId,
                "过滤连接重试计划", "已暂停重试", fields);
    }

    void ready(long now) {
        if (!connecting) return;
        connecting = false;
        log.mark(tabId, "AD-READY", state());
        if (trace != 0) {
            log.trace(ADBLOCK, INFO, "AD-RECOVERED", trace, tabId, "过滤连接已恢复", "运行中",
                    state() + " durationMs=" + Math.max(0, now - firstFailure));
            trace = 0;
            attempts = 0;
        } else {
            log.trace(ADBLOCK, DEBUG, "AD-READY", 0, tabId, "过滤连接已就绪", "运行中", state());
        }
    }

    void end(End reason, long now) {
        if (trace != 0) {
            log.trace(ADBLOCK, INFO, "AD-END", trace, tabId, "过滤连接重试结束", "已关闭",
                    state() + " reason=" + reason + " durationMs=" + Math.max(0, now - firstFailure));
        }
        trace = 0;
        attempts = 0;
        connecting = false;
        deferred = false;
    }

    private String state() { return "generation=" + generation + " attempts=" + attempts; }
}
