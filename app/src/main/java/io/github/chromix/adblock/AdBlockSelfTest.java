// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.adblock;




import io.github.chromix.core.DiagnosticMessages;
import io.github.chromix.script.ScriptSelfTest;
import io.github.chromix.script.ScriptTestServer;
import io.github.chromix.BuildConfig;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.host.ScriptBrowser;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;

/** Explicit diagnostics. All rules, cache, counters and HTTP routes belong to one temporary run. */
public final class AdBlockSelfTest {
    public enum Group {
        ALL(io.github.chromix.R.string.ad_group_all, "全部用例", "all"),
        OFFLINE(io.github.chromix.R.string.ad_group_offline, "订阅、回滚与规则引擎", "offline"),
        WEB_FILTER(io.github.chromix.R.string.ad_group_web_filter, "网页拦截、改写与隐藏", "web_filter"),
        SCRIPTLET_OOPIF(io.github.chromix.R.string.ad_group_scriptlet_oopif, "Scriptlet 与短命框架压测", "scriptlet_oopif");

        public final int title;
        public final String label;
        public final String queryKey;
        Group(int title, String label, String queryKey) { this.title = title; this.label = label; this.queryKey = queryKey; }
    }

    public static final Map<String, String> CASES;
    public static final Map<String, Integer> CASE_TITLES;
    public static final Map<String, Group> CASE_GROUP;
    static {
        Map<String, String> cases = new LinkedHashMap<>();
        Map<String, Integer> titles = new LinkedHashMap<>();
        Map<String, Group> groups = new LinkedHashMap<>();
        Object[][] rows = {
            {"native_bridge", "原生 DevTools 桥接与继承", Group.SCRIPTLET_OOPIF, io.github.chromix.R.string.ad_test_native_bridge},
            {"includes", "订阅条件分支与子列表加载", Group.OFFLINE, io.github.chromix.R.string.ad_test_includes},
            {"origins", "命中规则的订阅来源", Group.OFFLINE, io.github.chromix.R.string.ad_test_origins},
            {"update", "父列表 304 与子列表更新", Group.OFFLINE, io.github.chromix.R.string.ad_test_update},
            {"rollback", "更新失败保留规则与缓存", Group.OFFLINE, io.github.chromix.R.string.ad_test_rollback},
            {"paths", "循环、越界、重定向与深度限制", Group.OFFLINE, io.github.chromix.R.string.ad_test_paths},
            {"offline", "关闭数据库后的离线恢复", Group.OFFLINE, io.github.chromix.R.string.ad_test_offline},
            {"core", "规则匹配与站点例外", Group.OFFLINE, io.github.chromix.R.string.ad_test_core},
            {"connection", "Chrome 实际过滤连接", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_connection},
            {"web_scriptlet_early", "Scriptlet 早期执行与例外", Group.SCRIPTLET_OOPIF, io.github.chromix.R.string.ad_test_web_scriptlet_early},
            {"web_scriptlet_frames", "Scriptlet 同源、跨源与嵌套框架早期执行", Group.SCRIPTLET_OOPIF, io.github.chromix.R.string.ad_test_web_scriptlet_frames},
            {"web_oopif_churn", "短命跨源 iframe 频繁插拔", Group.SCRIPTLET_OOPIF, io.github.chromix.R.string.ad_test_web_oopif_churn},
            {"web_frame_network", "同源、跨源与嵌套框架请求过滤", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_frame_network},
            {"web_frame_cosmetic", "框架静态与动态元素隐藏", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_frame_cosmetic},
            {"web_allow", "网页正常请求与例外放行", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_allow},
            {"web_block", "网页拦截与旧规则移除", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_block},
            {"web_rewrite", "网页请求参数清理", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_rewrite},
            {"web_worker_query", "专用 Worker 请求参数清理", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_worker_query},
            {"web_cosmetic", "静态与动态元素隐藏", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_web_cosmetic},
            {"records", "实际拦截计数与来源记录", Group.WEB_FILTER, io.github.chromix.R.string.ad_test_records},
            {"cleanup", "临时资源清理", Group.ALL, io.github.chromix.R.string.ad_test_cleanup},
            {"external", "其他网页与过滤能力", Group.ALL, io.github.chromix.R.string.ad_test_external}
        };
        for (Object[] row : rows) {
            String id = (String) row[0];
            cases.put(id, (String) row[1]);
            groups.put(id, (Group) row[2]);
            titles.put(id, (Integer) row[3]);
        }
        CASE_TITLES = Collections.unmodifiableMap(titles);
        CASES = Collections.unmodifiableMap(cases);
        CASE_GROUP = Collections.unmodifiableMap(groups);
    }

    private static final List<String> WEB_FILTER_IDS = List.of(
            "web_frame_network", "web_frame_cosmetic", "web_allow", "web_block", "web_rewrite",
            "web_worker_query", "web_cosmetic");
    private static final List<String> WEB_SCRIPTLET_IDS = List.of(
            "web_scriptlet_early", "web_scriptlet_frames", "web_oopif_churn");

    public static Set<Group> groupsForCases(Collection<String> caseIds) {
        EnumSet<Group> selected = EnumSet.noneOf(Group.class);
        if (caseIds != null) for (String id : caseIds) {
            Group g = CASE_GROUP.get(id);
            if (g != null && g != Group.ALL) selected.add(g);
        }
        return selected.isEmpty() ? EnumSet.of(Group.OFFLINE, Group.WEB_FILTER, Group.SCRIPTLET_OOPIF) : selected;
    }

    public static List<String> orderedCaseIds(Map<String, ScriptSelfTest.Result> snapshot) {
        List<String> failed = new ArrayList<>(), rest = new ArrayList<>();
        for (String id : CASES.keySet()) {
            ScriptSelfTest.Result r = snapshot.get(id);
            if (r != null && "failed".equals(r.status)) failed.add(id);
            else rest.add(id);
        }
        failed.addAll(rest);
        return failed;
    }

    private final Context context;
    private final android.content.pm.ApplicationInfo module;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(ReloadWorkers.named("Adblock-selftest"));
    private final Map<String, ScriptSelfTest.Result> results = new LinkedHashMap<>();
    private final List<WeakReference<Runnable>> observers = new ArrayList<>();
    private final List<String> lastJsExceptions = new ArrayList<>();
    private String lastSessionDiag = "";
    private long lastTotalDurationMs = -1L;
    private volatile Run current;
    private boolean closed;
    private volatile int cleanups;
    private String summary, browser = "未知";
    private long startedAt;

    private static final class Run {
        final EnumSet<Group> groups;
        final long startedAtMs = SystemClock.elapsedRealtime();
        final long deadline = startedAtMs + 120000;
        final List<String> jsExceptions = Collections.synchronizedList(new ArrayList<>());
        volatile boolean running = true;
        volatile AdBlockSession session;
        volatile ScriptTestServer server;
        AdBlockTestFixture fixture;
        AdBlockLists lists;
        volatile AdBlockEngine engine;
        JSONObject config;
        File database;
        final AdBlockPageLog pageLog = new AdBlockPageLog();
        AdBlockCounts counts;
        volatile AdBlockCounts.Tab tabCounts;
        WeakReference<Object> contents = new WeakReference<>(null);
        boolean inspecting;
        long reportedAt, connectStartedAt;
        Run(EnumSet<Group> groups) { this.groups = groups; }
        boolean wantOffline() { return groups.contains(Group.OFFLINE); }
        boolean wantWebFilter() { return groups.contains(Group.WEB_FILTER); }
        boolean wantScriptlet() { return groups.contains(Group.SCRIPTLET_OOPIF); }
        boolean wantWeb() { return wantWebFilter() || wantScriptlet(); }
        void recordException(String detail) {
            if (detail == null || detail.isEmpty()) return;
            synchronized (jsExceptions) {
                if (jsExceptions.size() < 12 && !jsExceptions.contains(detail)) jsExceptions.add(detail);
            }
        }
        String exceptionEvidence() {
            synchronized (jsExceptions) {
                if (jsExceptions.isEmpty()) return "";
                return "；JS异常=" + String.join(" | ", jsExceptions.subList(0, Math.min(2, jsExceptions.size())));
            }
        }
        String groupsQuery() {
            if (wantWebFilter() && wantScriptlet()) return "all";
            return wantWebFilter() ? Group.WEB_FILTER.queryKey : Group.SCRIPTLET_OOPIF.queryKey;
        }
    }

    AdBlockSelfTest(Context context, android.content.pm.ApplicationInfo module) {
        this.context = context; this.module = module;
        try { browser = context.getPackageManager().getPackageInfo(ChromixPolicy.PACKAGE, 0).versionName; }
        catch (Exception ignored) { }
        reset(EnumSet.of(Group.OFFLINE, Group.WEB_FILTER, Group.SCRIPTLET_OOPIF), false);
    }

    private void reset(EnumSet<Group> selected, boolean preserveOther) {
        if (!preserveOther) {
            results.clear();
            CASES.keySet().forEach(id -> results.put(id, new ScriptSelfTest.Result("pending", "")));
        }
        boolean wantOffline = selected.contains(Group.OFFLINE);
        boolean wantFilter = selected.contains(Group.WEB_FILTER);
        boolean wantScriptlet = selected.contains(Group.SCRIPTLET_OOPIF);
        boolean wantWeb = wantFilter || wantScriptlet;
        for (String id : CASES.keySet()) {
            if ("external".equals(id)) {
                results.put(id, new ScriptSelfTest.Result("skipped",
                        "专用 Worker 的请求参数清理已有独立用例。其他 Worker 场景、WebSocket 握手、真实订阅服务器、不同网站、首次导航、BFCache、浏览器重启、其他 scriptlet 与弹窗需另行验证。"));
                continue;
            }
            if ("cleanup".equals(id)) {
                results.put(id, new ScriptSelfTest.Result("pending", ""));
                continue;
            }
            boolean active = switch (CASE_GROUP.get(id)) {
                case OFFLINE -> wantOffline;
                case WEB_FILTER -> "connection".equals(id) ? wantWeb : wantFilter;
                case SCRIPTLET_OOPIF -> "native_bridge".equals(id) ? true : wantScriptlet;
                default -> true;
            };
            if (active) {
                results.put(id, new ScriptSelfTest.Result("pending", ""));
            } else if (!preserveOther) {
                results.put(id, new ScriptSelfTest.Result("skipped", "本次分组未包含此项"));
            }
        }
    }

    public boolean busy() { return current != null && current.running || cleanups != 0; }
    public String summary() { return summary == null ? "使用临时订阅和本机网页，不改动现有配置。" : summary; }
    public String summary(android.content.res.Resources strings) {
        return summary == null ? strings.getString(io.github.chromix.R.string.test_idle_ad) : DiagnosticMessages.display(strings, summary);
    }
    public ScriptSelfTest.Result result(String id) { return results.get(id); }
    public List<String> orderedCases() { return orderedCaseIds(results); }
    public boolean hasFailed() { return results.values().stream().anyMatch(r -> "failed".equals(r.status)); }
    public void observe(Runnable callback) { observers.add(new WeakReference<>(callback)); }
    private void changed() {
        observers.removeIf(ref -> ref.get() == null);
        for (WeakReference<Runnable> ref : new ArrayList<>(observers)) {
            Runnable callback = ref.get();
            if (callback != null) try { callback.run(); } catch (RuntimeException ignored) { observers.remove(ref); }
        }
    }
    private void result(Run run, String id, boolean success, String detail, long durationMs) {
        main.post(() -> {
            if (current != run || !run.running) return;
            results.put(id, new ScriptSelfTest.Result(success ? "passed" : "failed", clip(detail), durationMs));
            changed();
        });
    }
    private static String clip(String text) { return text == null ? "" : text.substring(0, Math.min(500, text.length())); }
    private static void check(boolean value, String message) {
        if (!value) throw new IllegalStateException(message);
    }
    private void active(Run run) {
        if (!run.running || current != run || SystemClock.elapsedRealtime() >= run.deadline) throw new CancellationException();
    }

    @FunctionalInterface
    interface StepWork { String run() throws Exception; }

    private boolean runStep(Run run, String id, StepWork work) {
        active(run);
        long t0 = SystemClock.elapsedRealtime();
        try {
            String okMsg = work.run();
            result(run, id, true, okMsg, SystemClock.elapsedRealtime() - t0);
            return true;
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (Exception failure) {
            result(run, id, false, AdBlockService.message(failure), SystemClock.elapsedRealtime() - t0);
            return false;
        }
    }

    public void start(Activity activity) { start(activity, Group.ALL); }

    public void start(Activity activity, Group group) {
        EnumSet<Group> set = group == null || group == Group.ALL
                ? EnumSet.of(Group.OFFLINE, Group.WEB_FILTER, Group.SCRIPTLET_OOPIF)
                : EnumSet.of(group);
        start(activity, set, false);
    }

    public boolean retryFailed(Activity activity) {
        List<String> failedIds = new ArrayList<>();
        results.forEach((id, r) -> { if ("failed".equals(r.status)) failedIds.add(id); });
        if (failedIds.isEmpty()) return false;
        start(activity, EnumSet.copyOf(groupsForCases(failedIds)), true);
        return true;
    }

    void start(Activity activity, Set<Group> selectedGroups, boolean preserveOther) {
        if (closed || busy()) throw new IllegalStateException("请等待当前测试或清理结束");
        EnumSet<Group> selected = selectedGroups == null || selectedGroups.isEmpty() || selectedGroups.contains(Group.ALL)
                ? EnumSet.of(Group.OFFLINE, Group.WEB_FILTER, Group.SCRIPTLET_OOPIF)
                : EnumSet.copyOf(selectedGroups);
        reset(selected, preserveOther);
        startedAt = System.currentTimeMillis();
        lastJsExceptions.clear();
        lastSessionDiag = "";
        lastTotalDurationMs = -1L;
        Run run = new Run(selected); current = run;
        summary = selected.contains(Group.OFFLINE) ? "正在检查临时订阅…" : "正在准备测试规则…";
        changed();
        WeakReference<Activity> owner = new WeakReference<>(activity);
        worker.execute(() -> prepare(run, owner));
        main.postDelayed(() -> poll(run), 300);
    }

    private static OkHttpClient http() {
        return new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .cookieJar(CookieJar.NO_COOKIES).callTimeout(5, TimeUnit.SECONDS).build();
    }
    private AdBlockLists.Batch batch(Run run, boolean refresh) throws Exception {
        active(run);
        return run.lists.prepare(run.config, refresh ? Set.of(run.server.root + "rules/root.txt") : Set.of(),
                () -> run.running && SystemClock.elapsedRealtime() < run.deadline, new AdBlockListDirectives());
    }
    private JSONObject match(Run run, String path) throws Exception {
        return run.engine.match(new JSONObject().put("url", run.server.root + path)
                .put("originURL", run.server.root + "page").put("topURL", run.server.root + "page")
                .put("type", "xmlhttprequest").put("method", "GET"), true).get(5, TimeUnit.SECONDS);
    }

    private void prepare(Run run, WeakReference<Activity> owner) {
        try {
            active(run);
            boolean nativeActive = NativeDevToolsBridge.isActive();
            String nativeState = NativeDevToolsBridge.status();
            result(run, "native_bridge", true,
                    (nativeActive ? "原生 OOPIF 继承桥接已激活（" : "已降级到纯 CDP 路径（") + nativeState + "）", 0L);

            run.fixture = new AdBlockTestFixture(AdBlockEngine.resource("selftest.js"));
            run.server = new ScriptTestServer(run.fixture);
            run.database = new File(context.getNoBackupFilesDir(), "adblock-test-" + UUID.randomUUID() + ".db");
            run.lists = new AdBlockLists(context, http(), run.database.getAbsolutePath());
            run.engine = new AdBlockEngine(module, new AdBlockListDirectives());
            String root = run.server.root, source = root + "rules/root.txt", child = root + "rules/child.txt";
            run.config = AdBlockConfig.defaults().toJson().put("enabled", true).put("subscriptions", new JSONArray()
                    .put(new JSONObject().put("url", source).put("title", "内置测试订阅").put("enabled", true)));

            AdBlockLists.Batch updated = null;
            if (run.wantOffline()) {
                AdBlockLists.Batch[] initialRef = {null};
                boolean initialOk = runStep(run, "includes", () -> {
                    AdBlockLists.Batch initial = batch(run, true);
                    run.engine.prepareDiagnostic(run.config, initial.lists); run.lists.commit(initial);
                    initialRef[0] = initial;
                    check(run.fixture.hits("rules/inactive.txt") == 0
                            && initial.lists.getJSONObject(0).getJSONArray("documents").length() == 1, "条件分支或子列表数量不符");
                    check(match(run, "blocked-v1").optString("action").equals("block"), "子列表规则没有参与实际引擎匹配");
                    return "实际 HTTP、Rust 编译与 SQLite 提交通过；未请求不活动分支。";
                });
                runStep(run, "origins", () -> {
                    check(initialOk, "前置子列表加载未通过");
                    JSONObject origin = match(run, "blocked-v1").getJSONArray("origins").getJSONObject(0);
                    check(source.equals(origin.optString("source")), "订阅来源不符");
                    return "命中规则的订阅来源一致。";
                });

                AdBlockLists.Batch[] updatedRef = {null};
                runStep(run, "update", () -> {
                    run.fixture.mode = AdBlockTestFixture.Mode.UPDATED;
                    AdBlockLists.Batch nextBatch = batch(run, true);
                    AdBlockEngine candidate = new AdBlockEngine(module, new AdBlockListDirectives());
                    try { candidate.prepareDiagnostic(run.config, nextBatch.lists); run.lists.commit(nextBatch); }
                    catch (Exception failure) { candidate.close(); throw failure; }
                    run.engine.close(); run.engine = candidate;
                    updatedRef[0] = nextBatch;
                    check(run.fixture.parent304.get() == 1 && run.fixture.hits("rules/child.txt") == 2
                            && run.fixture.validator("rules/root.txt").equals("\"parent-v1\"")
                            && run.fixture.validator("rules/child.txt").equals("\"child-v1\""), "条件请求头不符");
                    check(match(run, "blocked-v1").optString("action").equals("allow")
                            && match(run, "blocked-v2").optString("action").equals("block"), "子列表更新未替换旧规则");
                    return "父文件 304 后子文件更新；新规则生效，旧规则移除。";
                });
                updated = updatedRef[0];

                Map<String, Long> dates = run.lists.updateDates();
                String snapshot = batch(run, false).lists.toString();
                runStep(run, "rollback", () -> {
                    expectFailure(run, AdBlockTestFixture.Mode.FAILURE);
                    expectFailure(run, AdBlockTestFixture.Mode.HTML);
                    check(dates.equals(run.lists.updateDates()) && snapshot.equals(batch(run, false).lists.toString())
                            && match(run, "blocked-v2").optString("action").equals("block"), "失败后缓存、日期或旧引擎发生变化");
                    return "子文件 HTTP 503 和 HTML 错误页均拒绝；缓存、日期及引擎保持。";
                });
                runStep(run, "paths", () -> {
                    for (AdBlockTestFixture.Mode mode : new AdBlockTestFixture.Mode[]{
                            AdBlockTestFixture.Mode.CYCLE, AdBlockTestFixture.Mode.TRAVERSAL,
                            AdBlockTestFixture.Mode.REDIRECT, AdBlockTestFixture.Mode.DEPTH}) expectFailure(run, mode);
                    check(run.fixture.hits("escape.txt") == 0 && run.fixture.hits("secret.txt") == 0
                            && run.fixture.hits("rules/depth8.txt") == 0, "越界地址或超深文件已被请求");
                    check(dates.equals(run.lists.updateDates()) && snapshot.equals(batch(run, false).lists.toString()), "拒绝的订阅改写了缓存");
                    return "循环、越目录、越界重定向和超过 8 层的 include 已拒绝。";
                });
                runStep(run, "offline", () -> {
                    int parentHits = run.fixture.hits("rules/root.txt"), childHits = run.fixture.hits("rules/child.txt");
                    run.lists.close(); run.lists = new AdBlockLists(context, http(), run.database.getAbsolutePath());
                    check(snapshot.equals(batch(run, false).lists.toString()) && dates.equals(run.lists.updateDates())
                            && parentHits == run.fixture.hits("rules/root.txt") && childHits == run.fixture.hits("rules/child.txt"),
                            "重新打开数据库未完整恢复，或产生了网络请求");
                    return "关闭并重新打开独立 SQLite，完整恢复且无网络请求。";
                });
                AdBlockLists.Batch coreBatch = updated != null ? updated : batch(run, false);
                runStep(run, "core", () -> {
                    check(match(run, "exception").optString("action").equals("allow"), "网络例外未生效");
                    check(match(run, "allowed").optString("action").equals("allow"), "普通请求被误拦截");
                    JSONObject exceptConfig = new JSONObject(run.config.toString()).put("disabledSites", new JSONArray().put("127.0.0.1"));
                    try (AdBlockEngine exceptEngine = new AdBlockEngine(module, new AdBlockListDirectives())) {
                        exceptEngine.prepareDiagnostic(exceptConfig, coreBatch.lists);
                        JSONObject decision = exceptEngine.match(new JSONObject().put("url", root + "blocked-v2")
                                .put("originURL", root + "page").put("topURL", root + "page").put("type", "xmlhttprequest"), true)
                                .get(5, TimeUnit.SECONDS);
                        check(decision.optString("reason").equals("site-exception"), "站点例外未生效");
                    }
                    return "正常请求、规则例外和站点例外匹配通过；此项不代表网页入口已验证。";
                });
            }

            if (!run.wantWeb()) {
                main.post(() -> finish(run, "测试完成", false));
                return;
            }

            // Ensure the UPDATED rule set is loaded before opening the Chrome test page.
            run.fixture.mode = AdBlockTestFixture.Mode.UPDATED;
            if (updated == null) {
                AdBlockLists.Batch webBatch = batch(run, true);
                run.engine.close();
                run.engine = new AdBlockEngine(module, new AdBlockListDirectives());
                run.engine.prepareDiagnostic(run.config, webBatch.lists);
                run.lists.commit(webBatch);
            }
            active(run);
            run.counts = new AdBlockCounts(new AdBlockCounts.Store() {
                long total;
                public long add(long delta) { return total += delta; }
                public void close() { }
            }, ignored -> {});
            run.tabCounts = run.counts.new Tab();
            String pageUrl = root + "page?groups=" + run.groupsQuery();
            main.post(() -> {
                if (current != run || !run.running) return;
                Activity activity = owner.get();
                if (activity == null || activity.isFinishing() || activity.isDestroyed()) { finish(run, "启动页面已关闭", true); return; }
                try {
                    run.connectStartedAt = SystemClock.elapsedRealtime();
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl))
                            .setPackage(ChromixPolicy.PACKAGE).putExtra("create_new_tab", true));
                    summary = "正在检查 Chrome 网页，请保持测试标签页在前台。"; changed();
                } catch (RuntimeException failure) { finish(run, "无法打开测试页：" + AdBlockService.message(failure), false); }
            });
        } catch (CancellationException cancelled) {
            // Cancelled cleanly.
        } catch (Exception failure) {
            main.post(() -> finish(run, "测试中断：" + AdBlockService.message(failure), false));
        }
    }

    private void expectFailure(Run run, AdBlockTestFixture.Mode mode) throws Exception {
        run.fixture.mode = mode;
        try { batch(run, true); throw new IllegalStateException("未拒绝测试输入：" + mode); }
        catch (AdBlockLists.UpdateFailure expected) {
            check(expected.url.equals(run.server.root + "rules/root.txt"), "错误未归属顶层订阅");
            String message = AdBlockService.message(expected);
            String expectedText = switch (mode) {
                case FAILURE -> "503"; case HTML -> "规则文本"; case CYCLE -> "循环";
                case TRAVERSAL -> "Invalid relative include"; case REDIRECT -> "origin or directory"; case DEPTH -> "8";
                default -> throw new IllegalArgumentException("Unexpected fixture mode");
            };
            check(message.contains(expectedText), "失败原因与测试目标不符：" + message);
        }
    }

    void observe(Object contents) {
        Run run = current;
        if (run == null || !run.running || run.tabCounts == null || run.session != null) return;
        try {
            if (contents == null || ChromeHost.destroyed(contents) || ChromeHost.incognito(contents)) return;
            Object frame = ChromeHost.mainFrame(contents);
            if (frame == null || !run.server.owns(ChromeHost.frameUrl(frame))) return;
            Object tab = ScriptBrowser.findTab(contents);
            if (tab == null) return;
            run.contents = new WeakReference<>(contents);
            AdBlockSession session = new AdBlockSession(ChromeHost.tabId(tab), () -> run.engine, () -> run.config,
                    new ModuleLog(), run.tabCounts, run.pageLog,
                    (url, selector, active) -> {
                        CompletableFuture<JSONObject> denied = new CompletableFuture<>();
                        denied.completeExceptionally(new IllegalStateException("测试不保存规则"));
                        return denied;
                    },
                    run.server.root);
            session.diagnosticListener = run::recordException;
            run.session = session;
            worker.execute(session::connect);
        } catch (Exception failure) { finish(run, "连接测试页失败：" + AdBlockService.message(failure), false); }
    }

    private void poll(Run run) {
        if (current != run || !run.running) return;
        try {
            if (SystemClock.elapsedRealtime() >= run.deadline) { finish(run, "测试超时，未完成项已标为失败", false); return; }
            Object contents = run.contents.get();
            if (contents != null) {
                Object frame = ChromeHost.destroyed(contents) ? null : ChromeHost.mainFrame(contents);
                if (frame == null || !run.server.owns(ChromeHost.frameUrl(frame))) { finish(run, "测试标签页已关闭或离开", true); return; }
            }
            AdBlockSession session = run.session;
            if (session != null) {
                if (session.closed) { finish(run, "过滤连接已断开：" + session.failure + run.exceptionEvidence(), false); return; }
                session.tick();
                if (session.ready) {
                    if (session.scriptletsFailed()) { finish(run, session.scriptletStatus() + run.exceptionEvidence(), false); return; }
                    if (!run.fixture.ready && session.scriptletsReady()) {
                        run.fixture.ready = true;
                        long connectMs = run.connectStartedAt > 0 ? SystemClock.elapsedRealtime() - run.connectStartedAt : -1L;
                        result(run, "connection", true, "已在实际 Chrome 标签页连接 Fetch；网页检查从确认连接后开始。", connectMs);
                    }
                    if (!run.inspecting) {
                        run.inspecting = true;
                        session.inspectTestPage(run.server.root).whenComplete((response, error) -> main.post(() -> {
                            run.inspecting = false;
                            if (current != run || !run.running) return;
                            if (error != null) { finish(run, "读取网页结果失败：" + AdBlockService.message(error), false); return; }
                            JSONObject remote = response.optJSONObject("result");
                            JSONObject report = remote == null ? null : remote.optJSONObject("value");
                            if (report != null && run.server.root.equals(report.optString("root")) && report.optBoolean("done"))
                                webResults(run, report);
                        }));
                    }
                }
            }
        } catch (Exception failure) { finish(run, "测试巡检失败：" + AdBlockService.message(failure), false); return; }
        main.postDelayed(() -> poll(run), 300);
    }

    private void webResults(Run run, JSONObject report) {
        if (run.reportedAt == 0) run.reportedAt = SystemClock.elapsedRealtime();
        JSONObject web = report.optJSONObject("results");
        List<String> expectedWeb = new ArrayList<>();
        if (run.wantScriptlet()) expectedWeb.addAll(WEB_SCRIPTLET_IDS);
        if (run.wantWebFilter()) expectedWeb.addAll(WEB_FILTER_IDS);
        for (String id : expectedWeb) {
            JSONObject row = web == null ? null : web.optJSONObject(id);
            boolean ok = row != null && Boolean.TRUE.equals(row.opt("ok"));
            long durationMs = row == null ? -1L : row.optLong("durationMs", -1L);
            String detail = row == null ? report.optString("fatal", "未收到本项结果") : row.optString("message");
            if (id.equals("web_scriptlet_frames")) ok &= run.fixture.hits("scriptlet-frame") == 3;
            if (id.equals("web_frame_network")) ok &= run.fixture.hits("filter-frame") == 3
                    && run.fixture.hits("frame-allowed") == 3 && run.fixture.hits("frame-exception") == 3
                    && run.fixture.hits("frame-blocked") == 0;
            if (id.equals("web_block")) ok &= run.fixture.hits("blocked-v2") == 0 && run.fixture.hits("blocked-v1") == 1;
            if (id.equals("web_allow")) ok &= run.fixture.hits("allowed") == 1 && run.fixture.hits("exception") == 1;
            if (id.equals("web_worker_query")) ok &= run.fixture.hits("worker-query") == 1;
            if (!ok && detail.equals("通过")) detail = "网页结果与本机服务器请求记录不一致";
            if (!ok) detail += run.exceptionEvidence();
            results.put(id, new ScriptSelfTest.Result(ok ? "passed" : "failed", clip(detail), durationMs));
        }
        if (run.wantWebFilter()) {
            AdBlockPageLog.Snapshot page = run.pageLog.snapshot();
            AdBlockSelfTestRecords.Check records = AdBlockSelfTestRecords.inspect(run.tabCounts.blocked(), page, run.server.root);
            boolean recorded = records.passed();
            // CDP acknowledgment can arrive just after the page promise. Poll until it has caught up.
            if (!recorded && result("web_block").status.equals("passed") && result("web_frame_network").status.equals("passed")
                    && run.tabCounts.blocked() < 4 && SystemClock.elapsedRealtime() - run.reportedAt < 2000) return;
            results.put("records", new ScriptSelfTest.Result(recorded ? "passed" : "failed", records.detail(), -1L));
        }
        finish(run, "测试完成", false);
    }

    public void cancel() { Run run = current; if (run != null && run.running) finish(run, "测试已停止", true); }

    private void finish(Run run, String reason, boolean cancelled) {
        if (current != run || !run.running) return;
        cleanups++; run.running = false;
        lastTotalDurationMs = SystemClock.elapsedRealtime() - run.startedAtMs;
        synchronized (run.jsExceptions) {
            lastJsExceptions.clear();
            lastJsExceptions.addAll(run.jsExceptions);
        }
        AdBlockSession activeSession = run.session;
        if (activeSession != null) {
            lastSessionDiag = activeSession.diagnosticSummary();
            activeSession.diagnosticListener = null;
            activeSession.close();
        }
        for (String id : CASES.keySet()) if (!id.equals("cleanup") && result(id).status.equals("pending"))
            results.put(id, new ScriptSelfTest.Result(cancelled ? "cancelled" : "failed", reason));
        summary = reason + "，正在清理临时资源…"; changed();
        worker.execute(() -> {
            long t0 = SystemClock.elapsedRealtime();
            String failure = "";
            List<AutoCloseable> resources = new ArrayList<>();
            resources.add(() -> { if (run.session != null) { run.session.close(); run.session.awaitClosed();
                check(run.session.failure == null, "过滤连接未正常释放：" + run.session.failure); } });
            if (run.server != null) resources.add(run.server);
            if (run.counts != null) resources.add(run.counts);
            if (run.engine != null) resources.add(run.engine);
            if (run.lists != null) resources.add(run.lists);
            resources.add(() -> {
                if (run.database != null && run.database.exists())
                    check(android.database.sqlite.SQLiteDatabase.deleteDatabase(run.database), "临时数据库删除失败");
            });
            for (AutoCloseable resource : resources) {
                try { resource.close(); }
                catch (Exception error) { if (failure.isEmpty()) failure = AdBlockService.message(error); }
            }
            String detail = failure;
            long cleanupMs = SystemClock.elapsedRealtime() - t0;
            main.post(() -> {
                cleanups--;
                if (current != run) return;
                results.put("cleanup", new ScriptSelfTest.Result(detail.isEmpty() ? "passed" : "failed",
                        detail.isEmpty() ? "过滤连接、监听端口与临时数据库已释放。" : detail, cleanupMs));
                summary = reason + " · " + count("passed") + " 项通过，" + count("failed") + " 项失败，"
                        + count("skipped") + " 项跳过" + (cancelled ? "，" + count("cancelled") + " 项停止" : "")
                        + (lastTotalDurationMs >= 0 ? "（" + formatSeconds(lastTotalDurationMs) + "）" : "");
                changed();
            });
        });
    }

    private static String formatSeconds(long ms) {
        return ms < 1000 ? ms + " ms" : String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
    }

    private long count(String state) { return results.values().stream().filter(r -> r.status.equals(state)).count(); }

    public String report() { return report(false); }

    public String report(boolean failuresOnly) { return report(null, failuresOnly); }

    public String report(android.content.res.Resources strings, boolean failuresOnly) {
        String abi = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown";
        Map<String, String> titles = new LinkedHashMap<>();
        CASE_TITLES.forEach((id, title) -> titles.put(id, strings == null ? CASES.get(id) : strings.getString(title)));
        return formatReport(strings, strings == null ? "Chrome 广告拦截自动测试" : strings.getString(io.github.chromix.R.string.adblock_tests), BuildConfig.VERSION_NAME, browser, abi,
                (strings == null ? (NativeDevToolsBridge.isActive() ? "已激活" : "降级/未激活") : strings.getString(
                        NativeDevToolsBridge.isActive() ? io.github.chromix.R.string.report_bridge_active : io.github.chromix.R.string.report_bridge_off)) + " (" + DiagnosticMessages.display(strings, NativeDevToolsBridge.status()) + ")",
                startedAt, lastTotalDurationMs, strings == null ? summary() : summary(strings), titles, results, lastSessionDiag, lastJsExceptions, failuresOnly);
    }

    public static String formatReport(String title, String version, String browser, String abi, String bridge,
                               long startedAt, long totalDurationMs, String summary,
                               Map<String, String> cases, Map<String, ScriptSelfTest.Result> results,
                               String sessionDiag, List<String> jsExceptions, boolean failuresOnly) {
        return formatReport(null, title, version, browser, abi, bridge, startedAt, totalDurationMs, summary, cases, results, sessionDiag, jsExceptions, failuresOnly);
    }

    public static String formatReport(android.content.res.Resources strings, String title, String version, String browser, String abi, String bridge,
                               long startedAt, long totalDurationMs, String summary,
                               Map<String, String> cases, Map<String, ScriptSelfTest.Result> results,
                               String sessionDiag, List<String> jsExceptions, boolean failuresOnly) {
        StringBuilder text = new StringBuilder(title)
                .append((strings == null ? "\n模块：" : "\n" + strings.getString(io.github.chromix.R.string.report_module) + ": ")).append(version)
                .append("\nChrome：").append(DiagnosticMessages.display(strings, browser)).append(" (").append(abi).append(')')
                .append((strings == null ? "\n原生桥接：" : "\n" + strings.getString(io.github.chromix.R.string.report_bridge) + ": ")).append(bridge)
                .append((strings == null ? "\n时间：" : "\n" + strings.getString(io.github.chromix.R.string.report_time) + ": ")).append(startedAt == 0 ? (strings == null ? "尚未运行" : strings.getString(io.github.chromix.R.string.report_never))
                        : new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(startedAt)));
        if (totalDurationMs >= 0) text.append((strings == null ? "\n耗时：" : "\n" + strings.getString(io.github.chromix.R.string.report_duration) + ": ")).append(formatSeconds(totalDurationMs));
        text.append('\n').append(summary).append('\n');

        List<String> ordered = new ArrayList<>();
        List<String> failed = new ArrayList<>(), others = new ArrayList<>();
        for (String id : cases.keySet()) {
            ScriptSelfTest.Result r = results.get(id);
            if (r != null && "failed".equals(r.status)) failed.add(id);
            else others.add(id);
        }
        ordered.addAll(failed);
        if (!failuresOnly) ordered.addAll(others);
        if (failuresOnly && failed.isEmpty()) {
            text.append((strings == null ? "\n（无失败项）" : "\n" + strings.getString(io.github.chromix.R.string.no_failures)));
        } else {
            for (String id : ordered) {
                ScriptSelfTest.Result r = results.get(id);
                if (r == null) continue;
                text.append('\n').append(strings == null ? r.labelWithDuration() : r.labelWithDuration(strings)).append(" · ").append(cases.get(id));
                if (!r.detail.isEmpty()) text.append("\n  ").append(DiagnosticMessages.display(strings, r.detail));
            }
        }
        if ((sessionDiag != null && !sessionDiag.isEmpty()) || (jsExceptions != null && !jsExceptions.isEmpty())) {
            text.append((strings == null ? "\n\n诊断快照：" : "\n\n" + strings.getString(io.github.chromix.R.string.report_diag) + ": "));
            if (sessionDiag != null && !sessionDiag.isEmpty()) text.append("\n  ").append(DiagnosticMessages.display(strings, sessionDiag));
            if (jsExceptions != null && !jsExceptions.isEmpty()) {
                for (String ex : jsExceptions) text.append((strings == null ? "\n  JS异常：" : "\n  " + strings.getString(io.github.chromix.R.string.report_exception) + ": ")).append(ex);
            }
        }
        return text.toString();
    }

    void awaitClosed() {
        boolean interrupted = false;
        try {
            while (!worker.isTerminated()) {
                try { worker.awaitTermination(1, TimeUnit.SECONDS); }
                catch (InterruptedException ignored) { interrupted = true; }
            }
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    void close() { if (closed) return; closed = true; cancel(); worker.shutdown(); observers.clear(); }
}
