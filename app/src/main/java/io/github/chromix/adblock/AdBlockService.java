// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;

import io.github.chromix.core.SelfTestUrls;
import io.github.chromix.core.RemoteUrls;



import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.CdpErrors;
import io.github.chromix.core.ModuleLog;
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
    public final AdBlockSelfTest selfTest;
    private final AdBlockLists lists;
    private final java.io.File snapshot;
    interface SnapshotWriter {
        void save(AdBlockEngine candidate, java.io.File file, String key) throws Exception;
    }
    private final SnapshotWriter snapshotWriter;
    private long engineReadyAt;
    private volatile long listPrepareMs;
    private final android.content.pm.ApplicationInfo module;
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
    private record Progress(int message, int done, int total) {
        Progress(int message) { this(message, 0, 0); }
    }
    private volatile Progress progress;
    private volatile String loadedConfigKey = "";
    private volatile String loadedRulesKey = "";
    private String requested = "";
    private boolean preparing;
    private boolean closed;

    private volatile Map<String, Long> updateDates = Collections.emptyMap();
    private volatile Map<String, Integer> sourceCounts = Collections.emptyMap();
    private final Map<String, String> sourceNotes = new HashMap<>();
    private Set<String> updating = Collections.emptySet();
    private long subscriptionVersion;
    private long lastStoreAdBlockRevision = -1;
    private int autoRecoveryAttempts;
    private long nextAutoRecoveryAt;

    public boolean preparing() { return preparing; }
    public String preparingLabel(Resources strings) {
        Progress current = progress;
        return current == null ? strings.getString(R.string.progress_update)
                : strings.getString(current.message, current.done, current.total);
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

    public void close() {
        if (closed) return;
        closed = true;
        selfTest.close();
        revision++;
        main.removeCallbacksAndMessages(null);
        for (Tab tab : tabs) stop(tab);
        tabs.clear(); observers.clear();
        List<AdBlockSession> retiring = new ArrayList<>(sessions); sessions.clear();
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
        connections.shutdownNow();
        AdBlockEngine previous = engine;
        engine = null;
        preparation.execute(() -> {
            try { if (previous != null) previous.close(); }
            finally { try { selfTest.awaitClosed(); } finally { lists.close(); } }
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
        String pendingUrl;
        AdBlockSession session;
        long retryAfter;
        int disconnectStreak;
        Runnable pendingCloseCheck;
        final Runnable reconnect = () -> {
            if (!closed && tabs.contains(this) && session == null) reconnectWhenDue(this);
        };
        StartupRetry startupRetry = StartupRetry.AVAILABLE;
        String lastFailure;
        Tab(Object contents, int id) { this.contents = new WeakReference<>(contents); this.id = id; }
    }
    public AdBlockService(Context context, AdBlockConfigStore store, ModuleLog log, android.content.pm.ApplicationInfo module) {
        this(context, store, log, module, AdBlockEngine::saveSnapshot);
    }
    AdBlockService(Context context, AdBlockConfigStore store, ModuleLog log, android.content.pm.ApplicationInfo module,
                   SnapshotWriter snapshotWriter) {
        this.snapshotWriter = snapshotWriter;
        this.log = log;
        counts = new AdBlockCounts(new AdBlockStatsStore(context), error ->
                log.failure(ModuleLog.Source.ADBLOCK, "statistics", "累计拦截统计读写失败", "", error));
        this.store = store; lists = new AdBlockLists(context);
        snapshot = new java.io.File(context.getCacheDir(), "chromix-adblock.snapshot");
        this.module = module;
        selfTest = new AdBlockSelfTest(context, module);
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
                    updateDates = dates;
                    subscriptionsChanged();
                });
            } catch (RuntimeException failure) {
                log.failure(ModuleLog.Source.ADBLOCK, "cache", "读取订阅更新日期失败", "", failure);
            }
        });
        main.post(this::tick);
    }
    private volatile boolean frameBindingWarned;

    private static boolean hasFrameBindings() {
        return ChromeHostResolver.ready() && ChromeHostResolver.has("main_frame")
                && ChromeHostResolver.has("frame_url") && ChromeHostResolver.has("url_spec");
    }

    private static boolean hasTabLookupBindings() {
        return ChromeHostResolver.ready() && ChromeHostResolver.has("activity_from_contents")
                && ChromeHostResolver.has("tab_selector") && ChromeHostResolver.has("selector_model");
    }

    private String safeFrameUrl(Object contents) {
        if (!ChromeHostResolver.ready()) return null;
        if (!hasFrameBindings()) {
            if (!frameBindingWarned) {
                frameBindingWarned = true;
                log.foldedWarn(ModuleLog.Source.ADBLOCK, "frame_binding_missing",
                        "广告主框架绑定缺失", "已降级", "missing=main_frame/frame_url/url_spec");
            }
            return null;
        }
        try {
            Object frame = ChromeHost.mainFrame(contents);
            return frame != null ? ChromeHost.frameUrl(frame) : null;
        } catch (Exception failure) {
            return null;
        }
    }

    public void observe(Object contents) {
        observe(contents, 0, null);
    }

    public boolean observe(Object contents, int tabId, String url) {
        selfTest.observe(contents);
        try {
            if (contents == null || ChromeHost.destroyed(contents) || ChromeHost.incognito(contents)) return false;
            if (url != null && SelfTestUrls.reserved(url)) return false;
            String frameUrl = safeFrameUrl(contents);
            if (frameUrl != null && SelfTestUrls.reserved(frameUrl)) return false;
            for (Tab tab : tabs) {
                if (tab.contents.get() == contents) {
                    if (url != null) tab.pendingUrl = url;
                    connectIfReady(tab);
                    return tab.session != null || engine == null;
                }
            }
            int resolvedId = tabId > 0 ? tabId
                    : (hasTabLookupBindings() ? ChromeHost.tabId(ScriptBrowser.findTab(contents)) : 0);
            if (resolvedId <= 0) {
                if (ChromeHostResolver.ready() && !hasTabLookupBindings() && !frameBindingWarned) {
                    frameBindingWarned = true;
                    log.foldedWarn(ModuleLog.Source.ADBLOCK, "tab_binding_missing",
                            "广告标签页绑定缺失", "已降级", "missing=tab_lookup");
                }
                return false;
            }
            Tab tab = new Tab(contents, resolvedId);
            tab.pendingUrl = url;
            tabs.add(tab);
            connectIfReady(tab);
            return tab.session != null || engine == null;
        } catch (Exception failure) {
            log.foldedWarn(ModuleLog.Source.ADBLOCK, "observe_failed",
                    "广告会话登记失败", "已放行", failure.getClass().getSimpleName());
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
            JSONObject settings = config == null ? config() : config;
            if (closed || !settings.optBoolean("enabled") || SelfTestUrls.reserved(url)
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
                    && !SelfTestUrls.reserved(url) && siteEnabled(RemoteUrls.site(url));
        } catch (Exception unavailable) { return false; }
    }

    public AdBlockSession readySession(Object contents) {
        for (Tab tab : tabs) {
            if (tab.contents.get() == contents && tab.session != null && tab.session.ready) return tab.session;
        }
        return null;
    }

    private java.util.function.Consumer<Object> sessionReadyListener;

    public void setSessionReadyListener(java.util.function.Consumer<Object> listener) {
        sessionReadyListener = listener;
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
        subscriptionVersion++;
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

    private String snapshotKey(String rules, String version) throws Exception {
        String input = module.sourceDir + "\n" + new java.io.File(module.sourceDir).lastModified()
                + "\n2\n" + version + "\n" + rules;
        return android.util.Base64.encodeToString(java.security.MessageDigest.getInstance("SHA-256")
                .digest(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)), android.util.Base64.NO_WRAP);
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
            JSONObject next = config();
            if (io.github.chromix.BuildConfig.DEBUG) DebugFilterRules.apply(next);
            String text = next.toString();
            boolean different = !text.equals(requested);
            if (different) {
                requested = text; config = next; revision++;
                sourceNotes.clear();
                subscriptionVersion++;
            }
            if (!next.getBoolean("enabled")) {
                for (Tab tab : tabs) stop(tab);
                AdBlockEngine old = engine; engine = null; loadedConfigKey = ""; loadedRulesKey = ""; if (old != null) preparation.execute(old::close);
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
        if (closed || generation != revision || label == null || label.equals(progress)) return;
        progress = label;
        main.post(() -> {
            if (!closed && generation == revision && preparing) changed();
        });
    }

    private void prepare(JSONObject next, Set<String> refresh) {
        long generation = revision; preparing = true; prepareError = "";
        updating = refresh;
        progress = new Progress(engine == null ? R.string.progress_prepare
                : refresh.isEmpty() ? R.string.progress_compile : R.string.progress_check);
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
                        progress = null;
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
                    // Rebuild if the active engine became unavailable.
                }
            }
            AdBlockEngine candidate = null;
            final AdBlockListDirectives planner = new AdBlockListDirectives();
            try {
                boolean applyEngine = next.optBoolean("enabled");
                if (applyEngine && existingEngine == null && refresh.isEmpty() && snapshot.isFile()) {
                    candidate = new AdBlockEngine(module, planner);
                    try {
                        candidate.restore(snapshot, snapshotKey(rulesKey, lists.snapshotVersion()), next);
                    } catch (Exception miss) {
                        candidate.close();
                        candidate = null;
                    }
                }
                long listStart = android.os.SystemClock.elapsedRealtime();
                AdBlockLists.Batch batch = candidate != null ? new AdBlockLists.Batch() : lists.prepare(next, refresh, () -> generation == revision, planner, true,
                        (done, total) -> updateProgress(generation, new Progress(R.string.progress_download, done, total)));
                if (generation != revision) throw new CancellationException();
                listPrepareMs = android.os.SystemClock.elapsedRealtime() - listStart;
                if (applyEngine && sameConfig && !batch.contentChanged && existingEngine != null && !existingEngine.isUnavailable()) {
                    lists.commit(batch, () -> generation == revision);
                    Map<String, Long> dates = lists.updateDates();
                    main.post(() -> {
                        preparing = false;
                        progress = null;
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
                                : "继续使用已加载规则（" + batch.failures.size() + " 个订阅检查失败）";
                        if (!batch.failures.isEmpty()) logSubscriptionFailures(batch, status);
                        subscriptionsChanged();
                        for (Tab tab : tabs) connectIfReady(tab);
                    });
                    return;
                }
                updateProgress(generation, new Progress(R.string.progress_start));
                if (candidate == null) {
                    candidate = new AdBlockEngine(module, planner);
                    JSONObject compileConfig = io.github.chromix.BuildConfig.DEBUG
                            ? DebugSubscription.forCompile(next, batch.lists) : next;
                    candidate.prepare(compileConfig, batch.lists, (step, total) -> updateProgress(generation,
                            step <= total ? new Progress(R.string.progress_count, step, total) : new Progress(R.string.progress_index)));
                }
                AdBlockEngine prepared = candidate;
                if (generation != revision) throw new CancellationException();
                String version = prepared.snapshotHit ? null : lists.commit(batch, () -> generation == revision);
                Map<String, Long> dates = lists.updateDates();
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
                } else if (version != null && batch.failures.isEmpty()
                        && !(io.github.chromix.BuildConfig.DEBUG && DebugFilterRules.active())) {
                    // Serializing shares the candidate's single worker with live decisions.
                    if (closed || generation != revision) throw new CancellationException();
                    try {
                        snapshotWriter.save(prepared, snapshot, snapshotKey(rulesKey, version));
                    } catch (java.util.concurrent.TimeoutException | InterruptedException busy) {
                        // The native write may still be running. Never publish a busy worker.
                        throw busy;
                    } catch (Exception error) {
                        log.failure(ModuleLog.Source.ADBLOCK, "snapshot", "规则快照写入失败", "", error);
                    }
                }
                if (closed || generation != revision) throw new CancellationException();
                main.post(() -> {
                    preparing = false;
                    progress = null;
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
                        if (!batch.failures.isEmpty()) logSubscriptionFailures(batch, "广告拦截已关闭");
                        subscriptionsChanged();
                        notifyPendingTabs();
                        return;
                    }
                    AdBlockEngine old = engine; engine = prepared; loadedConfigKey = configKey; loadedRulesKey = rulesKey;
                    engineReadyAt = android.os.SystemClock.elapsedRealtime();
                    appliedRevision = generation;
                    autoRecoveryAttempts = 0; nextAutoRecoveryAt = 0;
                    if (old != null) preparation.execute(old::close);
                    long totalRules = prepared.status.optLong("networkRules", 0)
                            + prepared.status.optLong("cosmeticRules", 0)
                            + prepared.status.optLong("scriptletRules", 0);
                    String readyDetail = "规则总数　" + totalRules
                            + "\n加载耗时　" + prepared.lastPrepareMs + " ms";
                    if (batch.failures.isEmpty()) {
                        log.foldedInfo(ModuleLog.Source.ADBLOCK, "engine_ready", "广告规则已就绪", "运行中", readyDetail);
                    } else {
                        logSubscriptionFailures(batch, readyDetail);
                    }
                    status = batch.failures.isEmpty()
                            ? "规则已加载，刷新网页后完整生效"
                            : "已加载可用规则（" + batch.failures.size() + " 个订阅更新失败），刷新网页后生效";
                    subscriptionsChanged();
                    for (Tab tab : tabs) connectIfReady(tab);
                    if (ruleCount() == 0) notifyPendingTabs();
                });
            } catch (Exception | LinkageError failure) {
                if (candidate != null) candidate.close();
                String reason = message(failure);
                main.post(() -> {
                    preparing = false;
                    progress = null;
                    updating = Collections.emptySet();
                    if (closed) return;
                    if (generation != revision) { reload(true); return; }
                    prepareError = reason;
                    if (failure instanceof AdBlockLists.UpdateFailure update) {
                        sourceNotes.put(update.url, "更新失败：" + reason);
                        log.remoteFailure(ModuleLog.Source.ADBLOCK, "订阅更新失败", update.url, update.getCause());
                    } else log.failure(ModuleLog.Source.ADBLOCK, "engine", "规则加载失败", "", failure);
                    status = (engine == null ? "尚未启用过滤：" : "更新失败，保留上一版规则：") + reason;
                    subscriptionsChanged();
                    notifyPendingTabs();
                });
            }
        });
    }
    private void notifyPendingTabs() {
        var listener = sessionReadyListener;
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

    private void logSubscriptionFailures(AdBlockLists.Batch batch, String statusDetail) {
        log.foldedWarn(ModuleLog.Source.ADBLOCK, "partial_sub_fail", "部分订阅更新失败", "已降级",
                "失败订阅数　" + batch.failures.size() + "\n" + String.join("\n", batch.failureDetails)
                        + "\n" + statusDetail);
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
    private void stop(Tab tab) {
        main.removeCallbacks(tab.reconnect);
        tab.startupRetry = tab.startupRetry.finish();
        if (tab.pendingCloseCheck != null) {
            main.removeCallbacks(tab.pendingCloseCheck);
            tab.pendingCloseCheck = null;
        }
        if (tab.session != null) { tab.session.close(); tab.session = null; }
        tab.lastFailure = null;
        tab.retryAfter = 0;
        tab.disconnectStreak = 0;
    }
    private void reconnectWhenDue(Tab tab) {
        long remaining = tab.retryAfter - android.os.SystemClock.elapsedRealtime();
        if (remaining > 0) main.postDelayed(tab.reconnect, remaining);
        else connectIfReady(tab);
    }

    private void connectIfReady(Tab tab) {
        if (closed || tab.session != null || config == null || !config.optBoolean("enabled") || engine == null
                || ruleCount() == 0 || engine.failed || android.os.SystemClock.elapsedRealtime() < tab.retryAfter) return;
        tab.startupRetry = tab.startupRetry.finish();
        try {
            Object contents = tab.contents.get();
            if (contents == null || ChromeHost.destroyed(contents) || ChromeHost.incognito(contents)) return;
            String frameUrl = safeFrameUrl(contents);
            String activeUrl = frameUrl != null ? frameUrl : tab.pendingUrl;
            if (activeUrl != null && SelfTestUrls.reserved(activeUrl)) return;
            if (tab.disconnectStreak > 0 && tabs.size() >= 32 && ScriptBrowser.hiddenTab(contents)) return;
            AdBlockSession session = new AdBlockSession(tab.id, () -> engine, () -> config, log, tab.counts, tab.pageLog, this::saveElement);
            sessions.add(session);
            tab.session = session;
            connections.execute(() -> {
                session.connect(() -> main.post(() -> disconnected(tab, session)));
                if (session.ready || session.closed) main.post(() -> {
                    if (tab.session == session && sessionReadyListener != null) sessionReadyListener.accept(tab.contents.get());
                });
                if (session.startupServiceUnavailable) main.post(() -> disconnected(tab, session));
            });
        } catch (Exception failure) {
            tab.retryAfter = android.os.SystemClock.elapsedRealtime() + 10000;
            tab.lastFailure = message(failure);
        }
    }
    // Preserve the one fast startup retry. Only defer further warnings while Chrome
    // is bringing up its local DevTools socket, never for an established connection.
    static long quietStartupRetryMs(boolean serviceUnavailable, boolean established, boolean retried, long elapsedMs) {
        if (!serviceUnavailable || established || elapsedMs >= 15_000L) return -1;
        if (!retried) return 100L;
        return elapsedMs < 2_000L ? 500L : -1;
    }

    private void removeDestroyedTab(Tab tab) {
        stop(tab);
        tab.pageLog.navigate("", "");
        tabs.remove(tab);
    }

    // Both the socket notification and the watchdog arrive on the main thread. Only
    // the current owner can retire the session and arm the next attempt.
    private void disconnected(Tab tab, AdBlockSession failed) {
        disconnected(tab, failed, false);
    }

    private void disconnected(Tab tab, AdBlockSession failed, boolean rechecked) {
        if (closed || tab.session != failed || !failed.closed || !tabs.contains(tab) || tab.pendingCloseCheck != null) return;
        if (failed.needsTargetRecheck()) {
            Object contents = tab.contents.get();
            boolean destroyed;
            try { destroyed = contents == null || ChromeHost.destroyed(contents); }
            catch (RuntimeException unavailable) { destroyed = false; }
            if (destroyed) {
                removeDestroyedTab(tab);
                return;
            }
            // A dismissed NTP can lose its renderer just before WebContents reports destruction.
            // A surviving tab still needs the usual warning and reconnect.
            if (!rechecked) {
                tab.pendingCloseCheck = () -> {
                    tab.pendingCloseCheck = null;
                    disconnected(tab, failed, true);
                };
                main.postDelayed(tab.pendingCloseCheck, 150);
                return;
            }
        }
        long now = android.os.SystemClock.elapsedRealtime();
        long connectedAt = failed.connectedAt();
        long startupDelay = quietStartupRetryMs(failed.startupServiceUnavailable, connectedAt > 0,
                tab.startupRetry != StartupRetry.AVAILABLE, now - startedAt);
        if (startupDelay >= 0 && tab.lastFailure == null) {
            if (tab.startupRetry == StartupRetry.AVAILABLE) tab.startupRetry = StartupRetry.PENDING;
            scheduleReconnect(tab, now, startupDelay);
            return;
        }
        String reason = failed.failure == null ? "请求连接已释放" : failed.failure;
        if (tab.lastFailure == null) {
            log.foldedWarn(ModuleLog.Source.ADBLOCK, "tab_disconnect", "过滤连接中断", "重连中",
                    "标签页 " + tab.id + "：" + reason);
        }
        tab.lastFailure = reason;
        tab.disconnectStreak = nextDisconnectStreak(tab.disconnectStreak, connectedAt, now);
        long delay = reconnectDelayMs(tab.disconnectStreak, now - startedAt,
                failed.startupServiceUnavailable, connectedAt > 0);
        scheduleReconnect(tab, now, delay);
    }

    private void scheduleReconnect(Tab tab, long now, long delay) {
        tab.session = null;
        tab.retryAfter = now + delay;
        main.removeCallbacks(tab.reconnect);
        reconnectWhenDue(tab);
        // The completion callback for the detached session can no longer notify this tab.
        Object contents = tab.contents.get();
        if (contents != null && tab.session == null && sessionReadyListener != null
                && !tab.startupRetry.canWait(false, now - startedAt)) sessionReadyListener.accept(contents);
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
            boolean enabled = config != null && config.optBoolean("enabled") && engine != null && ruleCount() > 0;
            sessions.removeIf(AdBlockSession::terminated);
            for (Tab tab : new ArrayList<>(tabs)) {
                Object contents = tab.contents.get();
                if (contents == null || ChromeHost.destroyed(contents)) { removeDestroyedTab(tab); continue; }
                String frameUrl = safeFrameUrl(contents);
                String activeUrl = frameUrl != null ? frameUrl : tab.pendingUrl;
                if (!enabled || ChromeHost.incognito(contents) || activeUrl != null && SelfTestUrls.reserved(activeUrl)) {
                    stop(tab); continue;
                }
                if (tab.session != null && tab.session.closed) {
                    disconnected(tab, tab.session);
                    continue;
                }
                if (tab.session != null) {
                    if (tab.session.ready) {
                        if (tab.lastFailure != null) {
                            tab.lastFailure = null;
                            log.diagnostic(ModuleLog.Source.ADBLOCK, "过滤连接已恢复", "", "标签页 " + tab.id);
                        }
                    }
                    tab.session.tick();
                }
                connectIfReady(tab);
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
    public String briefStatus(Resources strings) {
        if (config == null) return strings.getString(R.string.filter_config_unavailable);
        if (!config.optBoolean("enabled")) return strings.getString(R.string.disabled);
        if (preparing) return preparingLabel(strings);
        AdBlockEngine current = engine;
        if (current == null || current.failed) return strings.getString(R.string.filter_not_ready);
        return strings.getString(R.string.filter_running);
    }
    public String tabStatus(Object contents, String site, Resources strings) {
        if (config == null || !config.optBoolean("enabled") || preparing || engine == null || engine.failed) {
            return briefStatus(strings);
        }
        JSONArray disabled = config.optJSONArray("disabledSites");
        for (int i = 0; disabled != null && i < disabled.length(); i++) {
            if (site.equalsIgnoreCase(disabled.optString(i))) return strings.getString(R.string.filter_paused);
        }
        for (Tab tab : tabs) if (contents != null && tab.contents.get() == contents) {
            if (tab.session != null && tab.session.ready) return strings.getString(R.string.filter_active);
            return tab.lastFailure == null ? strings.getString(R.string.filter_connecting) : strings.getString(R.string.filter_reconnecting);
        }
        return strings.getString(R.string.filter_wait);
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
                current == null ? 0 : -1, snapshots);
    }
    public String details() {
        StringBuilder out = new StringBuilder(summary());
        AdBlockEngine current = engine;
        if (current != null) out.append("\n网络规则：").append(current.status.optInt("networkRules"))
                .append("\n外观规则（含过程式和 Scriptlet）：").append(current.status.optInt("cosmeticRules"));
        for (Tab tab : tabs) {
            if (tab.session != null && tab.session.ready)
                out.append("\n标签页 ").append(tab.id).append("：").append(tab.session.cosmeticStatus()).append("；").append(tab.session.scriptletStatus());
            else if (tab.lastFailure != null)
                out.append("\n标签页 ").append(tab.id).append(" 等待重连：").append(tab.lastFailure);
        }
        return out.toString();
    }
}
