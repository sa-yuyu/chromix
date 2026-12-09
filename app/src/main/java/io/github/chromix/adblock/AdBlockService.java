// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;




import io.github.chromix.script.ScriptStore;
import io.github.chromix.script.ScriptTestServer;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import org.json.JSONArray;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Main-thread lifecycle; compilation/downloads never occupy a request reader or UI thread. */
public final class AdBlockService {
    private final ScriptStore store;
    private final AdBlockDebugReceiver debugReceiver;
    private long appliedRevision;
    private String prepareError = "";
    public final AdBlockSelfTest selfTest;
    private final AdBlockLists lists;
    private final AdBlockCompiledCache compiledCache;
    private final AdBlockEngine.Factory factory;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final long startedAt = android.os.SystemClock.elapsedRealtime();
    private final ExecutorService preparation = Executors.newSingleThreadExecutor(ReloadWorkers.named("Adblock-rules"));
    private final ExecutorService connections = Executors.newFixedThreadPool(2, ReloadWorkers.named("Adblock-connect"));
    private final List<Tab> tabs = new ArrayList<>();
    private final AdBlockCounts counts;
    private final Set<AdBlockSession> sessions = new HashSet<>();
    private final ModuleLog log;
    private volatile AdBlockEngine engine;
    private volatile JSONObject config;
    private volatile String status = "广告过滤默认关闭";
    private volatile String progressLabel = "";
    private volatile String loadedConfigKey = "";
    private volatile String loadedRulesKey = "";
    private String requested = "";
    private boolean preparing;
    private boolean closed;
    private boolean factoryIdleChecked;

    private volatile Map<String, Long> updateDates = Collections.emptyMap();
    private volatile Map<String, Integer> sourceCounts = Collections.emptyMap();
    private final Map<String, String> sourceNotes = new HashMap<>();
    private Set<String> updating = Collections.emptySet();
    private long subscriptionVersion;
    private long lastStoreAdBlockRevision = -1, lastMaintenanceAt;
    private int autoRecoveryAttempts;
    private long nextAutoRecoveryAt;

    public boolean preparing() { return preparing; }
    public String preparingLabel() {
        String label = progressLabel;
        return label.isEmpty() ? "正在更新规则" : label;
    }
    public long subscriptionVersion() { return subscriptionVersion; }
    public long configVersion() { return revision; }
    public long updatedAt(String url) { return updateDates.getOrDefault(url, 0L); }
    public boolean updating(String url) { return updating.contains(url); }
    public String sourceNote(String url) { return sourceNotes.getOrDefault(url, ""); }
    public int sourceRuleCount(String url) {
        Integer count = sourceCounts.get(url);
        return count == null ? -1 : count;
    }
    public long cachedRuleCount() {
        long total = 0;
        for (int count : sourceCounts.values()) total += count;
        return total;
    }

    public List<Object> observedTabs() {
        List<Object> result = new ArrayList<>();
        for (Tab tab : tabs) {
            Object contents = tab.contents.get();
            if (contents != null) result.add(contents);
        }
        return result;
    }

    public void close() {
        if (closed) return;
        closed = true;
        if (debugReceiver != null) debugReceiver.close();
        selfTest.close();
        revision++;
        main.removeCallbacksAndMessages(null);
        for (Tab tab : tabs) stop(tab);
        tabs.clear(); observers.clear();
        List<AdBlockSession> retiring = new ArrayList<>(sessions); sessions.clear();
        Thread statisticsCleanup = ReloadWorkers.thread(() -> {
            for (AdBlockSession session : retiring) session.awaitClosed();
            counts.close();
        }, "Adblock-statistics-cleanup");
        statisticsCleanup.start();
        connections.shutdownNow();
        AdBlockEngine previous = engine;
        engine = null;
        preparation.execute(() -> {
            try { if (previous != null) previous.close(); }
            finally { try { selfTest.awaitClosed(); factory.close(); } finally { lists.close(); } }
        });
        preparation.shutdown();
    }

    private volatile long revision;
    private final List<WeakReference<Runnable>> observers = new ArrayList<>();
    private final class Tab {
        final WeakReference<Object> contents;
        final AdBlockCounts.Tab counts = AdBlockService.this.counts.new Tab();
        final AdBlockPageLog pageLog = new AdBlockPageLog();
        final int id;
        AdBlockSession session;
        long retryAfter;
        int disconnectStreak;
        String lastFailure;
        Tab(Object contents, int id) { this.contents = new WeakReference<>(contents); this.id = id; }
    }
    public AdBlockService(Context context, ScriptStore store, ModuleLog log) {
        this.log = log;
        counts = new AdBlockCounts(new AdBlockStatsStore(context), error ->
                log.failure(ModuleLog.Source.ADBLOCK, "statistics", "累计拦截统计读写失败", "", error));
        this.store = store; lists = new AdBlockLists(context);
        compiledCache = new AdBlockCompiledCache(context);
        factory = new AdBlockEngine.Factory(context);
        selfTest = new AdBlockSelfTest(context, factory);
        debugReceiver = io.github.chromix.BuildConfig.DEBUG
                && "com.android.chrome".equals(android.app.Application.getProcessName())
                ? new AdBlockDebugReceiver(context, this, store) : null;
        preparation.execute(() -> {
            AdBlockEngine.preloadCoreResources();
            try {
                Map<String, Long> dates = lists.updateDates();
                main.post(() -> {
                    if (closed) return;
                    updateDates = dates;
                    subscriptionsChanged();
                });
            } catch (RuntimeException failure) {
                log.failure(ModuleLog.Source.ADBLOCK, "cache", "读取订阅更新日期失败", "", failure);
            }
        });
        main.post(this::tick);
    }
    public void observe(Object contents) {
        selfTest.observe(contents);
        try {
            if (contents == null || ChromeHost.destroyed(contents) || ChromeHost.incognito(contents)) return;
            Object frame = ChromeHost.mainFrame(contents);
            if (frame != null && ScriptTestServer.reserved(ChromeHost.frameUrl(frame))) return;
            for (Tab tab : tabs) if (tab.contents.get() == contents) { connectIfReady(tab); return; }
            Tab tab = new Tab(contents, ChromeHost.tabId(ScriptBrowser.findTab(contents)));
            tabs.add(tab);
            connectIfReady(tab);
        } catch (Exception ignored) { }
    }
    public void observeActivity(Activity activity) {
        try {
            Object model = ChromeHost.model(activity);
            int count = (Integer) HostReflection.callMethod(model, "getCount");
            for (int i = 0; i < count; i++) {
                Object tab = HostReflection.callMethod(model, "getTabAt", i);
                if (!ScriptBrowser.closed(tab)) observe(HostReflection.callMethod(tab, "getWebContents"));
            }
        } catch (Throwable ignored) { /* Settings and other non-tab activities have no model. */ }
    }
    public void observeStatus(Runnable action) { observers.add(new WeakReference<>(action)); }
    public void removeStatusObserver(Runnable action) { observers.removeIf(ref -> ref.get() == null || ref.get() == action); }
    private void subscriptionsChanged() {
        subscriptionVersion++;
        changed();
    }
    private void changed() {
        observers.removeIf(ref -> ref.get() == null);
        for (WeakReference<Runnable> ref : new ArrayList<>(observers)) { Runnable action = ref.get(); if (action != null) { try { action.run(); } catch (RuntimeException ignored) { } } }
    }
    public JSONObject config() throws Exception { return store.adBlockConfig().toJson(); }
    JSONObject debugStatus() throws org.json.JSONException {
        AdBlockEngine current = engine;
        return new JSONObject().put("targetGeneration", revision).put("generation", appliedRevision)
                .put("enabled", config != null && config.optBoolean("enabled"))
                .put("ready", !closed && !preparing && current != null && !current.isUnavailable() && appliedRevision == revision)
                .put("preparing", preparing).put("cacheHits", current == null ? 0 : current.lastCacheHits)
                .put("prepareMs", current == null ? 0 : current.lastPrepareMs).put("error", prepareError);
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
            JSONObject next = config(); String text = next.toString();
            boolean different = !text.equals(requested);
            if (different) {
                requested = text; config = next; revision++;
                sourceNotes.clear();
                subscriptionVersion++;
            }
            if (!next.getBoolean("enabled")) {
                for (Tab tab : tabs) stop(tab);
                AdBlockEngine old = engine; engine = null; loadedConfigKey = ""; loadedRulesKey = ""; if (old != null) preparation.execute(old::close);
                preparation.execute(() -> { if (!selfTest.busy()) factory.closeIfUnused(); });
                appliedRevision = revision; prepareError = "";
                status = "已关闭"; changed(); return;
            }
            if (preparing()) return;
            if (!different && !force && engine != null) return;
            prepare(next, Collections.emptySet());
        } catch (Exception error) {
            prepareError = message(error);
            log.failure(ModuleLog.Source.ADBLOCK, "config", "广告配置加载失败", "", error);
            status = "广告配置读取失败：" + message(error); changed();
        }
    }
    public void updateSubscriptions(String url) {
        if (closed || preparing || config == null) return;
        if (url != null) {
            prepare(config, Collections.singleton(url));
            return;
        }
        Set<String> enabled = AdBlockLists.enabledSources(config);
        if (enabled.isEmpty()) return;
        prepare(config, enabled);
    }

    private void updateProgress(long generation, String label) {
        if (closed || generation != revision || label == null || label.equals(progressLabel)) return;
        progressLabel = label;
        main.post(() -> {
            if (!closed && generation == revision && preparing) changed();
        });
    }

    private void prepare(JSONObject next, Set<String> refresh) {
        long generation = revision; preparing = true; prepareError = "";
        updating = refresh;
        progressLabel = engine == null ? "正在准备规则引擎…" : refresh.isEmpty() ? "正在编译规则…" : "正在检查更新…";
        status = engine == null ? "正在准备规则引擎…" : "正在更新规则，继续使用上一版规则";
        refresh.forEach(sourceNotes::remove);
        subscriptionsChanged();
        final AdBlockEngine existingEngine = engine;
        final String configKey = next.toString();
        final String rulesKey = rulesKey(next);
        final boolean sameConfig = existingEngine != null && !existingEngine.isUnavailable() && configKey.equals(loadedConfigKey);
        final boolean hotConfigureOnly = next.optBoolean("enabled") && refresh.isEmpty()
                && existingEngine != null && !existingEngine.isUnavailable() && rulesKey.equals(loadedRulesKey);
        preparation.execute(() -> {
            if (hotConfigureOnly) {
                try {
                    existingEngine.configure(next);
                    if (generation != revision) throw new CancellationException();
                    main.post(() -> {
                        preparing = false;
                        progressLabel = "";
                        updating = Collections.emptySet();
                        if (closed) return;
                        if (generation != revision || engine != existingEngine || existingEngine.isUnavailable()) {
                            reload(true);
                            return;
                        }
                        loadedConfigKey = configKey;
                        appliedRevision = generation;
                        status = "站点设置已更新，刷新网页后生效";
                        subscriptionsChanged();
                        for (Tab tab : tabs) connectIfReady(tab);
                    });
                    return;
                } catch (Exception ignored) {
                    // Fall through to full prepare if the existing isolate became unavailable.
                }
            }
            final AdBlockEngine[] lazyCandidate = new AdBlockEngine[1];
            final Object plannerLock = new Object();
            AdBlockLists.Batch committedBatch = null;
            Map<String, Long> committedDates = null;
            try {
                AdBlockLists.IncludePlanner planner = new AdBlockLists.IncludePlanner() {
                    private AdBlockEngine plannerEngine() throws Exception {
                        synchronized (plannerLock) {
                            if (lazyCandidate[0] == null) {
                                updateProgress(generation, "正在启动规则引擎…");
                                lazyCandidate[0] = factory.create();
                            }
                            return lazyCandidate[0];
                        }
                    }
                    @Override public JSONArray urls(String text, String url) throws Exception {
                        synchronized (plannerLock) {
                            if (existingEngine != null && !existingEngine.isUnavailable() && lazyCandidate[0] == null) {
                                try { return existingEngine.urls(text, url); }
                                catch (Exception failure) {
                                    if (!existingEngine.isUnavailable()) throw failure;
                                }
                            }
                            return plannerEngine().urls(text, url);
                        }
                    }
                    @Override public void redirect(String url, String nextUrl) throws Exception {
                        synchronized (plannerLock) {
                            if (existingEngine != null && !existingEngine.isUnavailable() && lazyCandidate[0] == null) {
                                try { existingEngine.redirect(url, nextUrl); return; }
                                catch (Exception failure) {
                                    if (!existingEngine.isUnavailable()) throw failure;
                                }
                            }
                            plannerEngine().redirect(url, nextUrl);
                        }
                    }
                };
                AdBlockLists.Batch batch = lists.prepare(next, refresh, () -> generation == revision, planner, true,
                        (done, total) -> updateProgress(generation, "正在下载规则 (" + done + "/" + total + ")…"));
                if (generation != revision) throw new CancellationException();
                // Commit newly downloaded lists to SQLite immediately so a subsequent isolate
                // error never discards valid downloads.
                lists.commit(batch);
                committedBatch = batch;
                committedDates = lists.updateDates();
                boolean applyEngine = next.optBoolean("enabled");
                if (applyEngine && sameConfig && !batch.contentChanged && existingEngine != null && !existingEngine.isUnavailable()) {
                    if (lazyCandidate[0] != null) { lazyCandidate[0].close(); lazyCandidate[0] = null; }
                    Map<String, Long> dates = committedDates;
                    main.post(() -> {
                        preparing = false;
                        progressLabel = "";
                        updating = Collections.emptySet();
                        if (closed) return;
                        updateDates = dates;
                        if (generation != revision || engine != existingEngine || existingEngine.isUnavailable()) {
                            reload(true);
                            return;
                        }
                        for (String source : batch.refreshed) sourceNotes.remove(source);
                        appliedRevision = generation;
                        batch.failures.forEach(sourceNotes::put);
                        autoRecoveryAttempts = 0; nextAutoRecoveryAt = 0;
                        status = batch.failures.isEmpty()
                                ? "规则已是最新"
                                : "规则已是最新（" + batch.failures.size() + " 个订阅检查失败）";
                        subscriptionsChanged();
                        for (Tab tab : tabs) connectIfReady(tab);
                    });
                    return;
                }
                AdBlockEngine candidate;
                synchronized (plannerLock) {
                    if (lazyCandidate[0] == null) {
                        updateProgress(generation, "正在启动规则引擎…");
                        lazyCandidate[0] = factory.create();
                    }
                    candidate = lazyCandidate[0];
                }
                candidate.prepare(next, batch.lists, (step, total) -> updateProgress(generation,
                        step <= total ? "正在编译规则 (" + step + "/" + total + ")…" : "正在优化规则索引…"), compiledCache);
                AdBlockEngine prepared = candidate;
                if (generation != revision) throw new CancellationException();
                Map<String, Long> dates = committedDates;
                Map<String, Integer> countsBySource = new HashMap<>();
                JSONObject countsJson = prepared.status.optJSONObject("sourceCounts");
                if (countsJson != null) {
                    java.util.Iterator<String> keys = countsJson.keys();
                    while (keys.hasNext()) {
                        String key = keys.next();
                        countsBySource.put(key, countsJson.optInt(key, 0));
                    }
                }
                if (!applyEngine) {
                    prepared.close();
                }
                main.post(() -> {
                    preparing = false;
                    progressLabel = "";
                    updating = Collections.emptySet();
                    if (closed) { if (applyEngine) prepared.close(); return; }
                    updateDates = dates;
                    sourceCounts = countsBySource;
                    if (generation != revision) {
                        if (applyEngine) preparation.execute(prepared::close);
                        reload(true);
                        return;
                    }
                    for (String source : batch.refreshed) {
                        sourceNotes.remove(source);
                    }
                    batch.failures.forEach(sourceNotes::put);
                    if (!applyEngine) {
                        subscriptionsChanged();
                        return;
                    }
                    AdBlockEngine old = engine; engine = prepared; loadedConfigKey = configKey; loadedRulesKey = rulesKey;
                    appliedRevision = generation;
                    autoRecoveryAttempts = 0; nextAutoRecoveryAt = 0;
                    if (old != null) preparation.execute(old::close);
                    long totalRules = prepared.status.optLong("networkRules", 0)
                            + prepared.status.optLong("cosmeticRules", 0)
                            + prepared.status.optLong("scriptletRules", 0);
                    String readyDetail = "规则总数　" + totalRules
                            + "\n缓存命中　" + prepared.lastCacheHits + " / " + prepared.lastCacheTotal
                            + "\n加载耗时　" + prepared.lastPrepareMs + " ms";
                    if (batch.failures.isEmpty()) {
                        log.foldedInfo(ModuleLog.Source.ADBLOCK, "engine_ready", "广告规则已就绪", "运行中", readyDetail);
                    } else {
                        log.foldedWarn(ModuleLog.Source.ADBLOCK, "partial_sub_fail", "部分订阅更新失败", "已降级",
                                "失败订阅数　" + batch.failures.size() + "\n" + readyDetail);
                    }
                    status = batch.failures.isEmpty()
                            ? "规则已加载，刷新网页后完整生效"
                            : "已加载可用规则（" + batch.failures.size() + " 个订阅更新失败），刷新网页后生效";
                    subscriptionsChanged();
                    for (Tab tab : tabs) connectIfReady(tab);
                });
            } catch (Exception failure) {
                AdBlockEngine orphan;
                synchronized (plannerLock) { orphan = lazyCandidate[0]; }
                if (orphan != null) orphan.close();
                factory.discardOnFailure(failure);
                String reason = message(failure);
                AdBlockLists.Batch doneBatch = committedBatch;
                Map<String, Long> datesAfterFailure = committedDates;
                main.post(() -> {
                    preparing = false;
                    progressLabel = "";
                    updating = Collections.emptySet();
                    if (closed) return;
                    if (datesAfterFailure != null) updateDates = datesAfterFailure;
                    if (doneBatch != null) {
                        for (String source : doneBatch.refreshed) sourceNotes.remove(source);
                        doneBatch.failures.forEach(sourceNotes::put);
                    }
                    if (generation != revision) { reload(true); return; }
                    prepareError = reason;
                    if (failure instanceof AdBlockLists.UpdateFailure update) {
                        sourceNotes.put(update.url, "更新失败：" + reason);
                        log.remoteFailure(ModuleLog.Source.ADBLOCK, "订阅更新失败", update.url, update.getCause());
                    } else log.failure(ModuleLog.Source.ADBLOCK, "engine", "规则加载失败", "", failure);
                    status = (engine == null ? "尚未启用过滤：" : "更新失败，保留上一版规则：") + reason;
                    subscriptionsChanged();
                });
            }
        });
    }
    static String rulesKey(JSONObject config) {
        if (config == null) return "";
        JSONArray subs = config.optJSONArray("subscriptions");
        return (subs == null ? "[]" : subs.toString()) + '\n' + config.optString("customRules", "");
    }

    static String message(Throwable failure) {
        return CdpErrors.message(failure);
    }
    static long reconnectDelayMs(int disconnectStreak, long elapsedSinceStartMs, String reason) {
        if (elapsedSinceStartMs < 15_000L && reason != null && reason.contains("Chrome 本地脚本预注册服务不可用")) {
            return 500L;
        }
        if (disconnectStreak <= 1) return 300L;
        if (disconnectStreak == 2) return 1500L;
        return 5000L;
    }
    private void stop(Tab tab) {
        if (tab.session != null) { tab.session.close(); tab.session = null; }
        tab.lastFailure = null;
        tab.retryAfter = 0;
        tab.disconnectStreak = 0;
    }
    private void connectIfReady(Tab tab) {
        if (closed || tab.session != null || config == null || !config.optBoolean("enabled") || engine == null
                || engine.failed || android.os.SystemClock.elapsedRealtime() < tab.retryAfter) return;
        try {
            Object contents = tab.contents.get();
            if (contents == null || ChromeHost.destroyed(contents) || ChromeHost.incognito(contents)) return;
            Object frame = ChromeHost.mainFrame(contents);
            if (frame != null && ScriptTestServer.reserved(ChromeHost.frameUrl(frame))) return;
            AdBlockSession session = new AdBlockSession(tab.id, () -> engine, () -> config, log, tab.counts, tab.pageLog, this::saveElement);
            sessions.add(session); tab.session = session; connections.execute(session::connect);
        } catch (Exception failure) {
            tab.retryAfter = android.os.SystemClock.elapsedRealtime() + 10000;
            tab.lastFailure = message(failure);
        }
    }
    private void tick() {
        if (closed) return;
        try {
            long storeRev = store.adBlockRevision();
            if (requested == null || storeRev != lastStoreAdBlockRevision) {
                lastStoreAdBlockRevision = storeRev;
                String text = config().toString();
                if (!text.equals(requested)) reload(false);
            }
            if (engine != null && engine.failed) {
                log.error(ModuleLog.Source.ADBLOCK, "engine", "规则引擎已断开", "请求已放行", 1);
                AdBlockEngine broken = engine; engine = null; loadedConfigKey = ""; loadedRulesKey = "";
                prepareError = "规则引擎已断开";
                for (Tab tab : tabs) stop(tab);
                preparation.execute(broken::close);
                if (autoRecoveryAttempts < 3) {
                    long delayMs = 15_000L << Math.min(autoRecoveryAttempts, 2);
                    nextAutoRecoveryAt = android.os.SystemClock.elapsedRealtime() + delayMs;
                    status = "规则引擎异常，将在 " + (delayMs / 1000) + " 秒后自动恢复";
                } else {
                    nextAutoRecoveryAt = 0;
                    status = "规则引擎超时或断开，已放行请求；请点击重试";
                }
                subscriptionVersion++;
            }
            if (!preparing && engine == null && config != null && config.optBoolean("enabled")
                    && nextAutoRecoveryAt > 0 && android.os.SystemClock.elapsedRealtime() >= nextAutoRecoveryAt) {
                nextAutoRecoveryAt = 0;
                autoRecoveryAttempts++;
                reload(false);
            }
            boolean enabled = config != null && config.optBoolean("enabled") && engine != null;
            if (enabled || preparing || selfTest.busy()) {
                factoryIdleChecked = false;
            } else if (config != null && !config.optBoolean("enabled") && !factoryIdleChecked) {
                factoryIdleChecked = true;
                preparation.execute(() -> { if (!selfTest.busy() && engine == null) factory.closeIfUnused(); });
            }
            sessions.removeIf(AdBlockSession::terminated);
            for (Tab tab : new ArrayList<>(tabs)) {
                Object contents = tab.contents.get();
                if (contents == null || ChromeHost.destroyed(contents)) { stop(tab); tab.pageLog.navigate("", ""); tabs.remove(tab); continue; }
                Object frame = ChromeHost.mainFrame(contents);
                if (!enabled || ChromeHost.incognito(contents) || frame != null && ScriptTestServer.reserved(ChromeHost.frameUrl(frame))) {
                    stop(tab); continue;
                }
                if (tab.session != null && tab.session.closed) {
                    String reason = tab.session.failure == null ? "请求连接已释放" : tab.session.failure;
                    if (tab.lastFailure == null) {
                        log.foldedWarn(ModuleLog.Source.ADBLOCK, "tab_disconnect", "过滤连接中断", "重连中",
                                "标签页 " + tab.id + "：" + reason);
                    }
                    tab.lastFailure = reason;
                    tab.session = null;
                    tab.disconnectStreak++;
                    long now = android.os.SystemClock.elapsedRealtime();
                    long delay = reconnectDelayMs(tab.disconnectStreak, now - startedAt, reason);
                    tab.retryAfter = now + delay;
                    if (delay < 1000L) {
                        main.postDelayed(() -> {
                            if (!closed && tabs.contains(tab)) connectIfReady(tab);
                        }, delay);
                    }
                }
                if (tab.session != null) {
                    if (tab.session.ready) {
                        tab.disconnectStreak = 0;
                        if (tab.lastFailure != null) {
                            tab.lastFailure = null;
                            log.diagnostic(ModuleLog.Source.ADBLOCK, "过滤连接已恢复", "", "标签页 " + tab.id);
                        }
                    }
                    tab.session.tick();
                }
                connectIfReady(tab);
            }
            if (engine != null) {
                long now = android.os.SystemClock.elapsedRealtime();
                if (now - lastMaintenanceAt >= 60_000L && !preparing()) {
                    lastMaintenanceAt = now;
                    AdBlockEngine current = engine;
                    // Maintenance is private JS work and stays off Android's main thread.
                    preparation.execute(() -> current.maintenance(error -> {
                        if (current == engine) log.failure(ModuleLog.Source.ADBLOCK, "engine", "规则引擎维护失败", "", error);
                    }));
                }
            }
            if (!observers.isEmpty()) changed();
        } catch (Exception failure) {
            log.failure(ModuleLog.Source.ADBLOCK, "tick", "广告过滤后台巡检失败", "", failure);
        }
        main.postDelayed(this::tick, 1000);
    }
    public AdBlockSession session(Object contents) {
        for (Tab tab : tabs) if (tab.contents.get() == contents) return tab.session;
        return null;
    }
    public void siteEnabled(String site, boolean enabled) throws Exception {
        JSONArray next = new JSONArray(), sites = config().getJSONArray("disabledSites");
        for (int i = 0; i < sites.length(); i++) if (!site.equalsIgnoreCase(sites.getString(i))) next.put(sites.getString(i));
        if (!enabled) next.put(site); save("disabledSites", next);
    }
    public void togglePresetSubscription(AdBlockPresets.Preset preset, boolean enabled) throws Exception {
        JSONObject current = config();
        String expected = current.toString();
        JSONArray sources = current.getJSONArray("subscriptions");
        JSONObject updated = AdBlockPresets.toSubscriptionJson(preset, enabled);
        boolean found = false;
        for (int i = 0; i < sources.length(); i++) {
            JSONObject source = sources.getJSONObject(i);
            if (preset.url().equals(source.getString("url"))) {
                sources.put(i, updated);
                found = true;
                break;
            }
        }
        if (!found) sources.put(updated);
        save("subscriptions", sources, expected);
    }
    public void saveCustomSubscription(JSONObject previous, JSONObject replacement) throws Exception {
        if (previous != null && replacement == null && AdBlockPresets.isPreset(previous.optString("url"))) {
            throw new IllegalArgumentException("内置预置订阅不允许删除");
        }
        if (previous == null && replacement != null && AdBlockPresets.isPreset(replacement.optString("url"))) {
            throw new IllegalArgumentException("该链接已是内置预置订阅，请在上方预置分组中直接启用");
        }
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
        JSONArray sites = (current != null ? current : config()).optJSONArray("disabledSites");
        if (sites == null) return true;
        for (int i = 0; i < sites.length(); i++) if (site.equalsIgnoreCase(sites.optString(i))) return false;
        return true;
    }
    private CompletableFuture<JSONObject> saveElement(String url, String selector, java.util.function.BooleanSupplier active) {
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
    public String summary() {
        int connected = 0, retrying = 0;
        for (Tab tab : tabs) {
            if (tab.session != null && tab.session.ready) connected++;
            else if (tab.lastFailure != null) retrying++;
        }
        return status + "\n已连接 " + connected + " 个普通标签页" + (retrying == 0 ? "" : "，" + retrying + " 个正在重连");
    }
    public String briefStatus() {
        if (config == null) return "配置不可用";
        if (!config.optBoolean("enabled")) return "未启用";
        if (preparing) return preparingLabel();
        AdBlockEngine current = engine;
        if (current == null || current.failed) return "过滤未就绪";
        return "运行中";
    }
    public String tabStatus(Object contents, String site) {
        if (config == null || !config.optBoolean("enabled") || preparing || engine == null || engine.failed) {
            return briefStatus();
        }
        JSONArray disabled = config.optJSONArray("disabledSites");
        for (int i = 0; disabled != null && i < disabled.length(); i++) {
            if (site.equalsIgnoreCase(disabled.optString(i))) return "本站已暂停";
        }
        for (Tab tab : tabs) if (contents != null && tab.contents.get() == contents) {
            if (tab.session != null && tab.session.ready) return "正在过滤";
            return tab.lastFailure == null ? "正在连接" : "正在重连";
        }
        return "等待网页连接";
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
    public List<AdBlockHookStatus.Entry> hookStatus() {
        List<AdBlockHookStatus.Tab> snapshots = new ArrayList<>();
        for (Tab tab : tabs) {
            AdBlockSession session = tab.session;
            snapshots.add(new AdBlockHookStatus.Tab(tab.id, session != null && session.ready,
                    tab.lastFailure != null ? tab.lastFailure : session == null ? null : session.failure,
                    session == null ? 0 : session.observedRequests, session == null ? 0 : session.confirmedRequests,
                    session == null ? 0 : session.failOpenRequests,
                    session == null ? "尚未连接" : session.cosmeticStatus(),
                    session == null ? "尚未连接" : session.scriptletStatus(), session != null && session.scriptletsFailed()));
        }
        AdBlockEngine current = engine;
        return AdBlockHookStatus.entries(config != null && config.optBoolean("enabled"), preparing,
                current != null && !current.failed, status, Math.max(0, ruleCount()),
                current == null ? 0 : current.status.optLong("scriptletRules"), snapshots);
    }
    public String details() {
        StringBuilder out = new StringBuilder(summary());
        AdBlockEngine current = engine;
        if (current != null) out.append("\n网络规则：").append(current.status.optInt("networkRules"))
                .append("\n外观规则（含过程式）：").append(current.status.optInt("cosmeticRules"))
                .append("\nScriptlet 规则：").append(current.status.optInt("scriptletRules"))
                .append("\n规则诊断：").append(current.status.optInt("diagnosticCount")).append(" 条");
        for (Tab tab : tabs) {
            if (tab.session != null && tab.session.ready)
                out.append("\n标签页 ").append(tab.id).append("：").append(tab.session.cosmeticStatus()).append("；").append(tab.session.scriptletStatus());
            else if (tab.lastFailure != null)
                out.append("\n标签页 ").append(tab.id).append(" 等待重连：").append(tab.lastFailure);
        }
        return out.toString();
    }
}
