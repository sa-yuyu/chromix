// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import android.os.Handler;
import io.github.chromix.adblock.AdBlockService.StartupRetry;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.CdpServiceCoordinator;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ScriptBrowser;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Main-thread owner of per-tab sessions, reconnect timers and deferred destruction checks. */
final class AdBlockConnections {
    private final ExecutorService connections = Executors.newFixedThreadPool(2, ReloadWorkers.named("Adblock-connect"));
    private final List<Tab> tabs = new ArrayList<>();
    private final Set<AdBlockSession> sessions = new HashSet<>();
    private final AdBlockService service;
    private final Handler main;
    private final ModuleLog log;
    private final long startedAt;
    private final AdBlockCounts counts;
    java.util.function.Consumer<Object> sessionReadyListener;

    AdBlockConnections(AdBlockService service, Handler main, ModuleLog log, long startedAt, AdBlockCounts counts) {
        this.service = service;
        this.main = main;
        this.log = log;
        this.startedAt = startedAt;
        this.counts = counts;
    }

    List<Tab> tabs() { return tabs; }

    List<AdBlockSession> retire() {
        for (Tab tab : tabs) stop(tab, AdBlockDiagnostics.End.SHUTDOWN);
        tabs.clear();
        List<AdBlockSession> retiring = new ArrayList<>(sessions);
        sessions.clear();
        return retiring;
    }

    void shutdown() { connections.shutdownNow(); }

    // Main thread only. A watchdog tick can already have started a newer session
    // by the time the coordinator delivers its signal or timeout.
    static final class StartupWake {
        private Runnable pending;
        private long generation;

        Runnable arm(Runnable retry) {
            pending = retry;
            long expected = ++generation;
            return () -> {
                if (generation != expected || pending == null) return;
                Runnable current = pending;
                pending = null;
                current.run();
            };
        }

        void cancel() { pending = null; }
    }

    final class Tab {
        String initialUrl;
        final WeakReference<Object> contents;
        final boolean incognito;
        final AdBlockCounts.Tab counts;
        final ModuleLog sessionLog;
        final AdBlockDiagnostics diagnostics;
        final AdBlockPageLog pageLog = new AdBlockPageLog();
        final int id;
        AdBlockSession session;
        long retryAfter;
        int disconnectStreak;
        Runnable pendingCloseCheck;
        final Runnable reconnect = () -> {
            if (!service.closed && tabs.contains(this) && session == null) reconnectWhenDue(this);
        };
        StartupRetry startupRetry = StartupRetry.AVAILABLE;
        final StartupWake startupWake = new StartupWake();
        String lastFailure;
        Tab(Object contents, int id) { this(contents, id, false); }
        Tab(Object contents, int id, boolean incognito) {
            this.contents = new WeakReference<>(contents);
            this.id = id;
            this.incognito = incognito;
            this.counts = AdBlockConnections.this.counts.new Tab(!incognito);
            // Keep incognito session diagnostics in memory only (no attached ModuleLogStore).
            this.sessionLog = incognito ? new ModuleLog() : AdBlockConnections.this.log;
            this.diagnostics = incognito ? null : new AdBlockDiagnostics(sessionLog, id);
        }
    }

    void stop(Tab tab, AdBlockDiagnostics.End reason) {
        main.removeCallbacks(tab.reconnect);
        tab.startupWake.cancel();
        tab.startupRetry = tab.startupRetry.finish();
        if (tab.pendingCloseCheck != null) {
            main.removeCallbacks(tab.pendingCloseCheck);
            tab.pendingCloseCheck = null;
        }
        if (tab.session != null) { tab.session.close(); tab.session = null; }
        tab.lastFailure = null;
        if (!tab.incognito) tab.diagnostics.end(reason, android.os.SystemClock.elapsedRealtime());
        tab.retryAfter = 0;
        tab.disconnectStreak = 0;
    }
    private void reconnectWhenDue(Tab tab) {
        long remaining = tab.retryAfter - android.os.SystemClock.elapsedRealtime();
        if (remaining > 0) main.postDelayed(tab.reconnect, remaining);
        else connectIfReady(tab);
    }

    void connectIfReady(Tab tab) { connectIfReady(tab, null, null); }

    private void connectIfReady(Tab tab, String promoted, AdBlockSession previous) {
        if (service.closed || tab.session != null || service.config == null || !service.config.optBoolean("enabled") || service.engine == null
                || service.ruleCount() == 0 || service.engine.failed || android.os.SystemClock.elapsedRealtime() < tab.retryAfter) return;
        tab.startupWake.cancel();
        tab.startupRetry = tab.startupRetry.finish();
        try {
            Object contents = tab.contents.get();
            if (contents == null || ChromeHost.destroyed(contents)) return;
            if ((tab.incognito || ChromeHost.incognito(contents)) && !service.incognitoEnabled()) return;
            // A single lost session must be ready before visibilitychange issues requests.
            // Keep backing off repeated failures on hidden tabs under load.
            if (tab.disconnectStreak > 1 && tabs.size() >= 32 && ScriptBrowser.hiddenTab(contents)) {
                if (!tab.incognito) tab.diagnostics.hidden();
                return;
            }
            long generation = tab.incognito ? 0 : tab.diagnostics.connecting();
            AdBlockSession session = new AdBlockSession(tab.id, () -> service.engine, () -> service.config,
                    tab.sessionLog, tab.counts, tab.pageLog, service::saveElement);
            session.generation = generation;
            session.replacing = previous;
            session.initialUrl = tab.initialUrl;
            tab.initialUrl = null;
            sessions.add(session);
            tab.session = session;
            connections.execute(() -> {
                session.connect(() -> main.post(() -> disconnected(tab, session)), promoted);
                session.watchPrerenders(connections, page -> main.post(() -> {
                    if (service.closed || tab.session != session || session.closed || !tabs.contains(tab)) return;
                    tab.session = null;
                    tab.retryAfter = 0;
                    connectIfReady(tab, page, session);
                    if (tab.session == null) session.close();
                }));
                if (session.ready || session.closed) main.post(() -> {
                    if (service.closed || tab.session != session) return;
                    if (!tab.incognito && session.ready && !session.closed) tab.diagnostics.ready(session.connectedAt());
                    if (sessionReadyListener != null) sessionReadyListener.accept(tab.contents.get());
                });
                if (session.startupServiceUnavailable) main.post(() -> disconnected(tab, session));
            });
        } catch (Exception failure) {
            long now = android.os.SystemClock.elapsedRealtime();
            tab.retryAfter = now + 10000;
            tab.lastFailure = "创建过滤会话失败\n" + CdpErrors.diagnostic(failure);
            if (!tab.incognito) tab.diagnostics.failed("stage=create " + service.diagnosticState()
                    + " " + CdpErrors.fields(failure), now, 10000, false);
        }
    }
    private void removeDestroyedTab(Tab tab) {
        stop(tab, AdBlockDiagnostics.End.DESTROYED);
        tab.pageLog.navigate("", "");
        tabs.remove(tab);
    }

    // Both the socket notification and the watchdog arrive on the main thread. Only
    // the current owner can retire the session and arm the next attempt.
    private void disconnected(Tab tab, AdBlockSession failed) {
        disconnected(tab, failed, false);
    }

    private void disconnected(Tab tab, AdBlockSession failed, boolean rechecked) {
        if (service.closed || tab.session != failed || !failed.closed || !tabs.contains(tab) || tab.pendingCloseCheck != null) return;
        Object contents = tab.contents.get();
        boolean destroyed;
        try { destroyed = contents == null || ChromeHost.destroyed(contents); }
        catch (RuntimeException unavailable) { destroyed = false; }
        if (destroyed) {
            removeDestroyedTab(tab);
            return;
        }
        // A closing tab can fail an in-flight write/read or detach its renderer just before
        // WebContents reports destruction. A surviving tab still gets the usual warning and reconnect.
        if (!rechecked && failed.mayBeClosingTab()) {
            tab.pendingCloseCheck = () -> {
                tab.pendingCloseCheck = null;
                disconnected(tab, failed, true);
            };
            main.postDelayed(tab.pendingCloseCheck, 150);
            return;
        }
        long now = android.os.SystemClock.elapsedRealtime();
        long connectedAt = failed.connectedAt();
        long startupDelay = AdBlockService.quietStartupRetryMs(failed.startupServiceUnavailable, connectedAt > 0,
                tab.startupRetry != StartupRetry.AVAILABLE, now - startedAt);
        String reason = failed.failure == null ? "请求连接已释放" : failed.failure;
        String fields = tab.incognito ? "" : failed.failureFields() + " " + service.diagnosticState();
        if (startupDelay >= 0 && tab.lastFailure == null) {
            if (tab.startupRetry == StartupRetry.AVAILABLE) tab.startupRetry = StartupRetry.PENDING;
            // An unavailable socket could not install the opener's early Fetch rules.
            if (tab.initialUrl == null) tab.initialUrl = failed.initialUrl;
            if (!tab.incognito) tab.diagnostics.failed(fields, now, startupDelay, true);
            scheduleReconnect(tab, now, startupDelay, true);
            return;
        }
        tab.lastFailure = reason;
        tab.disconnectStreak = AdBlockService.nextDisconnectStreak(tab.disconnectStreak, connectedAt, now);
        long delay = AdBlockService.reconnectDelayMs(tab.disconnectStreak, now - startedAt,
                failed.startupServiceUnavailable, connectedAt > 0);
        if (!tab.incognito) tab.diagnostics.failed(fields, now, delay, false);
        scheduleReconnect(tab, now, delay, false);
    }

    private void scheduleReconnect(Tab tab, long now, long delay, boolean waitingForService) {
        tab.session = null;
        tab.retryAfter = now + delay;
        main.removeCallbacks(tab.reconnect);
        if (waitingForService) {
            Runnable wake = tab.startupWake.arm(() -> {
                if (service.closed || tab.session != null || !tabs.contains(tab)) return;
                tab.retryAfter = 0;
                connectIfReady(tab);
            });
            CdpServiceCoordinator.onRetry(wake, Math.max(0, tab.retryAfter - android.os.SystemClock.elapsedRealtime()));
        } else {
            reconnectWhenDue(tab);
        }
        // The completion callback for the detached session can no longer notify this tab.
        Object contents = tab.contents.get();
        if (contents != null && tab.session == null && sessionReadyListener != null
                && !tab.startupRetry.canWait(false, now - startedAt)) sessionReadyListener.accept(contents);
    }

    void tick(boolean enabled) {
        sessions.removeIf(AdBlockSession::terminated);
        boolean incognitoDisabled = !service.incognitoEnabled();
        for (Tab tab : new ArrayList<>(tabs)) {
            Object contents = tab.contents.get();
            if (contents == null || ChromeHost.destroyed(contents)) { removeDestroyedTab(tab); continue; }
            if (!enabled || ((tab.incognito || ChromeHost.incognito(contents)) && incognitoDisabled)) {
                stop(tab, service.enabled() ? AdBlockDiagnostics.End.NO_RULES : AdBlockDiagnostics.End.DISABLED);
                continue;
            }
            if (tab.session != null && tab.session.closed) {
                disconnected(tab, tab.session);
                continue;
            }
            if (tab.session != null) {
                if (tab.session.ready) {
                    AdBlockBrowser browser = tab.session.browser;
                    if (browser != null) browser.reconnect(connections, System.nanoTime());
                    tab.lastFailure = null;
                    if (!tab.incognito) tab.diagnostics.ready(tab.session.connectedAt());
                }
                tab.session.tick();
            }
            connectIfReady(tab);
        }
    }
}
