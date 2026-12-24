// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.adblock.AdBlockConnections.Tab;
import io.github.chromix.core.RemoteUrls;
import io.github.chromix.adblock.AdBlockPreparation.Progress;
import io.github.chromix.adblock.AdBlockPreparation.Request;
import io.github.chromix.adblock.AdBlockPreparation.Result;
import io.github.chromix.adblock.AdBlockPreparation.Kind;

import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import static io.github.chromix.core.ModuleLog.Source.ADBLOCK;
import static io.github.chromix.core.ModuleLog.Level.*;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.content.Context;
import android.content.res.Resources;
import io.github.chromix.R;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import org.json.JSONArray;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Main-thread lifecycle; compilation/downloads never occupy a request reader or UI thread. */
public final class AdBlockService {
    private final AdBlockConfigStore store;
    private long appliedRevision;
    private String prepareError = "";
    private final AdBlockLists lists;
    private final java.io.File snapshot;
    interface SnapshotWriter {
        void save(AdBlockEngine candidate, java.io.File file, String key) throws Exception;
    }
    private final AdBlockPreparation loader;
    private final AdBlockPublication<Result> publication = new AdBlockPublication<>(Result::discard);
    private long engineReadyAt;
    private volatile long listPrepareMs;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long startedAt = android.os.SystemClock.elapsedRealtime();
    private final ExecutorService preparation = Executors.newSingleThreadExecutor(ReloadWorkers.named("Adblock-rules"));
    private final AdBlockConnections connections;
    private final List<Tab> tabs;
    private final AdBlockStatus report;
    private final AdBlockCounts counts;
    private final ModuleLog log;
    volatile AdBlockEngine engine;
    volatile JSONObject config;
    volatile String status = "广告过滤默认关闭";
    private volatile Progress progress;
    private volatile String loadedConfigKey = "";
    private volatile String loadedRulesKey = "";
    private String loadedListVersion;
    private String requested;
    boolean preparing;
    volatile boolean closed;

    private final AdBlockSubscriptionState subscriptions = new AdBlockSubscriptionState();
    private long lastStoreAdBlockRevision = -1;
    private int autoRecoveryAttempts;
    private long nextAutoRecoveryAt;
    private long engineTrace;
    private long tickTrace;
    private long registrationTrace;
    private final AdBlockDiagnostics.Registrations registrations = new AdBlockDiagnostics.Registrations();

    // Only called from the main thread. The tab list also contains private sessions.
    String diagnosticState() {
        int managed = 0;
        for (Tab tab : tabs) if (!tab.incognito) managed++;
        String state = !enabled() ? "disabled" : engine == null ? "absent"
                : engine.failed ? "failed" : ruleCount() == 0 ? "empty" : "ready";
        return "engine=" + state + " managed=" + managed + " revision=" + revision + " pending=" + preparing;
    }

    public boolean preparing() { return preparing; }
    public String preparingLabel(Resources strings) {
        Progress current = progress;
        return current == null ? strings.getString(R.string.progress_update)
                : strings.getString(current.message(), current.done(), current.total());
    }
    public long subscriptionVersion() { return subscriptions.subscriptionVersion(); }
    public long configVersion() { return revision; }
    public long updatedAt(String url) { return subscriptions.updatedAt(url); }
    public boolean updating(String url) { return subscriptions.updating(url); }
    public String sourceNote(String url) { return subscriptions.sourceNote(url); }
    public int sourceRuleCount(String url) { return subscriptions.sourceRuleCount(url); }
    public long cachedRuleCount() { return subscriptions.cachedRuleCount(); }

    public void close() {
        if (closed) return;
        closed = true;
        revision++;
        clearPreparation();
        main.removeCallbacksAndMessages(null);
        List<AdBlockSession> retiring = connections.retire();
        observers.clear();
        Thread statisticsCleanup = ReloadWorkers.thread(() -> {
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                for (AdBlockSession session : retiring) {
                    if (!session.awaitClosed(deadline - System.nanoTime())) {
                        android.util.Log.w("Chromix", "Adblock sessions still closing");
                        break;
                    }
                }
            } catch (Throwable failure) {
                android.util.Log.w("Chromix", "Statistics cleanup: " + failure.getClass().getSimpleName());
            } finally {
                try { counts.close(); }
                catch (Throwable failure) { android.util.Log.w("Chromix", "Statistics close: " + failure.getClass().getSimpleName()); }
            }
        }, "Adblock-statistics-cleanup");
        statisticsCleanup.start();
        connections.shutdown();
        AdBlockEngine previous = engine;
        engine = null;
        preparation.execute(() -> {
            try { publication.discardPending(); }
            finally {
                try { if (previous != null) previous.close(); }
                finally { lists.close(); }
            }
        });
        preparation.shutdown();
    }

    private volatile long revision;
    private final List<WeakReference<Runnable>> observers = new ArrayList<>();
    public AdBlockService(Context context, AdBlockConfigStore store, ModuleLog log, android.content.pm.ApplicationInfo module) {
        this(context, store, log, module, AdBlockEngine::saveSnapshot);
    }
    AdBlockService(Context context, AdBlockConfigStore store, ModuleLog log, android.content.pm.ApplicationInfo module,
                   SnapshotWriter snapshotWriter) {
        this(context, store, log, module, snapshotWriter, new AdBlockLists(context),
                new java.io.File(context.getCacheDir(), "chromix-adblock.snapshot"));
    }
    AdBlockService(Context context, AdBlockConfigStore store, ModuleLog log, android.content.pm.ApplicationInfo module,
                   SnapshotWriter snapshotWriter, AdBlockLists lists, java.io.File snapshot) {
        loader = new AdBlockPreparation(module, lists, snapshot, snapshotWriter, log);
        this.log = log;
        counts = new AdBlockCounts(new AdBlockStatsStore(context), error ->
                log.trace(ADBLOCK, ERROR, "AD-STATS", 0, -1, "累计拦截统计读写失败", "处理失败", CdpErrors.fields(error)));
        connections = new AdBlockConnections(this, main, log, startedAt, counts);
        tabs = connections.tabs();
        report = new AdBlockStatus(this, tabs);
        this.store = store;
        this.lists = lists;
        this.snapshot = snapshot;
        preparation.execute(() -> {
            java.io.File legacy = new java.io.File(context.getNoBackupFilesDir(), "adblock_compiled_cache");
            java.io.File[] chunks = legacy.listFiles();
            if (chunks != null) {
                for (java.io.File chunk : chunks) chunk.delete();
                legacy.delete();
            }
            try {
                Map<String, Long> dates = lists.updateDates();
                main.post(() -> {
                    if (closed) return;
                    subscriptions.dates(dates);
                    subscriptionsChanged();
                });
            } catch (RuntimeException failure) {
                if (!closed) log.trace(ADBLOCK, ERROR, "AD-DATES", 0, -1,
                        "读取订阅更新日期失败", "处理失败", CdpErrors.fields(failure));
            }
        });
        main.post(this::tick);
    }
    private volatile boolean tabBindingWarned;

    private static boolean hasTabLookupBindings() {
        return ChromeHostResolver.ready() && ChromeHostResolver.has("activity_from_contents")
                && ChromeHostResolver.has("tab_selector") && ChromeHostResolver.has("selector_model");
    }

    public boolean incognitoEnabled() { return store.incognitoAdBlock(); }

    public void observe(Object contents) {
        observe(contents, 0, null);
    }

    public boolean observe(Object contents, int tabId, String url) {
        boolean incognito = true;
        int resolvedId = tabId;
        AdBlockDiagnostics.Registration stage = AdBlockDiagnostics.Registration.CHECK;
        try {
            if (contents == null || ChromeHost.destroyed(contents)) return false;
            incognito = ChromeHost.incognito(contents);
            if (incognito && !store.incognitoAdBlock()) return false;
            for (Tab tab : tabs) {
                if (tab.contents.get() == contents) {
                    resolvedId = tab.id;
                    stage = AdBlockDiagnostics.Registration.REUSE;
                    if (tab.session == null && url != null && ScriptBrowser.openedWithOpener(contents))
                        tab.initialUrl = url;
                    connections.connectIfReady(tab);
                    if (!incognito && !tab.incognito) registrations.registered(log, resolvedId);
                    return tab.session != null || engine == null;
                }
            }
            stage = AdBlockDiagnostics.Registration.LOOKUP;
            resolvedId = tabId > 0 ? tabId
                    : (hasTabLookupBindings() ? ChromeHost.tabId(ScriptBrowser.findTab(contents)) : 0);
            if (resolvedId <= 0) {
                if (!incognito && ChromeHostResolver.ready() && !hasTabLookupBindings() && !tabBindingWarned) {
                    tabBindingWarned = true;
                    log.trace(ADBLOCK, WARN, "AD-BINDING", 0, -1,
                            "广告标签页绑定缺失", "已降级", "stage=LOOKUP reason=binding_missing " + diagnosticState());
                } else if (!incognito && hasTabLookupBindings() && enabled()) {
                    if (registrationTrace == 0) registrationTrace = log.nextTrace();
                    log.trace(ADBLOCK, DEBUG, "AD-LOOKUP", registrationTrace, -1, "广告会话登记失败", "未确认",
                            "stage=LOOKUP reason=unknown");
                }
                return false;
            }
            stage = AdBlockDiagnostics.Registration.REGISTER;
            Tab tab = connections.new Tab(contents, resolvedId, incognito);
            tab.initialUrl = ScriptBrowser.openedWithOpener(contents) ? url : null;
            tabs.add(tab);
            if (!incognito) log.mark(resolvedId, "AD-REGISTER", "stage=REGISTER revision=" + revision);
            connections.connectIfReady(tab);
            if (!incognito) registrations.registered(log, resolvedId);
            return tab.session != null || engine == null;
        } catch (Exception failure) {
            if (!incognito) registrations.failed(log, resolvedId, stage, failure, diagnosticState());
            return false;
        }
    }

    enum StartupRetry {
        AVAILABLE, PENDING, USED;

        boolean canWait(boolean unavailable, long elapsedMs) {
            return elapsedMs < 4000L && (this == PENDING || (this == AVAILABLE && unavailable));
        }

        StartupRetry finish() { return this == PENDING ? USED : this; }
    }

    public boolean canWaitForFilter(Object contents, String url, boolean observed) {
        try {
            if (closed || (contents != null && ChromeHost.incognito(contents) && !store.incognitoAdBlock())) return false;
            JSONObject settings = config == null ? config() : config;
            if (!settings.optBoolean("enabled")
                    || !siteEnabled(RemoteUrls.site(url))) return false;
            AdBlockEngine current = engine;
            if (current != null) {
                if (current.failed || ruleCount() == 0) return false;
            } else {
                // Only wait for initial engine load inside the cold-start window with a snapshot.
                long elapsed = android.os.SystemClock.elapsedRealtime() - startedAt;
                if (elapsed > 4000L || !snapshot.isFile() || autoRecoveryAttempts > 0
                        || (requested != null && !preparing) || !prepareError.isEmpty()) {
                    return false;
                }
            }
            Tab found = null;
            for (Tab tab : tabs) {
                if (tab.contents.get() == contents) {
                    found = tab;
                    break;
                }
            }
            if (observed && found == null) return false;
            if (found != null) {
                long now = android.os.SystemClock.elapsedRealtime();
                // The socket callback clears the failed session before the fast retry runs.
                if (found.startupRetry == StartupRetry.PENDING || (found.session != null && found.session.closed)) {
                    return found.startupRetry.canWait(found.session != null && found.session.startupServiceUnavailable,
                            now - startedAt);
                }
                if (now < found.retryAfter) return false;
                if (current != null && found.session == null) return false;
            }
            return true;
        } catch (Exception unavailable) { return false; }
    }
    public boolean needsColdReload(String url) {
        try {
            JSONObject settings = config == null ? config() : config;
            return !closed && settings.optBoolean("enabled") && (engine == null || ruleCount() > 0)
                    && siteEnabled(RemoteUrls.site(url));
        } catch (Exception unavailable) { return false; }
    }

    public AdBlockSession readySession(Object contents) {
        for (Tab tab : tabs) {
            if (tab.contents.get() == contents && tab.session != null && tab.session.ready) return tab.session;
        }
        return null;
    }

    public void setSessionReadyListener(java.util.function.Consumer<Object> listener) {
        connections.sessionReadyListener = listener;
    }

    public void observeActivity(Activity activity) {
        if (closed || activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        try {
            Object tab = ChromeHost.activeTab(activity);
            if (tab != null && !ScriptBrowser.closed(tab)) observe(HostReflection.callMethod(tab, "getWebContents"));
        } catch (Throwable ignored) { /* Settings and other non-tab activities have no model. */ }
    }
    public void observeStatus(Runnable action) { observers.add(new WeakReference<>(action)); }
    public void removeStatusObserver(Runnable action) { observers.removeIf(ref -> ref.get() == null || ref.get() == action); }
    private void subscriptionsChanged() {
        subscriptions.changed();
        changed();
    }
    private void changed() {
        observers.removeIf(ref -> ref.get() == null);
        for (WeakReference<Runnable> ref : new ArrayList<>(observers)) { Runnable action = ref.get(); if (action != null) { try { action.run(); } catch (RuntimeException ignored) { } } }
    }
    public JSONObject config() throws Exception { return store.adBlockConfig().toJson(); }
    public JSONObject debugStatus() throws org.json.JSONException {
        AdBlockEngine current = engine;
        JSONArray pages = new JSONArray();
        for (Tab tab : tabs) {
            if (tab.session != null) pages.put(new JSONObject().put("tab", tab.id)
                    .put("fetchFromProcessStartMs", fromProcessStart(tab.session.fetchEnabledAt))
                    .put("ready", tab.session.ready).put("cosmetics", tab.session.cosmeticStatus())
                    .put("scriptlets", tab.session.scriptletStatus()));
        }
        return new JSONObject().put("backend", "adblock-rust").put("pages", pages)
                .put("networkRules", current == null ? 0 : current.status.optInt("networkRules"))
                .put("cosmeticRules", current == null ? 0 : current.status.optInt("cosmeticRules"))
                .put("targetGeneration", revision).put("generation", appliedRevision)
                .put("enabled", config != null && config.optBoolean("enabled"))
                .put("ready", !closed && !preparing && current != null && !current.isUnavailable() && appliedRevision == revision)
                .put("preparing", preparing)
                .put("snapshotHit", current != null && current.snapshotHit)
                .put("snapshotBytes", snapshot.length()).put("listPrepareMs", listPrepareMs)
                .put("serviceFromProcessStartMs", fromProcessStart(startedAt))
                .put("engineFromProcessStartMs", fromProcessStart(engineReadyAt))
                .put("prepareMs", current == null ? 0 : current.lastPrepareMs).put("error", prepareError);
    }
    private static long fromProcessStart(long elapsed) {
        return elapsed == 0 ? -1 : elapsed - android.os.Process.getStartElapsedRealtime();
    }

    // Editing an unrelated field always rereads the current configuration, preserving backups and other editors.
    public void save(String field, Object value) throws Exception {
        save(field, value, null);
    }
    public void save(String field, Object value, String expected) throws Exception {
        store.updateAdBlockField(field, value, expected, () -> true);
        reload(false);
    }
    public void reload(boolean force) {
        if (closed) return;
        try {
            applyConfig(config(), force);
        } catch (Exception error) {
            prepareError = message(error);
            log.trace(ADBLOCK, ERROR, "AD-CONFIG", engineTrace, -1,
                    "广告配置加载失败", "处理失败", diagnosticState() + " " + CdpErrors.fields(error));
            status = "广告配置读取失败：" + message(error); changed();
        }
    }

    private void applyConfig(JSONObject next, boolean force) throws Exception {
        if (io.github.chromix.BuildConfig.DEBUG) DebugFilterRules.apply(next);
        String text = next.toString();
        boolean different = !text.equals(requested);
        if (different) {
            requested = text; config = next; revision++;
            subscriptions.resetNotes();
            subscriptions.changed();
        }
        if (!next.getBoolean("enabled")) {
            for (Tab tab : tabs) connections.stop(tab, AdBlockDiagnostics.End.DISABLED);
            engineTrace = 0;
            AdBlockEngine old = engine; engine = null; loadedConfigKey = ""; loadedRulesKey = ""; if (old != null) preparation.execute(old::close);
            appliedRevision = revision; prepareError = "";
            status = "已关闭"; changed(); return;
        }
        if (preparing()) return;
        if (!different && !force && engine != null) return;
        prepare(next, Collections.emptySet());
    }

    public boolean updateSubscriptions(String url) {
        if (closed || preparing || config == null) return false;
        if (url != null) {
            prepare(config, Collections.singleton(url));
            return true;
        }
        Set<String> enabled = AdBlockLists.enabledSources(config);
        if (enabled.isEmpty()) return false;
        prepare(config, enabled);
        return true;
    }

    private void updateProgress(long generation, Progress label) {
        if (generation != revision || label.equals(progress)) return;
        main.post(() -> {
            if (closed || generation != revision || !preparing) return;
            progress = label;
            changed();
        });
    }

    private void prepare(JSONObject next, Set<String> refresh) {
        long generation = revision; preparing = true; prepareError = "";
        subscriptions.begin(refresh);
        log.mark(-1, "AD-PREPARE", "revision=" + generation + " count=" + refresh.size()
                + " attempt=" + autoRecoveryAttempts);
        progress = new Progress(engine == null ? R.string.progress_prepare
                : refresh.isEmpty() ? R.string.progress_compile : R.string.progress_check);
        status = engine == null ? "正在准备规则引擎…" : "正在更新规则，继续使用上一版规则";
        String configKey = next.toString();
        String rulesKey = rulesKey(next);
        Request request = new Request(generation, next, refresh, engine, loadedListVersion, configKey, rulesKey,
                configKey.equals(loadedConfigKey), rulesKey.equals(loadedRulesKey));
        preparation.execute(() -> {
            Result result = loader.run(request, () -> generation == revision, label -> updateProgress(generation, label));
            publication.submit(result, action -> {
                if (closed) return false;
                boolean posted = main.post(action);
                if (!posted && !closed) log.trace(ADBLOCK, ERROR, "AD-PUBLISH", 0, -1,
                        "规则发布失败", "处理失败", "revision=" + generation + " reason=post_rejected");
                return posted;
            }, ready -> publish(request, ready));
        });
        subscriptionsChanged();
    }

    private void clearPreparation() {
        preparing = false;
        progress = null;
        subscriptions.finish();
    }

    private void publish(Request request, Result result) {
        if (closed) {
            result.discard();
            return;
        }
        clearPreparation();
        boolean reusable = engine != null && engine == request.previous() && !engine.isUnavailable();
        if (!AdBlockPublication.accepts(request.generation(), revision, result.kind(), reusable)) {
            log.trace(ADBLOCK, DEBUG, "AD-DISCARD", engineTrace, -1, "规则发布已取消", "已中断",
                    "revision=" + revision + " generation=" + request.generation()
                            + " reason=" + (request.generation() != revision ? "stale" : "engine_unavailable"));
            if (result.candidate() != null) preparation.execute(result::discard);
            reload(true);
            return;
        }
        if (result.kind() == Kind.FAILED) {
            preparationFailed(result.failure(), result.stage());
            return;
        }
        AdBlockLists.Batch batch = result.batch();
        if (batch != null) listPrepareMs = result.listMs();
        subscriptions.publish(result);
        switch (result.kind()) {
            case CACHE_ONLY -> {
                if (!batch.failures.isEmpty()) logSubscriptionFailures(batch, Kind.CACHE_ONLY);
                subscriptionsChanged();
                notifyPendingTabs();
                return;
            }
            case CONFIGURE -> {
                // configure only swaps a volatile reference. Never expose a stale edit on the worker.
                engine.configure(request.config());
                status = "站点设置已更新，刷新网页后生效";
            }
            case UNCHANGED -> {
                status = batch.failures.isEmpty() ? "规则已是最新"
                        : "继续使用已加载规则（" + batch.failures.size() + " 个订阅检查失败）";
                if (!batch.failures.isEmpty()) logSubscriptionFailures(batch, Kind.UNCHANGED);
            }
            case REPLACE -> replaceEngine(result.candidate(), batch);
            default -> throw new AssertionError(result.kind());
        }
        loadedConfigKey = request.configKey();
        loadedRulesKey = request.rulesKey();
        loadedListVersion = result.version();
        appliedRevision = request.generation();
        log.mark(-1, "AD-PUBLISHED", "result=" + result.kind() + " revision=" + appliedRevision);
        engineTrace = 0;
        autoRecoveryAttempts = 0;
        nextAutoRecoveryAt = 0;
        subscriptionsChanged();
        for (Tab tab : tabs) connections.connectIfReady(tab);
        if (ruleCount() == 0) notifyPendingTabs();
    }

    private void replaceEngine(AdBlockEngine prepared, AdBlockLists.Batch batch) {
        AdBlockEngine previous = engine;
        engine = prepared;
        engineReadyAt = android.os.SystemClock.elapsedRealtime();
        if (previous != null) preparation.execute(previous::close);
        if (batch.failures.isEmpty() || engineTrace != 0) {
            log.trace(ADBLOCK, INFO, "AD-ENGINE-READY", engineTrace, -1, "广告规则已就绪", "运行中",
                    diagnosticState() + " rules=" + ruleCount() + " durationMs=" + prepared.lastPrepareMs
                            + " attempts=" + autoRecoveryAttempts);
        }
        if (!batch.failures.isEmpty()) logSubscriptionFailures(batch, Kind.REPLACE);
        status = batch.failures.isEmpty() ? "规则已加载，刷新网页后完整生效"
                : "已加载可用规则（" + batch.failures.size() + " 个订阅更新失败），刷新网页后生效";
    }

    private void preparationFailed(Throwable failure, AdBlockPreparation.Stage stage) {
        if (engine == null && enabled() && engineTrace == 0) engineTrace = log.nextTrace();
        String fields = "stage=" + stage + " " + diagnosticState() + " attempt=" + autoRecoveryAttempts
                + " action=" + (!enabled() ? "disabled" : engine == null || engine.failed ? "allow" : "retain");
        String reason = message(failure);
        prepareError = reason;
        if (failure instanceof AdBlockLists.UpdateFailure update) {
            subscriptions.failed(update.url, reason);
            log.trace(ADBLOCK, ERROR, "AD-SUBSCRIPTION", engineTrace, -1, "订阅更新失败", "处理失败",
                    fields + " " + CdpErrors.fields(update.getCause()));
        } else log.trace(ADBLOCK, ERROR, "AD-PREPARE-FAILED", engineTrace, -1, "规则加载失败", "处理失败",
                fields + " " + CdpErrors.fields(failure));
        status = (engine == null ? "尚未启用过滤：" : "更新失败，保留上一版规则：") + reason;
        subscriptionsChanged();
        notifyPendingTabs();
    }

    private void notifyPendingTabs() {
        var listener = connections.sessionReadyListener;
        if (listener == null) return;
        for (Tab tab : tabs) {
            Object contents = tab.contents.get();
            if (contents != null) listener.accept(contents);
        }
    }

    static String rulesKey(JSONObject config) {
        if (config == null) return "";
        JSONArray subs = config.optJSONArray("subscriptions");
        return (subs == null ? "[]" : subs.toString()) + '\n' + config.optString("customRules", "");
    }

    private void logSubscriptionFailures(AdBlockLists.Batch batch, Kind kind) {
        log.trace(ADBLOCK, WARN, "AD-SUB-PARTIAL", 0, -1, "部分订阅更新失败", "已降级",
                "result=" + kind + " failed=" + batch.failures.size() + " " + diagnosticState()
                        + " " + batch.failureFields);
    }

    static String message(Throwable failure) {
        return CdpErrors.message(failure);
    }
    static int nextDisconnectStreak(int previous, long connectedAt, long now) {
        // A brief successful Fetch.enable must not turn a flapping socket into a tight loop.
        if (connectedAt > 0 && now - connectedAt >= 10_000L) return 1;
        return Math.min(previous + 1, 3);
    }
    static long reconnectDelayMs(int disconnectStreak, long elapsedSinceStartMs, boolean startupServiceUnavailable,
                                 boolean established) {
        if (established && disconnectStreak == 1) return 0;
        if (elapsedSinceStartMs < 15_000L && startupServiceUnavailable) {
            return 500L;
        }
        if (disconnectStreak <= 1) return 300L;
        if (disconnectStreak == 2) return 1500L;
        return 5000L;
    }
    // Preserve the one fast startup retry. Only defer further warnings while Chrome
    // is bringing up its local DevTools socket, never for an established connection.
    static long quietStartupRetryMs(boolean serviceUnavailable, boolean established, boolean retried, long elapsedMs) {
        if (!serviceUnavailable || established || elapsedMs >= 15_000L) return -1;
        if (!retried) return 100L;
        return elapsedMs < 2_000L ? 500L : -1;
    }

    private void tick() {
        if (closed) return;
        try {
            long storeRev = store.adBlockRevision();
            if (requested == null || storeRev != lastStoreAdBlockRevision) {
                JSONObject next = config();
                if (!next.toString().equals(requested)) applyConfig(next, false);
                // A failed read must not acknowledge the revision and suppress the next tick.
                lastStoreAdBlockRevision = storeRev;
            }
            if (engine != null && engine.failed) {
                if (engineTrace == 0) engineTrace = log.nextTrace();
                long delayMs = autoRecoveryAttempts < 3 ? 15_000L << autoRecoveryAttempts : -1;
                log.trace(ADBLOCK, ERROR, "AD-ENGINE-LOST", engineTrace, -1, "规则引擎已断开", "请求已放行",
                        diagnosticState() + " attempt=" + autoRecoveryAttempts + " retryMs=" + delayMs
                                + " retry=" + (delayMs < 0 ? "manual" : "auto") + " action=allow");
                AdBlockEngine broken = engine; engine = null; loadedConfigKey = ""; loadedRulesKey = "";
                prepareError = "规则引擎已断开";
                for (Tab tab : tabs) connections.stop(tab, AdBlockDiagnostics.End.ENGINE_FAILED);
                preparation.execute(broken::close);
                if (delayMs >= 0) {
                    nextAutoRecoveryAt = android.os.SystemClock.elapsedRealtime() + delayMs;
                    status = "规则引擎异常，将在 " + (delayMs / 1000) + " 秒后自动恢复";
                } else {
                    nextAutoRecoveryAt = 0;
                    status = "规则引擎超时或断开，已放行请求；请点击重试";
                }
                subscriptions.changed();
            }
            if (!preparing && engine == null && config != null && config.optBoolean("enabled")
                    && nextAutoRecoveryAt > 0 && android.os.SystemClock.elapsedRealtime() >= nextAutoRecoveryAt) {
                nextAutoRecoveryAt = 0;
                autoRecoveryAttempts++;
                reload(false);
            }
            boolean enabled = config != null && config.optBoolean("enabled") && engine != null && ruleCount() > 0;
            connections.tick(enabled);
            if (!observers.isEmpty()) changed();
            tickTrace = 0;
        } catch (Exception failure) {
            if (tickTrace == 0) tickTrace = log.nextTrace();
            log.trace(ADBLOCK, ERROR, "AD-TICK", tickTrace, -1, "广告过滤后台巡检失败", "处理失败",
                    "revision=" + revision + " " + CdpErrors.fields(failure));
        }
        main.postDelayed(this::tick, 1000);
    }
    public AdBlockSession session(Object contents) {
        for (Tab tab : tabs) if (tab.contents.get() == contents) return tab.session;
        return null;
    }
    public void siteEnabled(String site, boolean enabled) throws Exception {
        store.setAdBlockSiteEnabled(site, enabled);
        reload(false);
    }
    public void saveCustomSubscription(JSONObject previous, JSONObject replacement) throws Exception {
        JSONObject current = config();
        String expected = current.toString();
        JSONArray sources = current.getJSONArray("subscriptions");
        boolean found = previous == null;
        for (int i = 0; previous != null && i < sources.length(); i++) {
            JSONObject source = sources.getJSONObject(i);
            if (!source.getString("url").equals(previous.getString("url"))) continue;
            if (!source.toString().equals(previous.toString())) throw new IllegalStateException("订阅已变化，请重新打开");
            if (replacement == null) sources.remove(i);
            else sources.put(i, replacement);
            found = true;
            break;
        }
        if (!found) throw new IllegalStateException("订阅已被删除");
        if (previous == null) sources.put(replacement);
        // adBlockConfig returns a detached copy; compare with the unmodified snapshot at commit.
        save("subscriptions", sources, expected);
    }
    public boolean enabled() { return config != null && config.optBoolean("enabled"); }
    public boolean siteEnabled(String site) throws Exception {
        JSONObject current = config;
        return siteEnabled(current != null ? current : config(), site);
    }
    public boolean storedSiteEnabled(String site) throws Exception {
        return siteEnabled(config(), site);
    }
    static boolean siteEnabled(JSONObject config, String site) {
        JSONArray sites = config.optJSONArray("disabledSites");
        if (sites == null) return true;
        for (int i = 0; i < sites.length(); i++) if (site.equalsIgnoreCase(sites.optString(i))) return false;
        return true;
    }
    CompletableFuture<JSONObject> saveElement(String url, String selector, java.util.function.BooleanSupplier active) {
        CompletableFuture<JSONObject> result = new CompletableFuture<>();
        main.post(() -> {
            try {
                if (!active.getAsBoolean() || result.isCancelled()) throw new CancellationException();
                AdBlockEngine selected = engine;
                if (selected == null) throw new IllegalStateException("规则引擎尚未就绪");
                JSONObject before = config();
                selected.appendRule(before.getString("customRules"), url, selector).whenComplete((updated, error) -> main.post(() -> {
                    try {
                        if (error != null) throw new IllegalStateException(message(error));
                        if (!active.getAsBoolean() || result.isCancelled()) throw new CancellationException();
                        // Read the latest configuration at the commit point. Never replace another editor's rules.
                        store.updateAdBlockField("customRules", updated.getString("customRules"), before.toString(),
                                () -> active.getAsBoolean() && !result.isCancelled());
                        result.complete(new JSONObject().put("saved", true).put("rule", updated.getString("rule")));
                        main.post(() -> reload(false));
                    } catch (Exception failure) { result.completeExceptionally(failure); }
                }));
            } catch (Exception failure) { result.completeExceptionally(failure); }
        });
        return result;
    }
    public String summary() { return report.summary(); }
    public String briefStatus(Resources strings) { return report.briefStatus(strings); }
    public String tabStatus(Object contents, String site, Resources strings) {
        return report.tabStatus(contents, site, strings);
    }
    // -1 means not loaded, so the overview does not display a misleading zero.
    public long ruleCount() {
        AdBlockEngine current = engine;
        return current == null || current.failed ? -1
                : current.status.optLong("networkRules") + current.status.optLong("cosmeticRules") + current.status.optLong("scriptletRules");
    }
    public long totalBlocked() { return counts.loaded() ? counts.total() : -1; }

    public String tabBlocked(Object contents, String url) {
        for (Tab tab : tabs) if (contents != null && tab.contents.get() == contents)
            return Long.toString(tab.pageLog.total(url));
        return "0";
    }
    public AdBlockPageLog pageLog(int tabId) {
        for (Tab tab : tabs) if (tab.id == tabId) return tab.pageLog;
        return null;
    }
    public List<AdBlockHookStatus.Entry> hookStatus() { return report.hookStatus(); }
    public String details() { return report.details(); }
}
