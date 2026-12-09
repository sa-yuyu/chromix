package io.github.chromix.ui;


import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HostReflection;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/** Tagged host fragments participate in Chrome's real settings back stack and toolbar. */
final class ChromeSettingsPages {
    static final String FRAGMENT = "org.chromium.chrome.browser.settings.search.EmptyFragment";
    static final String ROUTE = "io.github.chromix.PAGE";
    private static final String PAGE = "io.github.chromix.page_state";
    private final ClassLoader loader;
    private final NativeScriptUi ui;

    final class Page {
        final Object fragment;
        final Activity activity;
        final Bundle args;
        Runnable refresh = () -> {};
        Runnable saveState = () -> {};
        Runnable close;
        boolean leaving;
        boolean active;
        boolean interceptBack;
        OnBackInvokedCallback back;
        Page(Object fragment) {
            this.fragment = fragment;
            activity = (Activity) ChromeHostResolver.call("fragment_activity", fragment);
            args = (Bundle) HostReflection.callMethod(fragment, "getArguments");
            close = this::finish;
        }
        void finish() {
            leaving = true;
            unregisterBack();
            Object navigation = navigation(activity);
            ChromeHostResolver.call("settings_close", navigation, fragment);
        }
        void unregisterBack() {
            if (back != null && android.os.Build.VERSION.SDK_INT >= 33) {
                activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
                back = null;
            }
        }
        void guardBack() {
            if (!handlesBack() || leaving || back != null
                    || android.os.Build.VERSION.SDK_INT < 33) return;
            back = () -> close.run();
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT + 1, back);
        }
        boolean handlesBack() { return interceptBack || "editor".equals(args.getString(ROUTE)); }
        android.app.Dialog dialog(String title) { return ui.dialog(activity, title, false); }
    }

    ChromeSettingsPages(ClassLoader loader, NativeScriptUi ui) { this.loader = loader; this.ui = ui; }

    private Object navigation(Context context) {
        return ChromeHostResolver.call("settings_navigation", null, context);
    }
    static Bundle args(String route) { Bundle args = new Bundle(); args.putString(ROUTE, route); return args; }
    static String fragment(String route) {
        return FRAGMENT;
    }
    void open(Activity activity, String route) { open(activity, args(route)); }
    void open(Activity activity, Bundle args) {
        // The same navigation factory used by Chrome preferences; no extra window/Activity animation.
        ChromeHostResolver.call("settings_open", navigation(activity), activity,
                HostReflection.findClass(fragment(args.getString(ROUTE)), loader), args, true);
    }
    void openFromPanel(Activity activity, String route) {
        // A webpage panel needs the requested page as its root. Chrome's standalone
        // contract instantiates it directly, bypassing MainSettings and the initial
        // MultiColumnSettings pane selection. Back returns to the webpage.
        Intent intent = new Intent().setClassName(activity,
                "org.chromium.chrome.browser.settings.SettingsActivity");
        intent.putExtra("show_fragment", fragment(route));
        intent.putExtra("show_fragment_args", args(route));
        intent.putExtra("show_fragment_standalone", true);
        // No SINGLE_TOP: an existing Activity retains its original hosting mode.
        activity.startActivity(intent);
    }
    static boolean ours(Object fragment) {
        if (fragment == null || !FRAGMENT.equals(fragment.getClass().getName())) return false;
        Bundle args = (Bundle) HostReflection.callMethod(fragment, "getArguments");
        return args != null && args.containsKey(ROUTE);
    }
    private Page page(Object fragment) {
        return (Page) HostReflection.getAdditionalInstanceField(fragment, PAGE);
    }
    static String title(Bundle args) {
        return switch (args.getString(ROUTE, "")) {
            case "scripts" -> "用户脚本";
            case "detail" -> "脚本详情";
            case "adblock" -> "广告拦截";
            case "adblock_requests" -> "拦截记录";
            case "adblock_subscriptions" -> "订阅来源";
            case "adblock_rules" -> "自定义规则";
            case "adblock_sites" -> "站点例外";
            case "module_log", "request_log" -> "模块日志";
            case "module" -> "模块设置";
            case "chrome_settings" -> "Chrome 设置";
            case "downloader_settings" -> "Chrome 设置";
            case "script_settings" -> "脚本设置";
            case "tests" -> "自动测试";
            case "selftest" -> "用户脚本测试";
            case "adblock_selftest" -> "广告拦截测试";
            case "hooks" -> "Hook 状态";
            case "mcp" -> "MCP";
            case "backups" -> "备份与恢复";
            case "editor" -> args.containsKey("scriptId") ? "编辑脚本" : "安装脚本";
            default -> "chromix";
        };
    }
    void install() {
        for (String key : new String[]{"settings_title", "settings_title_factory", "settings_view",
                "settings_created", "settings_save", "fragment_activity", "lifecycle_resume", "lifecycle_pause", "lifecycle_destroy",
                "settings_back_activity", "settings_back_host", "settings_navigation", "settings_open", "settings_close"}) ChromeHostResolver.require(key);
        ChromeHostResolver.requireField("lifecycle_fragment");
        HookInstaller.find(FRAGMENT, loader, ChromeHostResolver.require("settings_title").getName(), new HookInstaller.Callback("settings_title_view") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                if (!ours(hook.thisObject)) return;
                Object supplier = ChromeHostResolver.call("settings_title_factory", null);
                HostReflection.callMethod(supplier, "set", title((Bundle) HostReflection.callMethod(hook.thisObject, "getArguments")));
                hook.setResult(supplier);
            }
        });
        HookInstaller.find(FRAGMENT, loader, ChromeHostResolver.require("settings_view").getName(), LayoutInflater.class, ViewGroup.class, Bundle.class,
                new HookInstaller.Callback("settings_view") {
                    @Override protected void beforeCall(HookInstaller.Call hook) {
                        if (!ours(hook.thisObject)) return;
                        Page page = new Page(hook.thisObject);
                        HostReflection.setAdditionalInstanceField(hook.thisObject, PAGE, page);
                        hook.setResult(ui.page(page));
                    }
                });
        HookInstaller.find(FRAGMENT, loader, ChromeHostResolver.require("settings_created").getName(), View.class, Bundle.class, new HookInstaller.Callback("settings_view_created") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                if (ours(hook.thisObject)) hook.setResult(null);
            }
        });
        HookInstaller.find(FRAGMENT, loader, ChromeHostResolver.require("settings_save").getName(), Bundle.class, new HookInstaller.Callback("settings_save") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                if (!ours(hook.thisObject)) return;
                Page page = page(hook.thisObject);
                if (page != null) page.saveState.run();
                hook.setResult(null);
            }
        });
        for (String event : new String[]{"resume", "pause", "destroy"}) {
            HookInstaller.method(ChromeHostResolver.require("lifecycle_" + event), new HookInstaller.Callback("settings_" + event) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable()) return;
                    Object fragment = ChromeHostResolver.get("lifecycle_fragment", hook.thisObject);
                    if (!ours(fragment)) return;
                    Page page = page(fragment); if (page == null) return;
                    page.active = "resume".equals(event);
                    if (page.active) { page.refresh.run(); page.guardBack(); }
                    else {
                        page.saveState.run(); page.unregisterBack();
                        if ("destroy".equals(event)) HostReflection.removeAdditionalInstanceField(fragment, PAGE);
                    }
                }
            });
        }
        for (String key : new String[]{"settings_back_activity", "settings_back_host"}) {
            HookInstaller.method(ChromeHostResolver.require(key), new HookInstaller.Callback(key) {
                        @Override protected void beforeCall(HookInstaller.Call hook) {
                            if (!ours(hook.args[0])) return;
                            Page page = page(hook.args[0]);
                            if (page != null && !page.leaving && page.handlesBack()) {
                                hook.setResult(null); page.close.run();
                            }
                        }
                    });
        }
    }
}
