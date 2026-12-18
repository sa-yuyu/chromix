package io.github.chromix.ui;


import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HostReflection;
import io.github.chromix.R;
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
            this(fragment, (Activity) ChromeHostResolver.call("fragment_activity", fragment),
                    (Bundle) HostReflection.callMethod(fragment, "getArguments"));
        }
        Page(Object fragment, Activity activity, Bundle args) {
            this.fragment = fragment;
            this.activity = activity;
            this.args = args;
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
    static int titleResource(Bundle args) {
        return switch (args.getString(ROUTE, "")) {
            case "scripts" -> R.string.userscripts;
            case "detail" -> R.string.details;
            case "adblock" -> R.string.adblock;
            case "adblock_requests" -> R.string.requests;
            case "adblock_subscriptions" -> R.string.subscriptions;
            case "adblock_rules" -> R.string.rules;
            case "adblock_sites" -> R.string.sites;
            case "module_log", "request_log" -> R.string.module_log;
            case "module" -> R.string.module_settings;
            case "chrome_settings" -> R.string.chrome_settings;
            case "downloader_settings" -> R.string.chrome_settings;
            case "script_settings" -> R.string.script_settings;
            case "hooks" -> R.string.hooks;
            case "backups" -> R.string.backups;
            case "editor" -> args.containsKey("scriptId") ? R.string.edit_script : R.string.install_script;
            default -> R.string.app_name;
        };
    }
    void install() {
        boolean inlineTitle = ChromeHostResolver.has("settings_title_inline");
        if (!inlineTitle) ChromeHostResolver.require("settings_title_factory");
        for (String key : new String[]{"settings_title", "settings_view",
                "settings_created", "settings_save", "fragment_activity", "lifecycle_resume", "lifecycle_pause", "lifecycle_destroy",
                "settings_navigation", "settings_open", "settings_close"}) ChromeHostResolver.require(key);
        ChromeHostResolver.requireField("lifecycle_fragment");
        if (!ChromeHostResolver.has("settings_back_activity") && !ChromeHostResolver.has("settings_back_host")) {
            ChromeHostResolver.require("settings_back_activity");
        }
        HookInstaller.find(FRAGMENT, loader, ChromeHostResolver.require("settings_title").getName(), new HookInstaller.Callback("settings_title_view") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                if (!ours(hook.thisObject)) return;
                Object supplier = inlineTitle
                        ? HostReflection.newInstance(ChromeHostResolver.require("settings_title_inline").getDeclaringClass())
                        : ChromeHostResolver.call("settings_title_factory", null);
                Context host = (Context) ChromeHostResolver.call("fragment_activity", hook.thisObject);
                if (host == null) return;
                Bundle args = (Bundle) HostReflection.callMethod(hook.thisObject, "getArguments");
                HostReflection.callMethod(supplier, "set", ModuleStrings.forHost(host).getString(titleResource(args)));
                hook.setResult(supplier);
            }
        });
        HookInstaller.find(FRAGMENT, loader, ChromeHostResolver.require("settings_view").getName(), LayoutInflater.class, ViewGroup.class, Bundle.class,
                new HookInstaller.Callback("settings_view") {
                    @Override protected void beforeCall(HookInstaller.Call hook) {
                        if (!ours(hook.thisObject)) return;
                        Page page = new Page(hook.thisObject);
                        HostReflection.setAdditionalInstanceField(hook.thisObject, PAGE, page);
                        View content = ui.page(page);
                        if (content != null && android.animation.ValueAnimator.areAnimatorsEnabled()) {
                            content.setAlpha(0.85f);
                            content.animate().alpha(1f).setDuration(150).start();
                        }
                        hook.setResult(content);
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
            if (!ChromeHostResolver.has(key)) {
                io.github.chromix.host.HookStatus.removed(key);
                continue;
            }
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
