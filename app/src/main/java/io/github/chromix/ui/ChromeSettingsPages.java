package io.github.chromix.ui;


import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HostReflection;
import io.github.chromix.R;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.WeakHashMap;

/** Tagged host fragments participate in Chrome's real settings back stack and toolbar. */
final class ChromeSettingsPages {
    static final String FRAGMENT = "org.chromium.chrome.browser.settings.search.EmptyFragment";
    static final String ROUTE = "io.github.chromix.PAGE";
    private static final String PAGE = "io.github.chromix.page_state";
    private static final String TITLE = "io.github.chromix.title_supplier";
    private static final String LAUNCHER_ACTIVITY = "org.chromium.chrome.browser.document.ChromeLauncherActivity";
    private static final long EXTERNAL_LAUNCH_TTL_MS = 10_000L;
    private static final long COLD_START_WAIT_MS = 1_500L;
    private ClassLoader loader;
    private final NativeScriptUi ui;
    private volatile boolean installed;
    private volatile boolean settingsAttempted;
    private String pendingExternalRoute;
    private long pendingExternalExpiresAt;
    private WeakReference<Activity> deferredActivity;
    private String deferredRoute;
    private Runnable deferredFallbackTask;
    private final Map<Activity, FallbackHost> fallbackHosts = new WeakHashMap<>();

    final class Page {
        final Object fragment;
        final Activity activity;
        final Bundle args;
        private final Runnable fallbackClose;
        Runnable refresh = () -> {};
        Runnable saveState = () -> {};
        Runnable close;
        boolean leaving;
        boolean active;
        boolean interceptBack;
        OnBackInvokedCallback back;
        Page(Object fragment) {
            this(fragment, (Activity) ChromeHostResolver.call("fragment_activity", fragment),
                    (Bundle) HostReflection.callMethod(fragment, "getArguments"), null);
        }
        Page(Object fragment, Activity activity, Bundle args) {
            this(fragment, activity, args, null);
        }
        Page(Object fragment, Activity activity, Bundle args, Runnable fallbackClose) {
            this.fragment = fragment;
            this.activity = activity;
            this.args = args;
            this.fallbackClose = fallbackClose;
            close = this::finish;
        }
        void finish() {
            leaving = true;
            unregisterBack();
            if (fallbackClose != null) {
                fallbackClose.run();
                return;
            }
            Object navigation = navigation(activity);
            ChromeHostResolver.call("settings_close", navigation, fragment);
        }
        void unregisterBack() {
            if (back != null && Build.VERSION.SDK_INT >= 33) {
                activity.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
                back = null;
            }
        }
        void guardBack() {
            if (fallbackClose != null || !handlesBack() || leaving || back != null
                    || Build.VERSION.SDK_INT < 33) return;
            back = () -> close.run();
            activity.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT + 1, back);
        }
        boolean handlesBack() { return interceptBack || "editor".equals(args.getString(ROUTE)); }
        Dialog dialog(String title) { return ui.dialog(activity, title, false); }
    }

    ChromeSettingsPages(ClassLoader loader, NativeScriptUi ui) { this.loader = loader; this.ui = ui; }

    void attachLoader(ClassLoader loader) { this.loader = loader; }

    void externalLaunchIntent(Intent intent) {
        String route = ModuleSettingsLaunch.consumeVerifiedRoute(intent);
        if (route == null) return;
        pendingExternalRoute = route;
        pendingExternalExpiresAt = SystemClock.uptimeMillis() + EXTERNAL_LAUNCH_TTL_MS;
    }

    void consumeExternalLaunch(Activity activity) {
        if (pendingExternalRoute == null || !ui.alive(activity)) return;
        if (SystemClock.uptimeMillis() > pendingExternalExpiresAt) {
            pendingExternalRoute = null;
            return;
        }
        if (LAUNCHER_ACTIVITY.equals(activity.getClass().getName())) return;
        String route = pendingExternalRoute;
        pendingExternalRoute = null;
        openExternal(activity, route);
    }

    void openExternal(Activity activity, String route) {
        if (settingsAttempted) {
            openExternalNow(activity, route);
            return;
        }
        cancelDeferredExternal();
        deferredActivity = new WeakReference<>(activity);
        deferredRoute = route;
        deferredFallbackTask = () -> {
            Activity target = deferredActivity == null ? null : deferredActivity.get();
            String nextRoute = deferredRoute;
            cancelDeferredExternal();
            if (target != null && nextRoute != null && ui.alive(target)
                    && target == ChromeUiHooks.lastResumedActivity()) {
                openExternalNow(target, nextRoute);
            }
        };
        ui.main.postDelayed(deferredFallbackTask, COLD_START_WAIT_MS);
    }

    void markSettingsAttempted() {
        settingsAttempted = true;
        ui.post(() -> {
            if (deferredRoute == null) return;
            Activity target = deferredActivity == null ? null : deferredActivity.get();
            String route = deferredRoute;
            cancelDeferredExternal();
            if (target != null && ui.alive(target) && target == ChromeUiHooks.lastResumedActivity()) {
                openExternalNow(target, route);
            }
        });
    }

    private void cancelDeferredExternal() {
        if (deferredFallbackTask != null) {
            ui.main.removeCallbacks(deferredFallbackTask);
            deferredFallbackTask = null;
        }
        deferredActivity = null;
        deferredRoute = null;
    }

    private void openExternalNow(Activity activity, String route) {
        if (!ui.alive(activity)) return;
        if (installed && loader != null) {
            try {
                openFromPanel(activity, route);
                return;
            } catch (RuntimeException | LinkageError ignored) {
                // Fall back to the pure-Android dialog host if Chrome settings navigation failed.
            }
        }
        openFallback(activity, args(route));
    }

    void destroy(Activity activity) {
        if (deferredActivity != null && deferredActivity.get() == activity) {
            cancelDeferredExternal();
        }
        FallbackHost host = fallbackHosts.remove(activity);
        if (host != null) host.dismissSilently();
    }

    private Object navigation(Context context) {
        return ChromeHostResolver.call("settings_navigation", null, context);
    }
    static Bundle args(String route) { Bundle args = new Bundle(); args.putString(ROUTE, route); return args; }
    static String fragment(String route) {
        return FRAGMENT;
    }
    void open(Activity activity, String route) { open(activity, args(route)); }
    void open(Activity activity, Bundle args) {
        FallbackHost host = fallbackHosts.get(activity);
        if (host != null && host.isShowing()) {
            host.push(args);
            return;
        }
        if (installed && loader != null) {
            try {
                // The same navigation factory used by Chrome preferences; no extra window/Activity animation.
                ChromeHostResolver.call("settings_open", navigation(activity), activity,
                        HostReflection.findClass(fragment(args.getString(ROUTE)), loader), args, true);
                return;
            } catch (RuntimeException | LinkageError ignored) {
                // Fall back to the standalone dialog host if Chrome navigation broke.
            }
        }
        openFallback(activity, args);
    }
    void openFromPanel(Activity activity, String route) {
        if (!installed || loader == null) {
            openFallback(activity, args(route));
            return;
        }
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

    void openFallback(Activity activity, Bundle args) {
        if (!ui.alive(activity)) return;
        FallbackHost host = fallbackHosts.get(activity);
        if (host != null && host.isShowing()) {
            host.push(args);
            return;
        }
        FallbackHost created = new FallbackHost(activity);
        if (created.show(args)) {
            fallbackHosts.put(activity, created);
        }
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
        return titleResource(args.getString(ROUTE, ""), args.containsKey("scriptId"));
    }
    static int titleResource(String route, boolean hasScriptId) {
        return switch (route == null ? "" : route) {
            case "scripts" -> R.string.userscripts;
            case "detail" -> R.string.details;
            case "adblock" -> R.string.adblock;
            case "adblock_requests" -> R.string.requests;
            case "adblock_subscriptions" -> R.string.subscriptions;
            case "adblock_rules" -> R.string.rules;
            case "adblock_sites" -> R.string.sites;
            case "module_log" -> R.string.module_log;
            case "request_log" -> R.string.network_log;
            case "script_log" -> R.string.script_log;
            case "module" -> R.string.module_settings;
            case "chrome_settings" -> R.string.chrome_settings;
            case "downloader_settings" -> R.string.chrome_settings;
            case "script_settings" -> R.string.script_settings;
            case "incognito_settings" -> R.string.incognito_settings;
            case "hooks" -> R.string.hooks;
            case "backups" -> R.string.backups;
            case "site_controls_settings" -> R.string.site_controls;
            case "search_engine_settings" -> R.string.custom_search_engines;
            case BottomBarSettingsPage.TOOLBAR_ROUTE -> R.string.bottom_toolbar;
            case BottomBarSettingsPage.ADDRESS_ROUTE -> R.string.bottom_address;
            case BottomBarSettingsPage.MENU_ORDER_ROUTE -> R.string.bottom_menu_order;
            case "editor" -> hasScriptId ? R.string.edit_script : R.string.install_script;
            default -> R.string.app_name;
        };
    }
    static Object newTitleSupplier(Class<?> type, String title) {
        try {
            Object supplier = HostReflection.newInstance(type, new Class<?>[0], new Object[0]);
            HostReflection.callMethod(supplier, "set", title);
            return supplier;
        } catch (HostReflection.Failure missingNoArg) {
            return HostReflection.newInstance(type, new Class<?>[]{Object.class}, (Object) title);
        }
    }

    static Object titleSupplier(Object fragment, String title, java.util.function.Supplier<Object> create) {
        Object existing = HostReflection.getAdditionalInstanceField(fragment, TITLE);
        if (existing != null) {
            updateTitleSupplier(existing, title);
            return existing;
        }
        Object created = create.get();
        HostReflection.setAdditionalInstanceField(fragment, TITLE, created);
        return created;
    }
    private static void updateTitleSupplier(Object supplier, String title) {
        try {
            HostReflection.callMethod(supplier, "set", title);
        } catch (HostReflection.Failure ignored) {
            // Inline suppliers in unit tests may only expose an initial-value constructor.
        }
    }
    private static void applyStandaloneTitle(Page page) {
        if (page == null || page.activity == null) return;
        Intent intent = page.activity.getIntent();
        if (intent == null || !intent.getBooleanExtra("show_fragment_standalone", false)) return;
        page.activity.setTitle(ModuleStrings.forHost(page.activity).getString(titleResource(page.args)));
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
                Context host = (Context) ChromeHostResolver.call("fragment_activity", hook.thisObject);
                if (host == null) return;
                Bundle args = (Bundle) HostReflection.callMethod(hook.thisObject, "getArguments");
                String title = ModuleStrings.forHost(host).getString(titleResource(args));
                Object supplier = titleSupplier(hook.thisObject, title, () -> {
                    if (inlineTitle) {
                        return newTitleSupplier(ChromeHostResolver.require("settings_title_inline").getDeclaringClass(), title);
                    }
                    Object created = ChromeHostResolver.call("settings_title_factory", null);
                    HostReflection.callMethod(created, "set", title);
                    return created;
                });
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
                    if (page.active) { applyStandaloneTitle(page); page.refresh.run(); page.guardBack(); }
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
        installed = true;
    }

    /** Full-screen Material 3 dialog host used when Chrome's SettingsActivity hooks are unavailable. */
    private final class FallbackHost {
        private record Entry(Page page, View view) { }

        private final Activity activity;
        private final Context context;
        private final Dialog dialog;
        private final TextView titleView;
        private final FrameLayout container;
        private final ArrayDeque<Entry> stack = new ArrayDeque<>();
        private OnBackInvokedCallback dialogBack;

        FallbackHost(Activity activity) {
            this.activity = activity;
            this.context = NativeUi.settingsContext(activity);
            this.dialog = ui.dialog(activity, ModuleStrings.string(context, R.string.module_settings), false);

            int surface = NativeUi.surface(context);
            int primary = NativeUi.color(context, android.R.attr.textColorPrimary);
            int dividerColor = NativeUi.divider(context);

            LinearLayout root = new LinearLayout(context);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setBackgroundColor(surface);
            NativeUi.applySystemBarInsets(root);

            LinearLayout toolbar = new LinearLayout(context);
            toolbar.setOrientation(LinearLayout.HORIZONTAL);
            toolbar.setGravity(Gravity.CENTER_VERTICAL);
            toolbar.setMinimumHeight(NativeUi.dp(context, 56));
            toolbar.setPadding(NativeUi.dp(context, 4), NativeUi.dp(context, 4),
                    NativeUi.dp(context, 16), NativeUi.dp(context, 4));
            toolbar.setBackgroundColor(surface);

            Button back = ui.material.button(context, false);
            back.setMinWidth(0);
            back.setMinimumWidth(0);
            back.setMinHeight(0);
            back.setMinimumHeight(0);
            back.setPadding(0, 0, 0, 0);
            back.setBackgroundTintList(null);
            back.setBackground(new RippleDrawable(
                    android.content.res.ColorStateList.valueOf((primary & 0xffffff) | 0x20000000),
                    null, NativeUi.shape(context, Color.WHITE, 24)));
            back.setTextColor(NativeUi.enabledColors(primary));
            NativeUi.centeredIcon(back, Icon.BACK);
            String backLabel = ModuleStrings.string(context, R.string.back);
            back.setContentDescription(backLabel);
            back.setTooltipText(backLabel);
            back.setOnClickListener(v -> handleBack());
            int touch = NativeUi.dp(context, 48);
            toolbar.addView(back, new LinearLayout.LayoutParams(touch, touch));

            titleView = new TextView(context);
            titleView.setTextSize(20);
            titleView.setTextColor(primary);
            titleView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            titleView.setSingleLine(true);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setAccessibilityHeading(true);
            LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            titleLp.setMarginStart(NativeUi.dp(context, 8));
            toolbar.addView(titleView, titleLp);

            root.addView(toolbar, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            View divider = new View(context);
            divider.setBackgroundColor(dividerColor);
            root.addView(divider, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, NativeUi.dp(context, 1) / 2)));

            container = new FrameLayout(context);
            root.addView(container, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            dialog.setContentView(root);
            dialog.setCanceledOnTouchOutside(false);
            dialog.setOnKeyListener((d, keyCode, event) -> {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.getAction() == KeyEvent.ACTION_UP) {
                    handleBack();
                    return true;
                }
                return false;
            });
            dialog.setOnDismissListener(ignored -> cleanup());
        }

        boolean show(Bundle args) {
            push(args);
            Window window = dialog.getWindow();
            int surface = NativeUi.surface(context);
            boolean dark = NativeUi.dark(context);
            if (window != null) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
                window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                window.setStatusBarColor(surface);
                window.setNavigationBarColor(surface);
                window.setBackgroundDrawable(new ColorDrawable(surface));
                window.setElevation(0f);
                window.setGravity(Gravity.FILL);
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                        | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
                View decor = window.getDecorView();
                decor.setPadding(0, 0, 0, 0);
                decor.setBackgroundColor(surface);
                if (Build.VERSION.SDK_INT >= 30) {
                    WindowInsetsController controller = window.getInsetsController();
                    if (controller != null) {
                        int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                        controller.setSystemBarsAppearance(dark ? 0 : light, light);
                    }
                }
            }
            if (!NativeUi.showDialog(activity, dialog)) {
                cleanup();
                return false;
            }
            if (window != null) {
                window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            }
            if (Build.VERSION.SDK_INT >= 33) {
                dialogBack = this::handleBack;
                dialog.getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, dialogBack);
            }
            return true;
        }

        boolean isShowing() { return dialog.isShowing(); }

        void push(Bundle args) {
            Entry current = stack.peek();
            if (current != null) {
                current.page.active = false;
                current.page.saveState.run();
            }
            Bundle copy = args == null ? new Bundle() : new Bundle(args);
            Page page = new Page(null, activity, copy, this::pop);
            View content = ui.page(page);
            stack.push(new Entry(page, content));
            display(page, content);
            page.active = true;
            page.refresh.run();
        }

        private void handleBack() {
            Entry current = stack.peek();
            if (current != null && !current.page.leaving) {
                current.page.close.run();
            } else {
                pop();
            }
        }

        private void pop() {
            Entry current = stack.poll();
            if (current != null) {
                current.page.leaving = true;
                current.page.active = false;
                current.page.saveState.run();
            }
            Entry previous = stack.peek();
            if (previous == null) {
                if (dialog.isShowing()) dialog.dismiss();
                return;
            }
            display(previous.page, previous.view);
            previous.page.active = true;
            previous.page.refresh.run();
        }

        private void display(Page page, View content) {
            titleView.setText(ModuleStrings.string(context, titleResource(page.args)));
            container.removeAllViews();
            if (content.getParent() instanceof ViewGroup parent) parent.removeView(content);
            container.addView(content, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        void dismissSilently() {
            if (dialog.isShowing()) dialog.dismiss();
            cleanup();
        }

        private void cleanup() {
            if (dialogBack != null && Build.VERSION.SDK_INT >= 33) {
                try { dialog.getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(dialogBack); }
                catch (RuntimeException ignored) { }
                dialogBack = null;
            }
            while (!stack.isEmpty()) {
                Entry entry = stack.poll();
                entry.page.leaving = true;
                entry.page.active = false;
                entry.page.saveState.run();
            }
            fallbackHosts.remove(activity, this);
        }
    }
}
