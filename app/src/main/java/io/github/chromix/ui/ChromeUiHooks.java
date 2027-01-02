package io.github.chromix.ui;





import io.github.chromix.script.ScriptDownloadPicker;
import io.github.chromix.script.ScriptEngine;
import io.github.chromix.adblock.AdBlockService;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.NtpShortcutsPolicy;
import io.github.chromix.host.PlusHomepage;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.R;
import io.github.chromix.script.ChromeFlag;
import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.util.AttributeSet;
import android.util.Log;
import android.widget.Toast;

import java.util.List;

/** Host UI contracts resolved from the installed APK; missing entry points fail per feature. */
public final class ChromeUiHooks {
    public static final HookStatus.Group[] GROUPS = {HookStatus.Group.MENU, HookStatus.Group.PAGE_INFO, HookStatus.Group.SETTINGS, HookStatus.Group.INSTALL, HookStatus.Group.DOWNLOAD, HookStatus.Group.OMNIBOX, HookStatus.Group.BOTTOM_BAR};
    private static final int MENU_ID = 0x00cf0101;
    private static final int ADBLOCK_MENU_ID = 0x00cf0102;
    private static final String CATEGORY_KEY = "chrome_probe_module";
    private static volatile java.lang.ref.WeakReference<Activity> lastResumed = new java.lang.ref.WeakReference<>(null);
    private ChromeUiHooks() {}

    private static final StartupDrawGate firstDraw = new StartupDrawGate(
            new android.os.Handler(android.os.Looper.getMainLooper()), ChromeHostResolver::firstDrawDeadline);

    public static void releaseStartupDraw() {
        safely(firstDraw::run);
    }

    public static Activity lastResumedActivity() {
        Activity activity = lastResumed.get();
        return activity == null || activity.isFinishing() || activity.isDestroyed() ? null : activity;
    }

    private static void attachStartupGateIfNeeded(Activity a) {
        if (!ChromeHostResolver.ready()
                && ChromixPolicy.PACKAGE.equals(a.getPackageName())
                && "org.chromium.chrome.browser.ChromeTabbedActivity".equals(a.getClass().getName())) {
            safely(() -> ChromeHostResolver.deferInitialization(a.getClass()));
            safely(() -> {
                firstDraw.watch(a.getWindow().getDecorView());
                firstDraw.enableFirstFrame();
            });
        }
    }

    public static Application.ActivityLifecycleCallbacks installLifecycle(NativeScriptUi ui, ScriptEngine engine, AdBlockService adblock) {
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        ChromeHostResolver.onColdStartup(() -> {
            Activity a = lastResumedActivity();
            if (a != null) attachStartupGateIfNeeded(a);
        });
        Application.ActivityLifecycleCallbacks lifecycle = new Application.ActivityLifecycleCallbacks() {
            public void onActivityCreated(Activity a, Bundle b) {
                safely(() -> ui.restoreHostState(a, b));
                safely(() -> ui.notificationIntent(a.getIntent()));
                safely(() -> ui.externalLaunchIntent(a.getIntent()));
            }
            public void onActivityStarted(Activity a) {}
            public void onActivityResumed(Activity a) {
                lastResumed = new java.lang.ref.WeakReference<>(a);
                attachStartupGateIfNeeded(a);
                safely(() -> ChromeQrScan.resumed(a, ui));
                safely(() -> ChromeSearchEngineHooks.onActivityResumed(a, ui));
                safely(() -> NtpShortcutsPolicy.resumed(a));
                safely(() -> ChromeBottomBarHooks.onActivityResumed(a));
                safely(() -> { adblock.observeActivity(a); engine.observeActivity(a); });
                safely(() -> ui.consumeExternalLaunch(a));
            }
            public void onActivityPaused(Activity a) {
                safely(() -> firstDraw.release(a.getWindow().peekDecorView()));
                safely(() -> ChromeQrScan.paused(a));
                safely(() -> NtpShortcutsPolicy.paused(a));
                safely(() -> ChromeSearchEngineHooks.onActivityPaused(a));
                safely(() -> BottomBarMenuSheet.dismissIfActivity(a));
                safely(() -> TabSheet.dismissIfActivity(a));
            }
            public void onActivityStopped(Activity a) {}
            public void onActivitySaveInstanceState(Activity a, Bundle b) { safely(() -> ui.saveHostState(a, b)); }
            public void onActivityDestroyed(Activity a) {
                safely(() -> firstDraw.release(a.getWindow().peekDecorView()));
                safely(() -> ChromeQrScan.destroyed(a));
                safely(() -> ChromeSearchEngineHooks.onActivityDestroyed(a));
                safely(() -> ChromeBottomBarHooks.onActivityDestroyed(a));
                safely(() -> { ScriptDownloadPicker.destroyed(a); ui.destroy(a); });
            }
        };
        ThreadLocal<Integer> intentDepth = ThreadLocal.withInitial(() -> 0);
        HookInstaller.all(android.app.Instrumentation.class, "callActivityOnNewIntent", new HookInstaller.Callback("ui_intent") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                int depth = intentDepth.get();
                intentDepth.set(depth + 1);
                hook.cleanup = () -> {
                    if (depth == 0) intentDepth.remove();
                    else intentDepth.set(depth);
                };
                if (depth > 0) return;
                Intent intent = hook.argument(Intent.class);
                if (intent == null) return;
                safely(() -> ui.notificationIntent(intent));
                safely(() -> ui.externalLaunchIntent(intent));
            }
            @Override protected void afterCall(HookInstaller.Call hook) {
                if (intentDepth.get() > 1 || hook.hasThrowable()) return;
                Activity target = hook.argument(Activity.class);
                if (target == null) return;
                java.lang.ref.WeakReference<Activity> ref = new java.lang.ref.WeakReference<>(target);
                main.post(() -> {
                    Activity live = ref.get();
                    if (live != null && !live.isFinishing() && !live.isDestroyed()) {
                        safely(() -> ui.consumeExternalLaunch(live));
                    }
                });
                main.postDelayed(() -> {
                    Activity live = ref.get();
                    if (live == null || live.isFinishing() || live.isDestroyed()) return;
                    safely(() -> { adblock.observeActivity(live); engine.observeActivity(live); });
                }, 300);
            }
        });
        return lifecycle;
    }

    public static void install(ClassLoader loader, NativeScriptUi ui) {
        safely(() -> ChromeOmniboxHooks.sync(ui));
        syncSearchUi(ui);
        safely(() -> ChromeBottomBarHooks.install(ui));
        installMenu(ui);
        ChromePageInfoHooks.installPlacement(ui);
        syncPageInfo(ui);
        installHostActivityResult(loader, ui);
        installGroup(HookStatus.Group.SETTINGS, () -> installSettings(loader, ui));
        ui.pages.markSettingsAttempted();
        installGroup(HookStatus.Group.INSTALL, () -> {
            try { ChromeScriptInstallHooks.install(loader, ui); }
            catch (Exception failure) { throw new IllegalStateException("Script install hook unavailable", failure); }
        });
    }

    public static void bindOptions(ClassLoader loader, NativeScriptUi ui,
            java.util.function.Consumer<Object> downloadAllowed, java.util.function.LongSupplier remaining) {
        Runnable downloads = () -> ChromeDownloadHooks.sync(loader, ui, downloadAllowed, remaining.getAsLong());
        ui.syncDownloads = downloads;
        ui.store.onChromeChanged(flag -> ui.post(() -> safely(() -> {
            if (flag == ChromeFlag.CONFIRM_DOWNLOAD || flag == ChromeFlag.DOWNLOADER_ENABLED) downloads.run();
            if (!ChromeHostResolver.ready()) return;
            switch (flag) {
                case CUSTOM_SEARCH_ENGINES -> syncSearchEngines(ui);
                case OMNIBOX_ENGINE_BAR -> ChromeSearchEngineHooks.sync(ui);
                case PLUS_HOMEPAGE -> PlusHomepage.sync(ui.store);
                case MANUAL_NTP_SHORTCUTS_ONLY -> NtpShortcutsPolicy.sync(ui.store);
                case HIDE_SEARCH_HISTORY -> ChromeOmniboxHooks.sync(ui);
                case APP_MENU_ENTRY, DOWNLOADER_ENABLED -> installMenu(ui);
                case PAGE_INFO_ENTRY, HIDE_SITE_ABOUT, HIDE_SITE_HISTORY -> syncPageInfo(ui);
                case BOTTOM_ADDRESS_CUSTOM, BOTTOM_ADDRESS_INPUT, BOTTOM_ADDRESS_MENU, BOTTOM_ADDRESS_TABS,
                        BOTTOM_TOOLBAR_CUSTOM, BOTTOM_TOOLBAR_HIDE_TOP_BACK, BOTTOM_TOOLBAR_HIDE_TOP_MENU,
                        BOTTOM_TOOLBAR_MENU, BOTTOM_TOOLBAR_TABS -> syncBars(ui);
                default -> { }
            }
        })));
        long delay = remaining.getAsLong();
        downloads.run();
        if (delay > 0) ui.main.postDelayed(() -> safely(downloads), delay);
    }

    static void syncOptions(NativeScriptUi ui) {
        PlusHomepage.sync(ui.store);
        NtpShortcutsPolicy.sync(ui.store);
        if (ui.syncDownloads != null) ui.syncDownloads.run();
        ChromeOmniboxHooks.sync(ui);
        syncSearchEngines(ui);
        syncPageInfo(ui);
        syncBars(ui);
    }

    private static void syncSearchEngines(NativeScriptUi ui) {
        SearchEnginePolicy.sync(ui.store);
        syncSearchUi(ui);
    }

    private static void syncSearchUi(NativeScriptUi ui) {
        safely(() -> ChromeSearchEngineHooks.sync(ui));
        safely(() -> SiteSearchDialogHooks.sync(ui));
    }

    private static void syncBars(NativeScriptUi ui) {
        safely(() -> ChromeBottomBarHooks.install(ui));
        ChromeBottomBarHooks.refreshAll(ui);
        installMenu(ui);
    }

    private static void syncPageInfo(NativeScriptUi ui) {
        try { ChromePageInfoHooks.install(ui); }
        catch (Throwable failure) { HookStatus.failed("page_info", failure); log(failure); }
    }

    private static void installMenu(NativeScriptUi ui) {
        for (String id : new String[]{"menu_click", "menu_build"}) {
            if (!ChromeCompatibility.enabled(id, HookStatus.Group.MENU, false, false, ui.store::chrome)) {
                HookInstaller.disable(id);
            } else if (!HookStatus.isInstalled(id)) {
                try {
                    if ("menu_click".equals(id)) installMenuClick(ui);
                    else installMenuBuild(ui);
                } catch (Throwable failure) { HookStatus.failed(id, failure); log(failure); }
            }
        }
    }

    private static void installMenuClick(NativeScriptUi ui) {
        // Download routing only needs menu_click, even if the menu model has changed.
        HookInstaller.optionalMethod(ChromeHostResolver.require("menu_click"), new HookInstaller.Callback("menu_click") {
            @Override protected void beforeCall(HookInstaller.Call hook) {
                int id = (Integer) hook.args[0];
                if (!(hook.thisObject instanceof Activity activity)) return;
                if (id == MENU_ID || id == ADBLOCK_MENU_ID) {
                    hook.setResult(true);
                    ui.post(() -> visible(activity, () -> {
                        if (id == MENU_ID) ui.panel(activity);
                        else ui.adblockPanel(activity);
                    }));
                } else if (id != 0 && Boolean.TRUE.equals(hook.args[1])
                        && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
                        && ui.store.externalDownloaderEnabled()
                        && id == ChromeBottomBarHooks.hostId(activity, "downloads_menu_id")
                        && ui.openDownloaderDownloads(activity)) {
                    // Leave offline pages, non-menu calls and failed launches to Chrome.
                    hook.setResult(true);
                }
            }
        });
    }

    private static void installMenuBuild(NativeScriptUi ui) {
        for (String key : new String[]{"menu_build", "menu_group", "menu_builder", "menu_model", "menu_set"}) ChromeHostResolver.require(key);
        for (String key : new String[]{"menu_context", "menu_items", "menu_handler", "menu_model_values", "menu_row_model",
                "menu_key_id", "menu_key_title", "menu_key_description", "menu_key_icon"}) ChromeHostResolver.requireField(key);
        Class<?> item = ChromeHostResolver.requireField("menu_row_model").getDeclaringClass();
        HookInstaller.optionalMethod(ChromeHostResolver.require("menu_build"), new HookInstaller.Callback("menu_build") {
            @Override protected void afterCall(HookInstaller.Call hook) {
                if (hook.hasThrowable() || hook.getResult() == null) return;
                safely(() -> {
                    if (!ui.store.chrome(ChromeFlag.APP_MENU_ENTRY)) return;
                    if ((Integer) ChromeHostResolver.call("menu_group", hook.thisObject) != 0) return;
                    Context context = (Context) ChromeHostResolver.get("menu_context", hook.thisObject);
                    @SuppressWarnings("unchecked") List<Object> rows = (List<Object>) ChromeHostResolver.get("menu_items", hook.getResult());
                    Object idKey = ChromeHostResolver.get("menu_key_id", null);
                    for (Object row : rows) {
                        Object model = ChromeHostResolver.get("menu_row_model", row);
                        @SuppressWarnings("unchecked") java.util.Map<Object, Object> values =
                                (java.util.Map<Object, Object>) ChromeHostResolver.get("menu_model_values", model);
                        if (Integer.valueOf(MENU_ID).equals(values.get(idKey))) return;
                    }
                    for (int menuId : new int[]{MENU_ID, ADBLOCK_MENU_ID}) {
                        String title = ModuleStrings.forHost(context).getString(menuId == MENU_ID ? R.string.userscripts : R.string.adblock);
                        Object builder = ChromeHostResolver.call("menu_builder", null,
                                ChromeHostResolver.get("menu_handler", hook.thisObject), menuId, true);
                        Object model = ChromeHostResolver.call("menu_model", builder);
                        ChromeHostResolver.call("menu_set", model, ChromeHostResolver.get("menu_key_title", null), title);
                        ChromeHostResolver.call("menu_set", model, ChromeHostResolver.get("menu_key_description", null), title);
                        ChromeHostResolver.call("menu_set", model, ChromeHostResolver.get("menu_key_icon", null),
                                ChromeUiIcon.menu(context, menuId == ADBLOCK_MENU_ID));
                        // STANDARD = 0. Chrome installs its own click handler later.
                        rows.add(Math.min(menuId == MENU_ID ? 3 : 4, rows.size()), HostReflection.newInstance(item, model, 0));
                    }
                });
            }
        });
        Log.i(ChromixPolicy.LOG_TAG, "US_MENU_HOOK_READY");
    }

    private static void installHostActivityResult(ClassLoader loader, NativeScriptUi ui) {
        String host = "org.chromium.chrome.browser.ChromeTabbedActivity";
        try {
            Class<?> hostClass = HostReflection.findClass(host, loader);
            HookInstaller.find(host, loader, "onActivityResult", int.class, int.class, Intent.class,
                    new HookInstaller.Callback("settings_result_host") {
                        @Override protected void beforeCall(HookInstaller.Call hook) {
                            if (!hostClass.isInstance(hook.thisObject)) return;
                            safely(() -> {
                                if (ChromeQrScan.result((Activity) hook.thisObject, (Integer) hook.args[0],
                                        (Integer) hook.args[1], (Intent) hook.args[2])
                                        || ScriptDownloadPicker.result((Activity) hook.thisObject, (Integer) hook.args[0],
                                        (Integer) hook.args[1], (Intent) hook.args[2])
                                        || ui.activityResult((Activity) hook.thisObject, (Integer) hook.args[0],
                                        (Integer) hook.args[1], (Intent) hook.args[2])) hook.setResult(null);
                            });
                        }
                    });
            ScriptDownloadPicker.host(hostClass);
        } catch (Throwable failure) {
            HookStatus.failed("settings_result_host", failure);
            log(failure);
        }
    }

    private static void installSettings(ClassLoader loader, NativeScriptUi ui) {
        for (String key : new String[]{"settings_main", "settings_screen", "fragment_context", "preference_find",
                "preference_add", "preference_key", "preference_title", "preference_summary", "preference_order", "preference_extras"}) ChromeHostResolver.require(key);
        for (String key : new String[]{"preference_order_value", "preference_children", "preference_fragment"}) ChromeHostResolver.requireField(key);
        ui.pages.install();
        Class<?> preference = HostReflection.findClass("org.chromium.components.browser_ui.settings.ChromeBasePreference", loader);
        HookInstaller.method(ChromeHostResolver.require("settings_main"), new HookInstaller.Callback("settings_main") {
                    @Override protected void afterCall(HookInstaller.Call hook) {
                        if (hook.hasThrowable()) return;
                        safely(() -> {
                            Object screen = ChromeHostResolver.call("settings_screen", hook.thisObject);
                            if (screen == null) return;
                            Context context = (Context) ChromeHostResolver.call("fragment_context", hook.thisObject);
                            if (ChromeHostResolver.call("preference_find", screen, CATEGORY_KEY) != null) return;
                            Object category = HostReflection.newInstance(HostReflection.findClass(
                                    "org.chromium.components.browser_ui.settings.ChromeBasePreferenceCategory", loader), context);
                            ChromeHostResolver.call("preference_key", category, CATEGORY_KEY);
                            ChromeHostResolver.call("preference_title", category, "chromix");
                            ChromeHostResolver.call("preference_order", category, beforeBasics(screen));
                            ChromeHostResolver.call("preference_add", screen, category);
                            var strings = ModuleStrings.forHost(context);
                            addSetting(preference, category, context, "scripts", strings.getString(R.string.userscripts), "", 0);
                            addSetting(preference, category, context, "adblock", strings.getString(R.string.adblock), "", 1);
                            addSetting(preference, category, context, "module", strings.getString(R.string.module_settings), "", 2);
                            Log.i(ChromixPolicy.LOG_TAG, "US_SETTINGS_ENTRY_ADDED");
                        });
                    }
                });
        String settings = "org.chromium.chrome.browser.settings.SettingsActivity";
        Class<?> hostClass = HostReflection.findClass(settings, loader);
        HookInstaller.find(settings, loader, "onActivityResult", int.class, int.class, Intent.class,
                new HookInstaller.Callback("settings_result_activity") {
                    @Override protected void beforeCall(HookInstaller.Call hook) {
                        if (!hostClass.isInstance(hook.thisObject)) return;
                        safely(() -> {
                            if (ChromeQrScan.result((Activity) hook.thisObject, (Integer) hook.args[0],
                                    (Integer) hook.args[1], (Intent) hook.args[2])
                                    || ScriptDownloadPicker.result((Activity) hook.thisObject, (Integer) hook.args[0],
                                    (Integer) hook.args[1], (Intent) hook.args[2])
                                    || ui.activityResult((Activity) hook.thisObject, (Integer) hook.args[0],
                                    (Integer) hook.args[1], (Intent) hook.args[2])) hook.setResult(null);
                        });
                    }
                });
        ScriptDownloadPicker.host(hostClass);
        Log.i(ChromixPolicy.LOG_TAG, "US_SETTINGS_HOOK_READY");
    }

    private static int beforeBasics(Object screen) {
        // Reserve a slot immediately before Chrome's named Basics category.
        Object basics = ChromeHostResolver.call("preference_find", screen, "basics_section");
        if (basics == null) throw new IllegalStateException("Missing Chrome basics section");
        int order = (Integer) ChromeHostResolver.get("preference_order_value", basics);
        @SuppressWarnings("unchecked") List<Object> children =
                (List<Object>) ChromeHostResolver.get("preference_children", screen);
        for (Object child : children) {
            int current = (Integer) ChromeHostResolver.get("preference_order_value", child);
            if (current >= order && current < Integer.MAX_VALUE) {
                ChromeHostResolver.call("preference_order", child, current + 1);
            }
        }
        return order;
    }

    private static void addSetting(Class<?> preference, Object screen, Context context,
            String key, String title, String summary, int order) {
        if (ChromeHostResolver.call("preference_find", screen, key) != null) return;
        Object row = HostReflection.newInstance(preference,
                new Class<?>[]{Context.class, AttributeSet.class}, context, null);
        ChromeHostResolver.call("preference_key", row, key);
        ChromeHostResolver.call("preference_title", row, title);
        if (summary != null && !summary.isEmpty()) {
            ChromeHostResolver.call("preference_summary", row, summary);
        }
        ChromeHostResolver.call("preference_order", row, order);
        ChromeHostResolver.set("preference_fragment", row, ChromeSettingsPages.fragment(key));
        ((Bundle) ChromeHostResolver.call("preference_extras", row)).putString(ChromeSettingsPages.ROUTE, key);
        ChromeHostResolver.call("preference_add", screen, row);
    }

    private static void visible(Activity activity, Runnable action) {
        try { if (!activity.isFinishing() && !activity.isDestroyed()) action.run(); }
        catch (Throwable failure) {
            log(failure); Toast.makeText(activity, ModuleStrings.forHost(activity).getString(R.string.open_scripts_failed), Toast.LENGTH_LONG).show();
        }
    }
    private static void safely(Runnable action) {
        try { action.run(); } catch (Throwable failure) { log(failure); }
    }
    private static void installGroup(HookStatus.Group group, Runnable action) {
        try { action.run(); }
        catch (Throwable failure) { HookStatus.unavailable(group, failure, false); log(failure); }
    }
    private static void log(Throwable failure) {
        HookInstaller.error(failure);
        Log.i(ChromixPolicy.LOG_TAG, "US_UI_FAILED type=" + failure.getClass().getName());
        if (failure instanceof LinkageError) Log.i(ChromixPolicy.LOG_TAG, "US_UI_LINKAGE " + failure.getMessage());
        for (StackTraceElement frame : failure.getStackTrace()) {
            if (frame.getClassName().startsWith("io.github.chromix")) Log.i(ChromixPolicy.LOG_TAG, "US_UI_AT " + frame);
        }
    }
}
