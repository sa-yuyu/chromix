package io.github.chromix.host;

import java.util.*;

/** Entry checks and callback evidence for the current installation of each logical hook. */
public final class HookStatus {
    public enum Health { OK, PENDING, DEGRADED, ERROR, DONE, OFF, NO_RULES }
    public enum Group { STARTUP, PAGE, NTP, SYSTEM, MENU, PAGE_INFO, OMNIBOX, BOTTOM_BAR, SETTINGS, INSTALL, DOWNLOAD }
    private enum Phase { WAITING, RESTART, INSTALLING, ACTIVE, SYNCED, FAILED, REMOVED, ROLLED_BACK, BLOCKED, OFF }
    public interface Check { void run() throws Throwable; }
    public static final class Target {
        public final String id, method;
        Check check;
        boolean checked, completed, alternative;
        volatile boolean steady;
        String checkError = "", callbackError = "";
        Target(String id, String method) { this.id = id; this.method = method; }
        String state() {
            if (!checkError.isEmpty()) return "入口检查失败";
            if (!callbackError.isEmpty()) return "回调异常";
            if (!checked) return "待检查";
            return completed ? "回调正常" : "入口可用 · 待触发验证";
        }
    }
    public static final class Entry {
        public final HookStatus.Group group;
        public final String id, title, state, target, error;
        public final Health health;
        public final boolean checked;
        public final int titleResource, registered, triggered;
        public final List<String> missingRequired, missingOptional;
        private final String checks;
        Entry(Mutable value) {
            titleResource = value.titleResource;
            id = value.id; group = value.group; title = value.title; state = state(value);
            health = health(value);
            checked = value.phase == Phase.SYNCED || (value.phase == Phase.ACTIVE && !value.targets.isEmpty()
                    && value.targets.stream().allMatch(point -> point.checked));
            target = value.target; error = value.error;
            registered = (int) value.targets.stream().filter(point -> point.check != null).count();
            triggered = (int) value.targets.stream().filter(point -> point.check != null && point.completed).count();
            missingRequired = List.copyOf(value.required);
            missingOptional = List.copyOf(value.optional);
            StringBuilder detail = new StringBuilder();
            if (!missingRequired.isEmpty()) detail.append("\n缺少必要依赖　").append(String.join(", ", missingRequired));
            if (!missingOptional.isEmpty()) detail.append("\n缺少可选依赖　").append(String.join(", ", missingOptional));
            if (value.targets.isEmpty()) detail.append("\n入口：").append(target.isEmpty() ? "尚未解析" : target);
            for (Target point : value.targets) {
                detail.append("\n\n").append(point.method).append("\n");
                detail.append(point.check == null && value.phase == Phase.FAILED ? "注册失败"
                        : value.phase == Phase.ACTIVE || value.phase == Phase.FAILED ? point.state() : state);
                if (!point.checkError.isEmpty()) detail.append("\n检查异常：").append(point.checkError);
                if (!point.callbackError.isEmpty()) detail.append("\n回调异常：").append(point.callbackError);
            }
            checks = detail.toString();
        }
        public String summary() { return state; }
        public String details() {
            return state + "\n\nHook ID：" + id + "\n已注册 " + registered + " 个目标 · 已触发 " + triggered + " 个"
                    + checks + (error.isEmpty() ? "" : "\n\n最近异常记录：" + error);
        }
    }
    private static final class Mutable {
        final HookStatus.Group group;
        public final String id, title;
        final int titleResource;
        Phase phase = Phase.WAITING;
        String target = "", error = "", callbackError = "";
        final Set<String> required = new LinkedHashSet<>(), optional = new LinkedHashSet<>();
        final List<Target> targets = new ArrayList<>();
        Mutable(String id, HookStatus.Group group, String title, int titleResource) { this.id = id; this.group = group; this.title = title; this.titleResource = titleResource; }
    }
    private static String runtime = "尚未收到框架加载回调";
    public static synchronized void runtime(String framework, String version, int api, String moduleVersion,
            long moduleCode, String process, int pid) {
        runtime = "框架：" + framework + " " + version + " · API " + api
                + "\n已加载模块：" + moduleVersion + " (" + moduleCode + ")"
                + "\n进程：" + process + " · PID " + pid;
    }
    public static synchronized String runtime() {
        return runtime
                + "\n原生子框架继承：" + NativeDevToolsBridge.status()
                + "\n原生服务就绪回调：" + NativeDevToolsBridge.serviceStatus()
                + "\n原生网络策略：" + ChromeNetworkPolicy.runtimeStatus();
    }
    public static synchronized String runtimeCore() {
        return runtime;
    }
    private static final Map<String, Mutable> entries = new LinkedHashMap<>();
    static {
        define("attach", HookStatus.Group.STARTUP, "Application.attach", io.github.chromix.R.string.hook_attach); define("loader", HookStatus.Group.STARTUP, "Chrome 分包初始化", io.github.chromix.R.string.hook_loader);
        define("startup_frame", HookStatus.Group.STARTUP, "启动画面首帧", io.github.chromix.R.string.hook_startup_frame);
        define(StartupInitialization.ID, HookStatus.Group.STARTUP, "首次绘制后初始化标签页", io.github.chromix.R.string.hook_startup_first_draw);
        define("webrtc_profile", HookStatus.Group.STARTUP, "Chrome 配置文件就绪", io.github.chromix.R.string.hook_webrtc_profile);
        define("document_dom", HookStatus.Group.PAGE, "主文档加载完成", io.github.chromix.R.string.hook_document_dom); define("document_page", HookStatus.Group.PAGE, "主页面切换与恢复", io.github.chromix.R.string.hook_document_page);
        define("document_navigation", HookStatus.Group.PAGE, "主框架导航完成", io.github.chromix.R.string.hook_document_navigation);
        define("script_visibility", HookStatus.Group.PAGE, "切回标签页时恢复脚本连接", io.github.chromix.R.string.hook_script_visibility);
        define("script_port", HookStatus.Group.PAGE, "用户脚本二进制传输", io.github.chromix.R.string.hook_script_port);
        define("ui_intent", HookStatus.Group.SYSTEM, "通知 Intent 交付", io.github.chromix.R.string.hook_ui_intent);
        define("startup_view", HookStatus.Group.STARTUP, "外部链接冷启动", io.github.chromix.R.string.hook_startup_view);
        define("startup_new_tab", HookStatus.Group.STARTUP, "启动时打开新标签页", io.github.chromix.R.string.startup_new_tab);
        define("plus_homepage", HookStatus.Group.NTP, "点按加号打开主页", io.github.chromix.R.string.plus_homepage);
        define("ntp_grid", HookStatus.Group.NTP, "多行快捷方式", io.github.chromix.R.string.ntp_grid);
        define("ntp_limit", HookStatus.Group.NTP, "添加更多快捷方式", io.github.chromix.R.string.ntp_limit);
        define(NtpShortcutsPolicy.ID, HookStatus.Group.NTP, "仅显示手动添加的快捷方式",
                io.github.chromix.R.string.manual_ntp_shortcuts_only);
        define("created_window", HookStatus.Group.PAGE, "网页新窗口脚本预注册", io.github.chromix.R.string.hook_created_window);
        define("created_window_resume", HookStatus.Group.PAGE, "网页新窗口导航恢复", io.github.chromix.R.string.hook_created_window_resume);
        define("startup_tab_load", HookStatus.Group.PAGE, "新标签页首次导航脚本预注册", io.github.chromix.R.string.hook_startup_tab_load);
        define("startup_tab_restore", HookStatus.Group.PAGE, "历史标签页恢复", io.github.chromix.R.string.hook_startup_tab_restore);
        define("menu_build", HookStatus.Group.MENU, "菜单构建", io.github.chromix.R.string.hook_menu_build); define("menu_click", HookStatus.Group.MENU, "菜单点击", io.github.chromix.R.string.hook_menu_click);
        define("site_controls", HookStatus.Group.PAGE_INFO, "始终显示网站控件", io.github.chromix.R.string.keep_site_controls);
        define("page_info", HookStatus.Group.PAGE_INFO, "网站控件面板", io.github.chromix.R.string.hook_page_info);
        define("omnibox_basic", HookStatus.Group.OMNIBOX, "普通候选模型", io.github.chromix.R.string.hook_omnibox_basic);
        define("omnibox_publish", HookStatus.Group.OMNIBOX, "下拉列表更新", io.github.chromix.R.string.hook_omnibox_publish);
        define("omnibox_build", HookStatus.Group.OMNIBOX, "候选列表构建", io.github.chromix.R.string.hook_omnibox_build);
        define("omnibox_show", HookStatus.Group.OMNIBOX, "历史候选内联补全与回车", io.github.chromix.R.string.hook_omnibox_show);
        define("omnibox_site_search_native", HookStatus.Group.OMNIBOX, "自定义搜索引擎原生特性", io.github.chromix.R.string.hook_omnibox_site_search_native);
        define("omnibox_site_search_flag", HookStatus.Group.OMNIBOX, "自定义搜索引擎开关同步", io.github.chromix.R.string.hook_omnibox_site_search_flag);
        define("omnibox_engine_bar", HookStatus.Group.OMNIBOX, "搜索框搜索引擎快切栏", io.github.chromix.R.string.hook_omnibox_engine_bar);
        define("omnibox_engine_enter", HookStatus.Group.OMNIBOX, "快切栏极速回车兜底", io.github.chromix.R.string.hook_omnibox_engine_enter);
        define("omnibox_site_search_add", HookStatus.Group.OMNIBOX, "原生搜索引擎添加入口", io.github.chromix.R.string.hook_omnibox_site_search_add);
        define("bottom_bar_activation", HookStatus.Group.BOTTOM_BAR, "显示原生底部工具栏设置", io.github.chromix.R.string.hook_bottom_bar_activation);
        define("bottom_bar_layout", HookStatus.Group.BOTTOM_BAR, "底部工具栏槽位与样式", io.github.chromix.R.string.hook_bottom_bar_layout);
        define("bottom_bar_nav_sync", HookStatus.Group.BOTTOM_BAR, "底部工具栏导航状态同步", io.github.chromix.R.string.hook_bottom_bar_nav_sync);
        define("bottom_bar_top_hide", HookStatus.Group.BOTTOM_BAR, "顶部返回与三点菜单隐藏", io.github.chromix.R.string.hook_bottom_bar_top_hide);
        define("bottom_address_content", HookStatus.Group.BOTTOM_BAR, "新标签页地址栏按钮和提示", io.github.chromix.R.string.hook_bottom_address_content);
        define("bottom_address_input", HookStatus.Group.BOTTOM_BAR, "底部输入框建议顺序", io.github.chromix.R.string.hook_bottom_address_input);
        define("bottom_address_inset", HookStatus.Group.BOTTOM_BAR, "新标签页底部地址栏高度", io.github.chromix.R.string.hook_bottom_address_inset);
        define("bottom_address_ntp", HookStatus.Group.BOTTOM_BAR, "新标签页保持底部地址栏", io.github.chromix.R.string.hook_bottom_address_ntp);
        define("bottom_address_menu", HookStatus.Group.BOTTOM_BAR, "底部地址栏菜单", io.github.chromix.R.string.hook_bottom_address_menu);
        define("bottom_address_tabs", HookStatus.Group.BOTTOM_BAR, "底部地址栏标签按钮", io.github.chromix.R.string.hook_bottom_address_tabs);
        define("bottom_address_animation", HookStatus.Group.BOTTOM_BAR, "底部地址栏新标签页动画", io.github.chromix.R.string.hook_bottom_address_animation);
        define("bottom_address_swipe", HookStatus.Group.BOTTOM_BAR, "底部地址栏上滑", io.github.chromix.R.string.hook_bottom_address_swipe);
        define("settings_title_view", HookStatus.Group.SETTINGS, "自定义页面标题", io.github.chromix.R.string.hook_settings_title_view);
        define("settings_view", HookStatus.Group.SETTINGS, "自定义页面创建", io.github.chromix.R.string.hook_settings_view);
        define("settings_view_created", HookStatus.Group.SETTINGS, "自定义页面就绪", io.github.chromix.R.string.hook_settings_view_created);
        define("settings_resume", HookStatus.Group.SETTINGS, "页面恢复", io.github.chromix.R.string.hook_settings_resume); define("settings_pause", HookStatus.Group.SETTINGS, "页面暂停", io.github.chromix.R.string.hook_settings_pause);
        define("settings_destroy", HookStatus.Group.SETTINGS, "页面视图销毁", io.github.chromix.R.string.hook_settings_destroy);
        define("settings_back_activity", HookStatus.Group.SETTINGS, "Activity 返回导航", io.github.chromix.R.string.hook_settings_back_activity); define("settings_back_host", HookStatus.Group.SETTINGS, "宿主返回导航", io.github.chromix.R.string.hook_settings_back_host);
        define("settings_main", HookStatus.Group.SETTINGS, "chromix 设置分组", io.github.chromix.R.string.hook_settings_main);
        define("settings_result_activity", HookStatus.Group.SETTINGS, "Activity 文件选择结果", io.github.chromix.R.string.hook_settings_result_activity); define("settings_result_host", HookStatus.Group.SETTINGS, "宿主文件选择结果", io.github.chromix.R.string.hook_settings_result_host);
        define("install_link", HookStatus.Group.INSTALL, "网页安装链接拦截", io.github.chromix.R.string.hook_install_link);
        define("download_delegate", HookStatus.Group.DOWNLOAD, "网页下载转交", io.github.chromix.R.string.hook_download_delegate);
    }
    private static void define(String id, HookStatus.Group group, String title, int titleResource) { entries.put(id, new Mutable(id, group, title, titleResource)); }
    static synchronized void attempting(String id, String target) {
        Mutable previous = get(id);
        Mutable value = new Mutable(id, previous.group, previous.title, previous.titleResource);
        value.target = target; value.phase = Phase.INSTALLING;
        entries.put(id, value);
    }
    static synchronized void appending(String id, String target) {
        Mutable value = get(id);
        if (value.phase == Phase.FAILED && !value.targets.isEmpty()) {
            throw new IllegalStateException("Cannot extend a failed installation");
        }
        if (value.phase != Phase.ACTIVE && value.phase != Phase.INSTALLING) {
            attempting(id, target);
            return;
        }
        value.target += "\n" + target;
    }
    static synchronized Target target(String id, String method) {
        Target point = new Target(id, method); get(id).targets.add(point); return point;
    }
    static synchronized void registered(Target point, Check check) { point.check = check; }
    /** Registration state only. Callback health is reported separately. */
    public static synchronized boolean isInstalled(String id) {
        return get(id).phase == Phase.ACTIVE;
    }
    /** Verified one-time synchronization without an ART hook or callback. */
    static synchronized void synced(String id, String target) {
        attempting(id, target);
        get(id).phase = Phase.SYNCED;
    }
    static synchronized void installed(String id) {
        Mutable value = get(id);
        // A one-shot startup hook may have already retired during registration.
        if (value.phase == Phase.INSTALLING) value.phase = Phase.ACTIVE;
    }
    public static synchronized void failed(String id, Throwable failure) {
        Mutable value = get(id); value.phase = Phase.FAILED; record(value, failure);
    }
    public static synchronized void error(String id, Throwable failure) {
        Mutable value = get(id); value.callbackError = record(value, failure);
    }
    static synchronized void error(Target point, Throwable failure) {
        if (current(point)) {
            point.steady = false;
            point.callbackError = record(get(point.id), failure);
        }
    }
    static void completed(Target point, Throwable failure) {
        if (failure == null && point.steady) return;
        synchronized (HookStatus.class) {
            if (!current(point)) return;
            point.completed = true;
            point.callbackError = failure == null ? "" : describe(failure);
            point.steady = failure == null;
        }
    }
    private static boolean current(Target point) {
        Mutable value = get(point.id);
        return (value.phase == Phase.ACTIVE || value.phase == Phase.INSTALLING) && value.targets.contains(point);
    }
    private static String record(Mutable value, Throwable failure) {
        if (value.phase == Phase.FAILED && failure instanceof ChromeHostResolver.MissingBinding missing
                && (Arrays.asList(ChromeDexIndex.KEYS).contains(missing.key)
                || Arrays.asList(ChromeDexSearchEngines.JNI_KEYS).contains(missing.key))) {
            value.required.add(missing.key);
        }
        String detail = describe(failure);
        if (!detail.equals(value.error)) HookInstaller.log("HOOK_ERROR id=" + value.id + "\n" + detail);
        return value.error = detail;
    }
    private static String describe(Throwable failure) {
        // Exception messages may contain URLs or page data; record only types and module frames.
        StringBuilder text = new StringBuilder(failure.getClass().getName());
        Throwable cause = failure.getCause();
        if (cause != null && cause != failure) text.append("\n原因类型：").append(cause.getClass().getName());
        for (StackTraceElement frame : failure.getStackTrace()) if (frame.getClassName().startsWith("io.github.chromix")) {
            text.append("\n").append(frame); if (text.length() > 1000) break;
        }
        return text.toString();
    }
    /** Re-resolve targets and inspect handle metadata without invoking or replacing host methods. */
    public static void check() {
        Map<Target, Check> checks = new LinkedHashMap<>();
        synchronized (HookStatus.class) {
            for (Mutable value : entries.values()) if (value.phase == Phase.ACTIVE)
                for (Target point : value.targets) if (point.check != null) checks.put(point, point.check);
        }
        if (ChromeHostResolver.ready()) {
            for (String id : HookDependencies.IDS) checkDependencies(id, ChromeHostResolver::has);
        }
        for (Map.Entry<Target, Check> item : checks.entrySet()) {
            String failure = "";
            try { item.getValue().run(); }
            catch (Throwable error) { failure = describe(error); }
            synchronized (HookStatus.class) {
                Target point = item.getKey();
                if (!current(point)) continue;
                if (!failure.isEmpty() && !failure.equals(point.checkError))
                    HookInstaller.log("HOOK_CHECK_FAILED id=" + point.id + "\n" + failure);
                point.checked = true; point.checkError = failure;
            }
        }
    }
    public static synchronized void removed(String id) { get(id).phase = Phase.REMOVED; }
    public static synchronized void disabled(String id) {
        Mutable old = get(id);
        if (old.phase == Phase.OFF) return;
        Mutable off = new Mutable(id, old.group, old.title, old.titleResource);
        off.phase = Phase.OFF;
        entries.put(id, off);
    }
    static synchronized void restartRequired(String id) { get(id).phase = Phase.RESTART; }
    public static synchronized void rolledBack(String id, Throwable failure) {
        Mutable value = get(id);
        if (value.phase == Phase.ACTIVE) { value.phase = Phase.ROLLED_BACK; record(value, failure); }
    }
    public static synchronized void unavailable(HookStatus.Group group, Throwable failure, boolean rollback) {
        for (Mutable value : entries.values()) if (value.group == group) {
            if (rollback && value.phase == Phase.ACTIVE) { value.phase = Phase.ROLLED_BACK; record(value, failure); }
            else if (value.phase == Phase.WAITING) { value.phase = Phase.BLOCKED; record(value, failure); }
        }
    }
    // A group can have multiple interchangeable buttons, but still require a shared URL callback.
    private static boolean callbacksVerified(Mutable value) {
        boolean alternatives = false, triggered = false;
        for (Target point : value.targets) {
            if (point.alternative) {
                alternatives = true;
                triggered |= point.completed;
            } else if (!point.completed) return false;
        }
        return !value.targets.isEmpty() && (!alternatives || triggered);
    }
    static synchronized void checkDependencies(String id, java.util.function.Predicate<String> has) {
        Mutable value = get(id);
        if (value.phase != Phase.ACTIVE && value.phase != Phase.SYNCED) return;
        value.required.clear();
        value.optional.clear();
        HookDependencies.check(id, has, value.required, value.optional);
    }
    private static String state(Mutable value) {
        return switch (value.phase) {
            case WAITING -> "等待初始化";
            case RESTART -> "重启 Chrome 后生效";
            case OFF -> "已关闭";
            case INSTALLING -> "正在初始化";
            case FAILED -> "入口不可用";
            case REMOVED -> hasCallbackError(value) ? "回调异常" : "已结束（初始化完成）";
            case ROLLED_BACK -> "已回滚";
            case BLOCKED -> "不可用（前置失败）";
            case ACTIVE, SYNCED -> {
                if (value.targets.stream().anyMatch(point -> !point.checkError.isEmpty())) yield "入口检查失败";
                if (hasCallbackError(value)) yield "回调异常";
                if (!value.required.isEmpty()) yield "必要依赖不可用";
                if (!value.optional.isEmpty()) yield "可选依赖不可用";
                if (value.phase == Phase.SYNCED) yield "已同步";
                if (value.targets.isEmpty() || value.targets.stream().anyMatch(point -> !point.checked)) yield "待检查";
                if (callbacksVerified(value)) yield "回调正常";
                yield value.targets.stream().anyMatch(point -> point.completed)
                        ? "入口可用 · 部分重载待验证" : "入口可用 · 待触发验证";
            }
        };
    }
    private static Health health(Mutable value) {
        return switch (value.phase) {
            case FAILED, ROLLED_BACK, BLOCKED -> Health.ERROR;
            case REMOVED -> hasCallbackError(value) ? Health.ERROR : Health.DONE;
            case OFF -> Health.OFF;
            case WAITING, RESTART, INSTALLING -> Health.PENDING;
            case ACTIVE, SYNCED -> {
                if (value.targets.stream().anyMatch(point -> !point.checkError.isEmpty()) || hasCallbackError(value))
                    yield Health.ERROR;
                if (!value.required.isEmpty()) yield Health.ERROR;
                if (!value.optional.isEmpty()) yield Health.DEGRADED;
                if (value.phase == Phase.SYNCED) yield Health.OK;
                if (!callbacksVerified(value) || value.targets.stream().anyMatch(point -> !point.checked))
                    yield Health.PENDING;
                yield Health.OK;
            }
        };
    }
    private static boolean hasCallbackError(Mutable value) {
        return !value.callbackError.isEmpty() || value.targets.stream().anyMatch(point -> !point.callbackError.isEmpty());
    }
    public static synchronized List<Entry> all() { return entries.values().stream().map(Entry::new).collect(java.util.stream.Collectors.toList()); }
    public static synchronized Entry entry(String id) { return new Entry(get(id)); }
    public static synchronized String summary() {
        if (entries.values().stream().anyMatch(value -> health(value) == Health.ERROR)) return "存在异常 · 查看各入口状态";
        if (entries.values().stream().anyMatch(value -> health(value) == Health.DEGRADED)) return "部分功能已降级";
        if (entries.values().stream().anyMatch(value -> value.phase == Phase.RESTART)) return "重启 Chrome 后生效";
        if (entries.values().stream().anyMatch(value -> value.phase == Phase.WAITING || value.phase == Phase.INSTALLING))
            return "部分入口等待初始化";
        if (entries.values().stream().anyMatch(value -> value.phase == Phase.ACTIVE && (value.targets.isEmpty()
                || value.targets.stream().anyMatch(point -> !point.checked)))) return "入口状态待检查";
        if (entries.values().stream().anyMatch(value -> value.phase == Phase.ACTIVE
                && !callbacksVerified(value))) return "部分入口待触发验证";
        return entries.values().stream().anyMatch(value -> value.phase == Phase.ACTIVE) ? "回调正常" : "当前无运行中的入口";
    }
    private static Mutable get(String id) {
        Mutable result = entries.get(id); if (result == null) throw new IllegalArgumentException("Unknown hook: " + id); return result;
    }
}
