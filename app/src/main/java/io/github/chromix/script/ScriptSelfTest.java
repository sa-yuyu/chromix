package io.github.chromix.script;

import io.github.chromix.selftest.SelfTestServer;
import io.github.chromix.selftest.SelfTestResult;
import io.github.chromix.selftest.SelfTestReport;
import io.github.chromix.core.SelfTestUrls;

import io.github.chromix.core.DiagnosticMessages;
import io.github.chromix.BuildConfig;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.NativeDevToolsBridge;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.core.ReloadWorkers;
import android.app.Activity;
import android.app.Application;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Explicit, local diagnostics using the production engine and a separate in-memory store. */
public final class ScriptSelfTest {
    public enum Group {
        ALL(io.github.chromix.R.string.script_group_all, "全部用例", "all"),
        CORE(io.github.chromix.R.string.script_group_core, "基础注入、Page 与 CSP", "core"),
        FRAMES(io.github.chromix.R.string.script_group_frames, "跨源、嵌套与短命框架", "frames"),
        STORAGE_NET(io.github.chromix.R.string.script_group_storage_net, "存储、Cookie 与网络", "storage_net"),
        LIFECYCLE(io.github.chromix.R.string.script_group_lifecycle, "BFCache 与页面生命周期", "lifecycle");

        public final int title;
        public final String label;
        final String key;
        Group(int title, String label, String key) { this.title = title; this.label = label; this.key = key; }
    }

    public static Group parseGroup(String value) {
        if (value == null || value.isEmpty()) return Group.ALL;
        String needle = value.trim().toLowerCase(Locale.ROOT);
        for (Group g : Group.values()) {
            if (g.key.equals(needle) || g.name().toLowerCase(Locale.ROOT).equals(needle)) return g;
        }
        throw new IllegalArgumentException("Unknown script selftest group: " + value);
    }

    public static final Map<String, String> CASES;
    public static final Map<String, Integer> CASE_TITLES;
    static final Map<String, Group> CASE_GROUP;
    static {
        Map<String, String> result = new LinkedHashMap<>();
        Map<String, Integer> titles = new LinkedHashMap<>();
        Map<String, Group> groups = new LinkedHashMap<>();
        Object[][] names = {
            {"native_bridge", "原生 DevTools 桥接状态", Group.CORE, io.github.chromix.R.string.script_test_native_bridge},
            {"inject", "Chrome 注入与原生通信", Group.CORE, io.github.chromix.R.string.script_test_inject},
            {"early_content", "document-start 隔离环境", Group.CORE, io.github.chromix.R.string.script_test_early_content},
            {"early_page", "document-start 与 unsafeWindow", Group.CORE, io.github.chromix.R.string.script_test_early_page},
            {"auto_page", "auto 页面环境选择", Group.CORE, io.github.chromix.R.string.script_test_auto_page},
            {"body_content", "document-body 隔离环境", Group.CORE, io.github.chromix.R.string.script_test_body_content},
            {"body_page", "document-body 页面环境", Group.CORE, io.github.chromix.R.string.script_test_body_page},
            {"await_content", "顶层 await 隔离环境与 GM 往返", Group.CORE, io.github.chromix.R.string.script_test_await_content},
            {"await_page", "顶层 await 页面环境与依赖顺序", Group.CORE, io.github.chromix.R.string.script_test_await_page},
            {"csp_content", "严格 CSP 隔离环境", Group.CORE, io.github.chromix.R.string.script_test_csp_content},
            {"csp_page", "严格 CSP 页面环境", Group.CORE, io.github.chromix.R.string.script_test_csp_page},
            {"csp_auto", "严格 CSP auto 环境", Group.CORE, io.github.chromix.R.string.script_test_csp_auto},
            {"info", "GM_info 浏览器与脚本信息", Group.CORE, io.github.chromix.R.string.script_test_info},
            {"dom", "添加元素与样式", Group.CORE, io.github.chromix.R.string.script_test_dom},
            {"iframe_same", "同源 iframe 与独立通信", Group.FRAMES, io.github.chromix.R.string.script_test_iframe_same},
            {"iframe_cross", "跨源 iframe 与独立通信", Group.FRAMES, io.github.chromix.R.string.script_test_iframe_cross},
            {"iframe_nested", "嵌套 iframe", Group.FRAMES, io.github.chromix.R.string.script_test_iframe_nested},
            {"iframe_noframes", "@noframes 排除子框架", Group.FRAMES, io.github.chromix.R.string.script_test_iframe_noframes},
            {"iframe_menu", "多框架菜单路由", Group.FRAMES, io.github.chromix.R.string.script_test_iframe_menu},
            {"iframe_churn", "短命跨源 iframe 频繁插拔", Group.FRAMES, io.github.chromix.R.string.script_test_iframe_churn},
            {"storage", "存储读写、复制与删除", Group.STORAGE_NET, io.github.chromix.R.string.script_test_storage},
            {"storage_numbers", "特殊数值存储", Group.STORAGE_NET, io.github.chromix.R.string.script_test_storage_numbers},
            {"batch", "批量存储接口", Group.STORAGE_NET, io.github.chromix.R.string.script_test_batch},
            {"listener", "值变化监听与注销", Group.STORAGE_NET, io.github.chromix.R.string.script_test_listener},
            {"resources", "依赖、资源与资源 URL", Group.STORAGE_NET, io.github.chromix.R.string.script_test_resources},
            {"menu", "菜单注册与原生回调", Group.STORAGE_NET, io.github.chromix.R.string.script_test_menu},
            {"storage_capacity", "大容量存储与多键写入", Group.STORAGE_NET, io.github.chromix.R.string.script_test_storage_capacity},
            {"capacity_restore", "大容量存储刷新后读取", Group.STORAGE_NET, io.github.chromix.R.string.script_test_capacity_restore},
            {"tabdata", "标签页数据", Group.STORAGE_NET, io.github.chromix.R.string.script_test_tabdata},
            {"cookie_modern", "Cookie Promise 读写与删除", Group.STORAGE_NET, io.github.chromix.R.string.script_test_cookie_modern},
            {"cookie_legacy", "Cookie 传统回调与参数快照", Group.STORAGE_NET, io.github.chromix.R.string.script_test_cookie_legacy},
            {"cookie_scope", "Cookie 范围与默认权限", Group.STORAGE_NET, io.github.chromix.R.string.script_test_cookie_scope},
            {"download_blob", "Blob 分块与对象地址下载", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_blob},
            {"download_data", "data 地址下载", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_data},
            {"download_http", "HTTP 文件下载", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_http},
            {"download_abort", "下载取消与结束回调", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_abort},
            {"download_saveas", "选择下载保存位置", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_saveas},
            {"download_saveas_cancel", "取消保存位置选择", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_saveas_cancel},
            {"download_files", "下载文件内容与清理", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_files},
            {"download_capacity", "超过 32 MiB 的文件下载", Group.STORAGE_NET, io.github.chromix.R.string.script_test_download_capacity},
            {"xhr_capacity", "大请求正文与分块响应", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_capacity},
            {"xhr_json", "跨主机 JSON 请求", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_json},
            {"xhr_post", "PATCH 与中文正文", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_post},
            {"xhr_identity", "浏览器请求标识与自定义方法", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_identity},
            {"xhr_stream_body", "流式请求正文与取消", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_stream_body},
            {"xhr_legacy", "传统网络回调", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_legacy},
            {"xhr_options", "请求参数与回调快照", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_options},
            {"xhr_document", "XML 与文档响应", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_document},
            {"xhr_error", "HTTP 错误状态", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_error},
            {"xhr_abort", "请求取消", Group.STORAGE_NET, io.github.chromix.R.string.script_test_xhr_abort},
            {"bfcache", "BFCache 返回后的原生通信", Group.LIFECYCLE, io.github.chromix.R.string.script_test_bfcache},
            {"urlchange", "同文档网址变化", Group.LIFECYCLE, io.github.chromix.R.string.script_test_urlchange},
            {"reload", "自动刷新后的数据保留", Group.LIFECYCLE, io.github.chromix.R.string.script_test_reload},
            {"matching", "网址匹配与自定义排除", Group.STORAGE_NET, io.github.chromix.R.string.script_test_matching},
            {"backup", "独立测试数据备份与恢复", Group.STORAGE_NET, io.github.chromix.R.string.script_test_backup},
            {"tabs_lifecycle", "标签页打开与关闭回调", Group.STORAGE_NET, io.github.chromix.R.string.script_test_tabs_lifecycle},
            {"notifications", "通知显示、替换、移除与超时", Group.STORAGE_NET, io.github.chromix.R.string.script_test_notifications},
            {"notification_click", "通知点击与完成回调", Group.STORAGE_NET, io.github.chromix.R.string.script_test_notification_click},
            {"notification_leave", "刷新后的通知清理", Group.STORAGE_NET, io.github.chromix.R.string.script_test_notification_leave},
            {"clipboard", "系统剪贴板", Group.STORAGE_NET, io.github.chromix.R.string.script_test_clipboard},
            {"gm_log", "GM 日志与原生记录", Group.STORAGE_NET, io.github.chromix.R.string.script_test_gm_log},
            {"external", "其他兼容性", Group.ALL, io.github.chromix.R.string.script_test_external}
        };
        for (Object[] entry : names) {
            String id = (String) entry[0];
            result.put(id, (String) entry[1]);
            groups.put(id, (Group) entry[2]);
            titles.put(id, (Integer) entry[3]);
        }
        CASE_TITLES = Collections.unmodifiableMap(titles);
        CASES = Collections.unmodifiableMap(result);
        CASE_GROUP = Collections.unmodifiableMap(groups);
    }

    private static final Set<String> SYSTEM_CASES = Set.of("notifications", "notification_click", "notification_leave", "clipboard");
    private static final Set<String> HEAVY_CASES = Set.of("storage_capacity", "capacity_restore", "download_capacity", "xhr_capacity");
    private static final Map<String, String> UNCOVERED = Map.of(
            "external", "下载超时/离页/撤权、Cookie 完整权限与浏览器配置隔离、跨标签页同步、auto 回退、跨站 BFCache/前进恢复、CSP 下的样式/脚本元素及浏览器重启需另行验证。");

    static Set<Group> groupsForCases(Collection<String> caseIds) {
        EnumSet<Group> selected = EnumSet.noneOf(Group.class);
        if (caseIds != null) for (String id : caseIds) {
            Group g = CASE_GROUP.get(id);
            if (g != null && g != Group.ALL) selected.add(g);
        }
        return selected.isEmpty() ? EnumSet.of(Group.CORE, Group.FRAMES, Group.STORAGE_NET, Group.LIFECYCLE) : selected;
    }

    static List<String> orderedCaseIds(Map<String, SelfTestResult> snapshot) {
        List<String> failed = new ArrayList<>(), rest = new ArrayList<>();
        for (String id : CASES.keySet()) {
            SelfTestResult r = snapshot.get(id);
            if (r != null && "failed".equals(r.status)) failed.add(id);
            else rest.add(id);
        }
        failed.addAll(rest);
        return failed;
    }

    private final Application application;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService preparation = Executors.newSingleThreadExecutor(ReloadWorkers.named("Script-selftest"));
    private final List<WeakReference<Runnable>> observers = new ArrayList<>();
    private final Map<String, SelfTestResult> results = new LinkedHashMap<>();
    private final List<String> lastJsExceptions = new ArrayList<>();
    private String lastDiagSummary = "";
    private long lastTotalDurationMs = -1L;
    private Run current;
    private int preparations;
    private String summary;
    private volatile String pendingLaunchUrl;
    private String browser = "未知";
    private long startedAt;
    private boolean includeSavePicker, includeSystem, includeHeavy;

    private static final class Run {
        final EnumSet<Group> groups;
        final boolean savePicker, system, heavy;
        final long startedAtMs = SystemClock.elapsedRealtime();
        final List<String> jsExceptions = Collections.synchronizedList(new ArrayList<>());
        ScriptBrowserDiagnostics browser;
        final long deadline;
        long reportRevision = -1;
        JSONObject reportValues;
        boolean running = true, menuSent, inspecting;
        boolean checkingDownloads, downloadsChecked;
        ScriptDownloadDiagnostics downloads;
        long completedAt, historyStartedAt;
        ScriptStore store;
        ScriptEngine engine;
        SelfTestServer server;
        String scriptId, contentId, pageId, autoId, frameId, noframesId;
        final ScriptFrameTestStage frameStage = new ScriptFrameTestStage();
        final Map<String, String> frameMenusSent = new HashMap<>();
        final Map<String, String> executionScripts = new LinkedHashMap<>();
        WeakReference<Object> contents = new WeakReference<>(null);
        Run(EnumSet<Group> groups, boolean savePicker, boolean system, boolean heavy) {
            this.groups = groups;
            this.savePicker = savePicker; this.system = system; this.heavy = heavy;
            deadline = startedAtMs + (savePicker || system || heavy ? 600000 : 180000);
        }
        boolean wantCore() { return groups.contains(Group.CORE); }
        boolean wantFrames() { return groups.contains(Group.FRAMES); }
        boolean wantStorageNet() { return groups.contains(Group.STORAGE_NET); }
        boolean wantLifecycle() { return groups.contains(Group.LIFECYCLE); }
        JSONArray groupsJson() {
            JSONArray out = new JSONArray();
            if (wantCore() && wantFrames() && wantStorageNet() && wantLifecycle()) {
                out.put("all");
                return out;
            }
            for (Group g : groups) out.put(g.key);
            return out;
        }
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
    }

    public ScriptSelfTest(Application application) {
        this.application = application;
        reset(EnumSet.of(Group.CORE, Group.FRAMES, Group.STORAGE_NET, Group.LIFECYCLE), false);
        try { browser = application.getPackageManager().getPackageInfo(application.getPackageName(), 0).versionName; }
        catch (Exception ignored) { }
    }

    private void reset(EnumSet<Group> selected, boolean preserveOther) {
        if (!preserveOther) {
            results.clear();
            for (String id : CASES.keySet()) results.put(id, new SelfTestResult("pending", ""));
        }
        for (String id : CASES.keySet()) {
            if (UNCOVERED.containsKey(id)) {
                results.put(id, new SelfTestResult("skipped", UNCOVERED.get(id)));
                continue;
            }
            Group group = CASE_GROUP.get(id);
            boolean inGroup = group == Group.ALL || selected.contains(group) || "native_bridge".equals(id) || "inject".equals(id);
            if (!inGroup) {
                if (!preserveOther) results.put(id, new SelfTestResult("skipped", "本次分组未包含此项"));
                continue;
            }
            if (SYSTEM_CASES.contains(id) && !includeSystem) {
                results.put(id, new SelfTestResult("skipped", "开启“包含系统交互”后运行；通知需授权并手动点击，剪贴板会临时写入测试内容。"));
            } else if (("download_saveas".equals(id) || "download_saveas_cancel".equals(id)) && !includeSavePicker) {
                results.put(id, new SelfTestResult("skipped", "开启“包含保存位置选择”后运行；需要手动操作文件选择器。"));
            } else if (HEAVY_CASES.contains(id) && !includeHeavy) {
                results.put(id, new SelfTestResult("skipped", "开启“包含大容量压测”后运行；默认跳过以加快日常回归。"));
            } else {
                results.put(id, new SelfTestResult("pending", ""));
            }
        }
    }

    public void notificationIntent(Intent intent) {
        Run run = current;
        if (run != null && run.running && run.engine != null) run.engine.notificationIntent(intent);
    }
    public boolean includeSystem() { return includeSystem; }
    public void includeSystem(boolean enabled) {
        if (running()) throw new IllegalStateException("请先停止当前测试");
        includeSystem = enabled;
    }
    public boolean includeSavePicker() { return includeSavePicker; }
    public void includeSavePicker(boolean enabled) {
        if (running()) throw new IllegalStateException("请先停止当前测试");
        includeSavePicker = enabled;
    }
    public boolean includeHeavy() { return includeHeavy; }
    public void includeHeavy(boolean enabled) {
        if (running()) throw new IllegalStateException("请先停止当前测试");
        includeHeavy = enabled;
    }
    public boolean running() { return current != null && current.running; }
    public String summary() { return summary == null ? "点击运行后自动打开测试标签页，无需安装测试脚本。" : summary; }
    public String summary(android.content.res.Resources strings) {
        return summary == null ? strings.getString(io.github.chromix.R.string.test_idle_script) : DiagnosticMessages.display(strings, summary);
    }
    public SelfTestResult result(String id) { return results.get(id); }
    public List<String> orderedCases() { return orderedCaseIds(results); }
    public boolean hasFailed() { return results.values().stream().anyMatch(r -> "failed".equals(r.status)); }
    public void observe(Runnable observer) { observers.add(new WeakReference<>(observer)); }
    private void changed() {
        observers.removeIf(reference -> reference.get() == null);
        for (WeakReference<Runnable> reference : new ArrayList<>(observers)) {
            Runnable observer = reference.get();
            if (observer != null) try { observer.run(); } catch (RuntimeException ignored) { observers.remove(reference); }
        }
    }
    private void result(String id, boolean success, String detail) {
        result(id, success, detail, -1L);
    }
    private void result(String id, boolean success, String detail, long durationMs) {
        if (CASES.containsKey(id) && !UNCOVERED.containsKey(id)) results.put(id,
                new SelfTestResult(success ? "passed" : "failed",
                        detail == null ? "" : detail.substring(0, Math.min(500, detail.length())), durationMs));
    }

    public void start(Activity activity) { start(activity, Group.ALL); }

    public void start(Activity activity, Group group) {
        EnumSet<Group> set = group == null || group == Group.ALL
                ? EnumSet.of(Group.CORE, Group.FRAMES, Group.STORAGE_NET, Group.LIFECYCLE)
                : EnumSet.of(group);
        start(activity, set, false);
    }

    /** Starts built-in script self-tests without an Activity so Debug ADB tooling can open the tab. */
    public void startDebug(Group group) { startDebug(group, false); }

    /** Starts built-in script self-tests without an Activity, overriding heavy checks for this run only. */
    public void startDebug(Group group, boolean heavy) {
        if (running()) throw new IllegalStateException("测试正在运行，请保持测试标签页在前台");
        boolean previousHeavy = includeHeavy;
        includeHeavy = heavy;
        try {
            start(null, group);
        } finally {
            includeHeavy = previousHeavy;
        }
    }

    public JSONObject debugStatus() {
        return SelfTestReport.formatDebugStatus(isBusy(), running(), summary(), pendingLaunchUrl,
                lastTotalDurationMs, orderedCases(), results);
    }

    public boolean retryFailed(Activity activity) {
        List<String> failedIds = new ArrayList<>();
        results.forEach((id, r) -> { if ("failed".equals(r.status)) failedIds.add(id); });
        if (failedIds.isEmpty()) return false;
        start(activity, EnumSet.copyOf(groupsForCases(failedIds)), true);
        return true;
    }

    void start(Activity activity, Set<Group> selectedGroups, boolean preserveOther) {
        if (running()) throw new IllegalStateException("测试正在运行，请保持测试标签页在前台");
        EnumSet<Group> selected = selectedGroups == null || selectedGroups.isEmpty() || selectedGroups.contains(Group.ALL)
                ? EnumSet.of(Group.CORE, Group.FRAMES, Group.STORAGE_NET, Group.LIFECYCLE)
                : EnumSet.copyOf(selectedGroups);
        reset(selected, preserveOther);
        pendingLaunchUrl = null;
        startedAt = System.currentTimeMillis();
        lastJsExceptions.clear();
        lastDiagSummary = "";
        lastTotalDurationMs = -1L;
        summary = "正在准备内置测试…";
        Run run = new Run(selected, includeSavePicker && selected.contains(Group.STORAGE_NET),
                includeSystem && selected.contains(Group.STORAGE_NET),
                includeHeavy && selected.contains(Group.STORAGE_NET));
        current = run;
        if (run.system) for (String id : SYSTEM_CASES) results.put(id, new SelfTestResult("pending", "本轮包含通知和剪贴板测试。"));
        if (run.savePicker) for (String id : new String[]{"download_saveas", "download_saveas_cancel"})
            results.put(id, new SelfTestResult("pending", "本轮需要手动操作文件选择器。"));
        result("native_bridge", true,
                (NativeDevToolsBridge.isActive() ? "原生 OOPIF 继承桥接已激活（" : "已降级到纯 CDP 路径（")
                        + NativeDevToolsBridge.status() + "）", 0L);
        changed();
        WeakReference<Activity> owner = activity == null ? null : new WeakReference<>(activity);
        preparations++;
        preparation.execute(() -> {
            try { prepare(run, owner); }
            finally { main.post(() -> preparations--); }
        });
        main.postDelayed(() -> poll(run), 500);
    }

    private void prepare(Run run, WeakReference<Activity> owner) {
        ScriptStore isolated = null; SelfTestServer server = null; ScriptEngine engine = null;
        try {
            isolated = new ScriptStore(application, null);
            String nativeCheckFailure = null;
            long nativeStart = SystemClock.elapsedRealtime();
            if (run.wantStorageNet()) {
                try { nativeChecks(application, isolated); }
                catch (Exception failure) { nativeCheckFailure = failure.getMessage(); }
            }
            long nativeMs = SystemClock.elapsedRealtime() - nativeStart;
            server = new SelfTestServer();
            String include = "/^" + server.root.replace(".", "\\.").replace("/", "\\/") + "suite(?:\\?.*)?(?:#.*)?$/";
            String source = resource("selftest.user.js").replace("__ROOT__", JSONObject.quote(server.root))
                    .replace("__INCLUDE__", include).replace("__SAVE_PICKER__", Boolean.toString(run.savePicker))
                    .replace("__HEAVY__", Boolean.toString(run.heavy))
                    .replace("__GROUPS__", run.groupsJson().toString())
                    .replace("__DOWNLOAD_CHECK__", resource("selftest-download.js"))
                    .replace("__SYSTEM__", Boolean.toString(run.system))
                    .replace("__BROWSER_CHECK__", resource("selftest-browser.js"))
                    .replace("__LIFECYCLE_CHECK__", resource("selftest-lifecycle.js"))
                    .replace("__FRAME_STAGE__", resource("selftest-frame-stage.js"));
            String scriptId = isolated.save(null, source, true);
            String contentId = null, pageId = null, autoId = null, frameId = null, noframesId = null;
            Map<String, String> executionScripts = new LinkedHashMap<>();
            if (run.wantCore()) {
                contentId = isolated.save(null, earlySource(include, false), true);
                pageId = isolated.save(null, earlySource(include, true), true);
                autoId = isolated.save(null, earlySource(include, true)
                        .replace("内置早期测试 page", "内置 auto 测试").replace("@inject-into page", "@inject-into auto")
                        .replace("const page = true;", "const page = true;\nif (GM_info.injectInto !== 'page') throw new Error('auto 未选择 page');"), true);
                for (String id : new String[]{"body_content", "body_page", "await_content", "await_page"})
                    executionScripts.put(id, isolated.save(null, executionSource(include, id), true));
                String cspInclude = include.replace("suite", "csp");
                for (String realm : new String[]{"content", "page", "auto"}) {
                    String header = "// ==UserScript==\n// @name 内置 CSP " + realm
                            + "\n// @include " + cspInclude + "\n// @run-at document-start\n// @inject-into " + realm
                            + "\n// @grant GM.setValue\n// @grant GM.getValue\n"
                            + (realm.equals("content") ? "" : "// @grant unsafeWindow\n") + "// ==/UserScript==\n";
                    executionScripts.put("csp_" + realm, isolated.save(null,
                            header + resource("selftest-csp.js").replace("__REALM__", JSONObject.quote(realm)), true));
                }
            }
            if (run.wantFrames()) {
                String frameInclude = "/^" + server.root.replace(".", "\\.").replace("/", "\\/")
                        .replace("127\\.0\\.0\\.1", "(?:127\\.0\\.0\\.1|localhost)") + "(?:suite|frame)(?:\\?.*)?(?:#.*)?$/";
                String frameHeader = "// ==UserScript==\n// @namespace chrome-userscripts-selftest\n// @include " + frameInclude
                        + "\n// @run-at document-start\n// @inject-into content\n// @grant GM.setValue\n";
                frameId = isolated.save(null, frameHeader + "// @name 内置框架测试\n// @grant GM.registerMenuCommand\n// ==/UserScript==\n"
                        + resource("selftest-frames.js"), true);
                noframesId = isolated.save(null, frameHeader + "// @name 内置 noframes 测试\n// @noframes\n// ==/UserScript==\n"
                        + "if(window!==top){GM.setValue('__child',true);}else{"
                        + "const report=()=>GM.setValue('__top',document.documentElement.dataset.frameGeneration);"
                        + "if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',report,{once:true});else report();}", true);
            }
            for (ScriptStore.Entry entry : isolated.all()) if (!entry.script.limitations.isEmpty()) {
                throw new IllegalStateException("内置脚本元数据不受支持：" + String.join("、", entry.script.limitations));
            }
            ModuleLog diagnosticLog = new ModuleLog();
            engine = new ScriptEngine(application, isolated, diagnosticLog);
            engine.setDiagnosticListener(run::recordException);
            ScriptStore preparedStore = isolated; SelfTestServer preparedServer = server; ScriptEngine preparedEngine = engine;
            String fContentId = contentId, fPageId = pageId, fAutoId = autoId, fFrameId = frameId, fNoframesId = noframesId;
            String fNativeErr = nativeCheckFailure;
            main.post(() -> {
                if (current != run || !run.running) { preparedServer.close(); preparedEngine.close(); return; }
                run.store = preparedStore; run.server = preparedServer; run.engine = preparedEngine;
                run.scriptId = scriptId; run.contentId = fContentId; run.pageId = fPageId;
                run.autoId = fAutoId; run.frameId = fFrameId; run.noframesId = fNoframesId;
                run.executionScripts.putAll(executionScripts);
                if (run.wantStorageNet()) {
                    run.browser = new ScriptBrowserDiagnostics(preparedStore, scriptId, preparedEngine, diagnosticLog, run.system);
                    preparedEngine.tabObserver = run.browser::opened;
                    preparedEngine.notificationObserver = run.browser::published;
                    preparedEngine.clipboardObserver = run.browser::clipboardWritten;
                    String token = preparedServer.path.substring(SelfTestUrls.PREFIX.length(), preparedServer.path.length() - 1);
                    run.downloads = new ScriptDownloadDiagnostics(application, "chrome-userscripts-selftest-" + token, run.savePicker, run.heavy);
                    preparedEngine.downloadObserver = run.downloads::record;
                    result("matching", fNativeErr == null, fNativeErr == null ? "正则、片段、排除优先及规则编辑；使用独立测试数据。" : fNativeErr, nativeMs);
                    result("backup", fNativeErr == null, fNativeErr == null ? "备份恢复保留源码、排除和 GM 数据；无效备份未改变原数据。" : fNativeErr, nativeMs);
                } else {
                    run.downloadsChecked = true;
                }
                if (owner == null) {
                    pendingLaunchUrl = preparedServer.root + "warmup";
                    summary = "等待调试端打开测试标签页…";
                    changed();
                    return;
                }
                Activity target = owner.get();
                if (target == null || target.isFinishing() || target.isDestroyed()) { finish(run, "启动页面已关闭", true); return; }
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(preparedServer.root + "warmup"))
                            .setPackage(target.getPackageName()).putExtra("create_new_tab", true);
                    target.startActivity(intent);
                    summary = run.savePicker ? "运行中；保存测试出现后按提示操作：第一次保存，第二次取消。"
                            : "运行中，请保持测试标签页在前台；完成后返回此页查看报告。"; changed();
                } catch (RuntimeException failure) { finish(run, "无法打开测试标签页：" + failure.getMessage(), false); }
            });
        } catch (Exception failure) {
            if (server != null) server.close();
            ScriptEngine failedEngine = engine; ScriptStore failedStore = isolated;
            main.post(() -> {
                if (failedEngine != null) failedEngine.close(); else if (failedStore != null) failedStore.close();
                if (current == run && run.running) finish(run, "测试准备失败：" + failure.getMessage(), false);
            });
        }
    }

    public ScriptEngine engine(Object contents, String url) {
        Run run = current;
        if (run == null || !run.running || run.engine == null || !run.server.owns(url) || ChromeHost.incognito(contents)) return null;
        Object bound = run.contents.get();
        if (bound != null && bound != contents) return null;
        run.contents = new WeakReference<>(contents); return run.engine;
    }

    private void poll(Run run) {
        if (current != run || !run.running) return;
        if (SystemClock.elapsedRealtime() >= run.deadline) {
            finish(run, "测试超时：未完成项标为失败。请确认测试页在前台，并检查 Chrome 注入入口或早期运行通道。", false); return;
        }
        try {
            Object contents = run.contents.get();
            Object frame = contents == null || ChromeHost.destroyed(contents) ? null : ChromeHost.mainFrame(contents);
            if (contents != null && (ChromeHost.destroyed(contents)
                    || run.server == null || frame != null && !run.server.owns(ChromeHost.frameUrl(frame)))) {
                finish(run, "测试标签页已关闭或离开", true); return;
            }
            if (run.store != null) {
                if (contents != null) {
                    if (!run.server.ready && run.engine.earlyReady(contents)) run.server.ready = true;
                    ScriptEngine.Session session = run.engine.session(contents);
                    if (session != null && !run.inspecting && ((!run.menuSent && run.wantStorageNet()) || run.frameStage.active())) inspectMenu(run, session);
                }
                long revision = run.store.valuesRevision();
                if (run.reportValues == null || run.reportRevision != revision) {
                    run.reportValues = run.store.values(run.scriptId); run.reportRevision = revision;
                }
                JSONObject values = run.reportValues;
                if (run.browser != null) run.browser.poll(contents, values);
                JSONObject report = decoded(values, "__report") instanceof JSONObject object ? object : null;
                if (report != null) for (String id : CASES.keySet()) {
                    if (UNCOVERED.containsKey(id) || run.executionScripts.containsKey(id)
                            || Set.of("native_bridge", "matching", "backup", "early_content", "early_page", "auto_page",
                            "iframe_same", "iframe_cross", "iframe_nested", "iframe_noframes", "iframe_menu", "download_files").contains(id)) continue;
                    JSONObject row = report.optJSONObject(id);
                    if (row != null && row.opt("ok") instanceof Boolean) {
                        long dur = row.optLong("durationMs", -1L);
                        if (id.equals("bfcache") && row.optBoolean("skipped"))
                            results.put(id, new SelfTestResult("skipped", row.optString("message"), dur));
                        else result(id, row.getBoolean("ok"), row.optString("message"), dur);
                    }
                }
                if (run.wantCore()) {
                    readEarly(run, run.contentId, "early_content");
                    readEarly(run, run.pageId, "early_page");
                    readEarly(run, run.autoId, "auto_page");
                    for (Map.Entry<String, String> entry : run.executionScripts.entrySet()) {
                        Object value = decoded(run.store.values(entry.getValue()), "__execution");
                        if (value instanceof JSONObject row && row.opt("ok") instanceof Boolean)
                            result(entry.getKey(), row.getBoolean("ok"), row.optString("message"));
                    }
                }
                if (run.wantFrames()) readFrames(run, values);
                if (run.wantLifecycle() && run.historyStartedAt == 0 && Boolean.TRUE.equals(decoded(values, "__historyPending")))
                    run.historyStartedAt = SystemClock.elapsedRealtime();
                boolean done = Boolean.TRUE.equals(decoded(values, "__done"));
                boolean historyTimedOut = run.wantLifecycle() && !done && run.historyStartedAt > 0
                        && SystemClock.elapsedRealtime() - run.historyStartedAt > 30000;
                if (historyTimedOut) result("bfcache", false,
                        "历史返回后未收到最终确认；返回导航或恢复后的原生通信超时。" + run.exceptionEvidence());
                if (done || historyTimedOut) {
                    if (!run.downloadsChecked && !run.checkingDownloads && run.downloads != null) {
                        run.checkingDownloads = true;
                        long dlStart = SystemClock.elapsedRealtime();
                        preparation.execute(() -> {
                            String error = null;
                            try { run.downloads.verify(); } catch (Exception failure) { error = failure.getMessage(); }
                            String detail = error;
                            long dlMs = SystemClock.elapsedRealtime() - dlStart;
                            main.post(() -> {
                                if (current != run || !run.running) return;
                                run.downloadsChecked = true;
                                String okText = run.savePicker
                                        ? "测试下载及手选文件内容正确；自动下载已清理，手选文件请自行删除。"
                                        : (run.heavy ? "四种来源及大文件内容正确，测试下载已清理。" : "四种来源文件内容正确，测试下载已清理。");
                                result("download_files", detail == null, detail == null ? okText : detail, dlMs);
                                changed();
                            });
                        });
                    }
                    if (run.completedAt == 0) run.completedAt = SystemClock.elapsedRealtime();
                    if (SystemClock.elapsedRealtime() - run.completedAt > 10000) {
                        String diag = run.engine.earlyStatus(contents) + "；" + run.engine.earlyDiagnostics(contents) + run.exceptionEvidence();
                        for (String id : run.executionScripts.keySet()) if (pending(id))
                            result(id, false, "未收到运行时机/顶层 await 结果；" + diag);
                        if (run.wantCore()) for (String id : new String[]{"early_content", "early_page", "auto_page"}) if (pending(id))
                            result(id, false, "未收到预注册脚本结果；" + diag);
                        if (run.wantFrames()) for (String id : new String[]{"iframe_same", "iframe_cross", "iframe_nested", "iframe_noframes", "iframe_menu"}) if (pending(id))
                            result(id, false, results.get(id).detail + "（等待超时；" + run.engine.earlyDiagnostics(contents) + run.exceptionEvidence() + "）");
                    }
                    boolean coreReady = !run.wantCore() || (!pending("early_content") && !pending("early_page") && !pending("auto_page")
                            && run.executionScripts.keySet().stream().noneMatch(this::pending));
                    boolean framesReady = !run.wantFrames() || (!pending("iframe_same") && !pending("iframe_cross")
                            && !pending("iframe_nested") && !pending("iframe_noframes") && !pending("iframe_menu"));
                    if (coreReady && framesReady && run.downloadsChecked) { finish(run, "测试完成", false); return; }
                }
                changed();
            }
        } catch (Exception failure) { finish(run, "测试结果读取失败：" + failure.getMessage(), false); return; }
        main.postDelayed(() -> poll(run), 500);
    }

    private boolean pending(String id) { return results.get(id).status.equals("pending"); }
    static Object decoded(JSONObject values, String key) throws Exception {
        if (!values.has(key)) return null;
        return new JSONObject(values.getString(key)).opt("value");
    }
    private void readEarly(Run run, String script, String id) throws Exception {
        if (script == null) return;
        Object value = decoded(run.store.values(script), "__early");
        if (value instanceof JSONObject row && row.opt("ok") instanceof Boolean) result(id, row.getBoolean("ok"), row.optString("message"));
    }
    private void readFrames(Run run, JSONObject suiteValues) throws Exception {
        if (run.frameId == null || run.noframesId == null) return;
        Object request = decoded(suiteValues, "__frameStage");
        if (!(request instanceof String generation)) return;
        long now = SystemClock.elapsedRealtime();
        if (run.frameStage.begin(generation, now)) run.frameMenusSent.clear();
        if (!run.frameStage.active() || !generation.equals(run.frameStage.generation())) return;
        boolean finished = run.frameStage.observe(frameResults(run.store.values(run.frameId),
                run.store.values(run.noframesId), generation), now);
        results.putAll(run.frameStage.results());
        if (finished) run.store.changeValues(run.scriptId, new JSONObject().put("__frameStageDone",
                new JSONObject().put("value", generation).toString()), null);
    }

    static Map<String, SelfTestResult> frameResults(JSONObject values, JSONObject noframes) throws Exception {
        return frameResults(values, noframes, "");
    }
    static Map<String, SelfTestResult> frameResults(JSONObject values, JSONObject noframes, String generation) throws Exception {
        Map<String, SelfTestResult> rows = new LinkedHashMap<>();
        List<String> missingFrames = new ArrayList<>(), missingMenus = new ArrayList<>();
        for (String name : new String[]{"same", "cross", "nested"}) {
            Object value = decoded(values, "__frame_" + name);
            JSONObject row = value instanceof JSONObject object ? object : null;
            if (row != null && !generation.isEmpty() && !generation.equals(row.optString("generation"))) row = null;
            boolean reported = row != null && row.opt("ok") instanceof Boolean;
            boolean passed = reported && row.getBoolean("ok");
            rows.put("iframe_" + name, new SelfTestResult(reported ? passed ? "passed" : "failed" : "pending",
                    reported ? row.optString("message") : "未收到 " + name + " 框架注入结果"));
            if (!passed) missingFrames.add(name);
            String document = row == null ? "" : row.optString("document");
            // A pre-refresh acknowledgement cannot satisfy a newly created frame instance.
            if (document.isEmpty() || !document.equals(decoded(values, "__menu_" + name))) missingMenus.add(name);
        }
        SelfTestResult noframesResult;
        if (Boolean.TRUE.equals(decoded(noframes, "__child")))
            noframesResult = new SelfTestResult("failed", "@noframes 脚本在子框架中执行");
        else if (!(generation.isEmpty() ? Boolean.TRUE.equals(decoded(noframes, "__top")) : generation.equals(decoded(noframes, "__top"))))
            noframesResult = new SelfTestResult("pending", "未收到 @noframes 主文档执行结果");
        else if (!missingFrames.isEmpty())
            noframesResult = new SelfTestResult("pending", "子框架对照尚未通过：" + String.join("、", missingFrames));
        else noframesResult = new SelfTestResult("passed", "主文档执行，三个子框架均未执行");
        rows.put("iframe_noframes", noframesResult);
        rows.put("iframe_menu", new SelfTestResult(missingMenus.isEmpty() ? "passed" : "pending", missingMenus.isEmpty()
                ? "同一脚本的三个同 ID 菜单分别回到对应框架" : "未收到菜单回调：" + String.join("、", missingMenus)));
        return rows;
    }

    private void inspectMenu(Run run, ScriptEngine.Session session) {
        run.inspecting = true;
        String generation = run.frameStage.generation();
        run.engine.snapshot(session, snapshot -> {
            run.inspecting = false;
            if (current != run || !run.running || snapshot == null) return;
            JSONArray scripts = snapshot.optJSONArray("scripts"); if (scripts == null) return;
            for (int i = 0; i < scripts.length(); i++) {
                JSONObject script = scripts.optJSONObject(i);
                if (script == null) continue;
                if (run.frameId != null && run.frameId.equals(script.optString("id"))) {
                    if (!run.frameStage.active() || !generation.equals(run.frameStage.generation())) continue;
                    JSONArray frameMenus = script.optJSONArray("menus");
                    if (frameMenus != null) for (int j = 0; j < frameMenus.length(); j++) {
                        JSONObject menu = frameMenus.optJSONObject(j);
                        if (menu == null) continue;
                        String name = menu.optString("title").split(" · ", 2)[0];
                        String route = menu.optString("frame");
                        if (!Set.of("same", "cross", "nested").contains(name) || route.isEmpty()
                                || route.equals(run.frameMenusSent.get(name))) continue;
                        run.frameMenusSent.put(name, route);
                        run.engine.command(session, run.frameId, menu.optString("id"), route, ok -> {
                            if (!ok && generation.equals(run.frameStage.generation())) run.frameMenusSent.remove(name, route);
                        });
                    }
                    continue;
                }
                if (run.menuSent || !run.scriptId.equals(script.optString("id"))) continue;
                JSONArray menus = script.optJSONArray("menus"); if (menus == null) return;
                for (int j = 0; j < menus.length(); j++) {
                    JSONObject menu = menus.optJSONObject(j);
                    if (menu != null && menu.optString("id").equals("selftest-menu")
                            && menu.optString("hint").equals("自动验证回调") && !menu.optBoolean("autoClose", true)) {
                        run.menuSent = true;
                        run.engine.command(session, run.scriptId, "selftest-menu", ignored -> { }); break;
                    }
                }
            }
        });
    }

    public boolean isBusy() { return running() || preparations != 0; }

    public void close() {
        cancel(); preparation.shutdown(); main.removeCallbacksAndMessages(null); observers.clear();
    }

    public void cancel() { if (running()) finish(current, "测试已停止", true); }

    private void finish(Run run, String reason, boolean cancelled) {
        if (current != run || !run.running) return;
        run.running = false;
        pendingLaunchUrl = null;
        lastTotalDurationMs = SystemClock.elapsedRealtime() - run.startedAtMs;
        synchronized (run.jsExceptions) {
            lastJsExceptions.clear();
            lastJsExceptions.addAll(run.jsExceptions);
        }
        if (run.engine != null) {
            Object contents = run.contents.get();
            lastDiagSummary = run.engine.earlyDiagnostics(contents);
            run.engine.setDiagnosticListener(null);
        }
        for (String id : CASES.keySet()) if (pending(id)) results.put(id,
                new SelfTestResult(cancelled ? "cancelled" : "failed", reason + run.exceptionEvidence()));
        if (run.browser != null) try { run.browser.close(); } catch (Exception ignored) { }
        if (run.server != null) run.server.close();
        if (run.engine != null) run.engine.close();
        if (run.downloads != null) preparation.execute(() -> {
            try { run.downloads.close(); } catch (Exception ignored) { }
        });
        String durLabel = lastTotalDurationMs < 1000 ? lastTotalDurationMs + " ms"
                : String.format(Locale.ROOT, "%.1f s", lastTotalDurationMs / 1000.0);
        summary = reason + " · " + count("passed") + " 项通过，" + count("failed") + " 项失败，"
                + count("skipped") + " 项跳过" + (cancelled ? "，" + count("cancelled") + " 项停止" : "")
                + "（" + durLabel + "）";
        changed();
    }

    private long count(String status) { return results.values().stream().filter(result -> result.status.equals(status)).count(); }

    public String report() { return report(false); }

    public String report(boolean failuresOnly) { return report(null, failuresOnly); }

    public String report(android.content.res.Resources strings, boolean failuresOnly) {
        String abi = Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "unknown";
        Map<String, String> titles = new LinkedHashMap<>();
        CASE_TITLES.forEach((id, title) -> titles.put(id, strings == null ? CASES.get(id) : strings.getString(title)));
        return SelfTestReport.formatReport(strings, strings == null ? "chromix 用户脚本自动测试" : strings.getString(io.github.chromix.R.string.script_tests), BuildConfig.VERSION_NAME, browser, abi,
                (strings == null ? (NativeDevToolsBridge.isActive() ? "已激活" : "降级/未激活") : strings.getString(
                        NativeDevToolsBridge.isActive() ? io.github.chromix.R.string.report_bridge_active : io.github.chromix.R.string.report_bridge_off)) + " (" + DiagnosticMessages.display(strings, NativeDevToolsBridge.status()) + ")",
                startedAt, lastTotalDurationMs, strings == null ? summary() : summary(strings), titles, results, lastDiagSummary, lastJsExceptions, failuresOnly);
    }

    static String resource(String name) throws Exception {
        try (InputStream input = ScriptSelfTest.class.getResourceAsStream("/io/github/chromix/" + name)) {
            if (input == null) throw new IllegalStateException("缺少内置测试资源");
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) != -1) bytes.write(buffer, 0, count);
            return bytes.toString(StandardCharsets.UTF_8.name());
        }
    }
    static String earlySource(String include, boolean page) throws Exception {
        return "// ==UserScript==\n// @name 内置早期测试 " + (page ? "page" : "content")
                + "\n// @namespace chrome-userscripts-selftest\n// @include " + include
                + "\n// @run-at document-start\n// @inject-into " + (page ? "page" : "content")
                + "\n// @grant GM.setValue\n" + (page ? "// @grant unsafeWindow\n" : "") + "// ==/UserScript==\n"
                + resource("selftest-early.js").replace("__PAGE__", Boolean.toString(page));
    }
    static String executionSource(String include, String id) throws Exception {
        boolean body = id.startsWith("body_"), page = id.endsWith("_page");
        if (!Set.of("body_content", "body_page", "await_content", "await_page").contains(id))
            throw new IllegalArgumentException("未知的内置执行检查");
        String dependency = "var executionOrder=['require-start']; await Promise.resolve(); executionOrder.push('require-end'); var dependencyValue=41;";
        String header = "// ==UserScript==\n// @name 内置执行检查 " + id
                + "\n// @namespace chrome-userscripts-selftest\n// @include " + include
                + "\n// @run-at " + (body ? "document-body" : "document-end")
                + "\n// @inject-into " + (page ? "page" : "content")
                + "\n// @grant GM.setValue\n// @grant GM.getValue\n"
                + (page ? "// @grant unsafeWindow\n" : "");
        if (!body) header += "// @top-level-await\n// @require data:application/javascript;base64,"
                + android.util.Base64.encodeToString(dependency.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP) + "\n";
        return header + "// ==/UserScript==\n" + resource(body ? "selftest-body.js" : "selftest-await.js")
                .replace("__REALM__", JSONObject.quote(page ? "page" : "content"));
    }

    static void nativeChecks(android.content.Context context, ScriptStore isolated) throws Exception {
        String source = "// ==UserScript==\n// @name 内置规则验证\n// @namespace chrome-userscripts-selftest\n"
                + "// @include /^https:\\/\\/example\\.test\\/items\\/\\d+(?:#.*)?$/\n// @exclude /#private$/\n// ==/UserScript==\nvoid 0;";
        String id = isolated.save(null, source, true);
        String allowed = "https://example.test/items/42#public", excluded = "https://example.test/items/42#private";
        require(isolated.runnable(isolated.find(id), allowed), "正则 include 未匹配");
        require(!isolated.runnable(isolated.find(id), excluded), "exclude 未优先处理片段");
        isolated.addExclusion(id, "/#public$/");
        require(!isolated.runnable(isolated.find(id), allowed), "自定义排除未生效");
        isolated.save(id, source + "\n// 更新", true);
        require(!isolated.runnable(isolated.find(id), allowed), "源码更新丢失自定义排除");
        isolated.changeValues(id, new JSONObject().put("key", "{\"value\":42}"), new JSONArray());
        String backup = isolated.backup();
        try (ScriptStore restored = new ScriptStore(context, null)) {
            restored.restore(backup);
            require(restored.find(id).script.source.equals(source + "\n// 更新"), "备份源码变化");
            require(!restored.runnable(restored.find(id), allowed), "备份排除丢失");
            require(Integer.valueOf(42).equals(decoded(restored.values(id), "key")), "备份 GM 数据丢失");
            String before = restored.backup();
            try { restored.restore("{}"); throw new IllegalStateException("无效备份意外通过"); }
            catch (IllegalArgumentException | org.json.JSONException expected) { require(before.equals(restored.backup()), "无效备份改变原数据"); }
        }
        isolated.removeExclusion(id, "/#public$/");
        require(isolated.runnable(isolated.find(id), allowed), "删除排除未恢复匹配"); isolated.delete(id);
    }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }
}
