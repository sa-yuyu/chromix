// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewStub;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import io.github.chromix.R;
import io.github.chromix.core.ChromixPolicy;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HostReflection;
import io.github.chromix.script.BottomToolbarConfig;
import io.github.chromix.script.ChromeFlag;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** Customizes the native BottomBarView after Chrome has selected its layout. */
final class ChromeBottomBarHooks {
    private static final String ID_LAYOUT = "bottom_bar_layout";
    private static final String ID_NAV = "bottom_bar_nav_sync";
    private static final String ID_TOP_HIDE = "bottom_bar_top_hide";
    private static final String ID_MENU = "bottom_bar_menu_sheet";

    private static final int[] NATIVE_SLOT_IDS = {0, 1, 2, 4, 5};
    private static final int SLOT_HOME = 0;
    private static final int SLOT_TAB_SWITCHER = 1;
    private static final int SLOT_APP_MENU = 2;
    private static final int SLOT_NEW_TAB = 4;

    private static volatile boolean installed;
    private static volatile boolean navSyncScheduled;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static final WeakHashMap<View, BarState> bars = new WeakHashMap<>();
    private static final WeakHashMap<View, WeakReference<BarState>> containerOwner = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> toolbars = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> locationBars = new WeakHashMap<>();
    private static boolean updatingTopBack;
    private static final WeakHashMap<Object, WeakReference<View>> topMenuControllers = new WeakHashMap<>();
    private static final WeakHashMap<Activity, WeakReference<Object>> delegatesByActivity = new WeakHashMap<>();

    private static NativeScriptUi activeUi;
    private static volatile boolean layoutReady;
    private static volatile boolean navReady;
    private static volatile boolean topHideReady;
    private static volatile boolean menuReady;

    private ChromeBottomBarHooks() {}

    static boolean isNativeBottomBarEnabled(Context context) {
        if (context == null || !ChromeHostResolver.has("bottom_bar_enabled")) return false;
        try {
            return Boolean.TRUE.equals(ChromeHostResolver.call("bottom_bar_enabled", null, context));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Object menuDelegate(Activity activity) {
        if (activity == null) return null;
        WeakReference<Object> ref = delegatesByActivity.get(activity);
        Object cached = ref == null ? null : ref.get();
        if (cached != null) return cached;
        if (ChromeHostResolver.has("activity_root_ui")
                && ChromeHostResolver.has("root_ui_menu_coord")
                && ChromeHostResolver.has("menu_coord_delegate")) {
            try {
                Object rootUi = ChromeHostResolver.get("activity_root_ui", activity);
                if (rootUi != null) {
                    Object coord = ChromeHostResolver.get("root_ui_menu_coord", rootUi);
                    if (coord != null) {
                        Object delegate = ChromeHostResolver.get("menu_coord_delegate", coord);
                        if (delegate != null) {
                            delegatesByActivity.put(activity, new WeakReference<>(delegate));
                            return delegate;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    static void onActivityResumed(Activity activity) {
        if (!installed || activeUi == null || activity == null) return;
        MAIN.post(() -> {
            if (!activeUi.alive(activity)) return;
            scanActivityViews(activity, activeUi);
            NewTabAddressBar.resume(activity);
        });
    }

    static void onActivityDestroyed(Activity activity) {
        if (activity == null) return;
        BottomBarMenuSheet.dismissIfActivity(activity);
        TabSheet.dismissIfActivity(activity);
        BottomAddressBarHooks.unbind(activity);
        delegatesByActivity.remove(activity);
        bars.entrySet().removeIf(entry -> {
            Activity owner = unwrapActivity(entry.getKey().getContext());
            return owner == null || owner == activity;
        });
        containerOwner.entrySet().removeIf(entry -> {
            Activity owner = unwrapActivity(entry.getKey().getContext());
            return owner == null || owner == activity;
        });
        toolbars.entrySet().removeIf(entry -> {
            Activity owner = unwrapActivity(entry.getKey().getContext());
            return owner == null || owner == activity;
        });
        locationBars.entrySet().removeIf(entry -> {
            Activity owner = unwrapActivity(entry.getKey().getContext());
            return owner == null || owner == activity;
        });
        topMenuControllers.entrySet().removeIf(entry -> {
            View tb = entry.getValue().get();
            Activity owner = tb == null ? null : unwrapActivity(tb.getContext());
            return tb == null || owner == null || owner == activity;
        });
    }

    static synchronized void install(NativeScriptUi ui) {
        activeUi = ui;
        boolean toolbar = ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);
        boolean address = ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM);
        if (toolbar) {
            if (!layoutReady) installLayoutGroup(ui);
            if (!navReady) installNavSyncGroup(ui);
            if (!topHideReady) {
                if (layoutReady && navReady) installTopHideGroup(ui);
                else HookStatus.failed(ID_TOP_HIDE, new IllegalStateException("Bottom navigation unavailable"));
            }
        } else {
            if (!layoutReady) HookStatus.disabled(ID_LAYOUT);
            if (!navReady) HookStatus.disabled(ID_NAV);
            if (!topHideReady) HookStatus.disabled(ID_TOP_HIDE);
        }
        boolean firstAddressInstall = BottomAddressBarHooks.install(ui, address);
        if (!menuReady) {
            if ((toolbar && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_MENU))
                    || (address && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU))) {
                installMenuDelegateGroup();
            } else HookStatus.disabled(ID_MENU);
        }
        installed = layoutReady || BottomAddressBarHooks.needsRefresh();
        if (installed && (toolbar || address)) {
            Log.i(ChromixPolicy.LOG_TAG, "US_BOTTOM_BAR_HOOKS layout=" + layoutReady
                    + " nav=" + navReady + " topHide=" + topHideReady + " menu=" + menuReady);
            Activity resumed = ChromeUiHooks.lastResumedActivity();
            if (resumed != null) {
                if (firstAddressInstall && ui.alive(resumed)
                        && "org.chromium.chrome.browser.ChromeTabbedActivity".equals(resumed.getClass().getName())) {
                    try {
                        NewTabAddressBar.refreshAfterScan(resumed);
                    } catch (Exception | LinkageError failure) {
                        HookStatus.error(NewTabAddressBar.ID, failure);
                    }
                }
                if (ui.alive(resumed)) scanActivityViews(resumed, ui);
            }
        }
    }

    static void refreshAll(NativeScriptUi ui) {
        activeUi = ui;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            MAIN.post(() -> refreshAll(ui));
            return;
        }
        boolean address = ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM);
        boolean toolbar = ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);
        if (!(toolbar && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_TABS))
                && !(address && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS))) TabSheet.reset();
        if (!(toolbar && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_MENU))
                && !(address && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU))) BottomBarMenuSheet.dismissActive();
        if (!address) BottomAddressBarHooks.unbindAll();
        else if (!ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS)) BottomAddressBarHooks.unbindTabs();
        else {
            Activity resumed = ChromeUiHooks.lastResumedActivity();
            if (resumed != null) safely(() -> BottomAddressBarHooks.refresh(resumed, ui));
        }
        for (BarState state : new ArrayList<>(bars.values())) {
            safely(() -> {
                applySlots(state, ui);
                syncNavForState(state, ui);
            });
        }
        if (topHideReady) {
            boolean customOn = ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);
            boolean hideBack = customOn && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK);
            for (View tb : new ArrayList<>(toolbars.keySet())) {
                safely(() -> ChromeHostResolver.call("toolbar_phone_update_menu", tb));
            }
            for (View lb : new ArrayList<>(locationBars.keySet())) {
                if (hideBack && isNativeBottomBarEnabled(lb.getContext())) {
                    setTopBackVisible(lb, false);
                } else if (Boolean.TRUE.equals(locationBars.get(lb))) {
                    setTopBackVisible(lb, true);
                }
            }
        }
    }

    private static void scanActivityViews(Activity activity, NativeScriptUi ui) {
        if (activity == null || !ui.alive(activity) || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (decor == null) return;
        safely(() -> BottomAddressBarHooks.refresh(activity, ui));
        Class<?> barClass = layoutReady && ChromeHostResolver.has("bottom_bar_inflate")
                ? ChromeHostResolver.require("bottom_bar_inflate").getDeclaringClass() : null;
        Class<?> tbClass = topHideReady && ChromeHostResolver.has("toolbar_phone_show_back")
                ? ChromeHostResolver.require("toolbar_phone_show_back").getDeclaringClass() : null;
        Class<?> lbClass = topHideReady && ChromeHostResolver.has("location_bar_set_back_visible")
                ? ChromeHostResolver.require("location_bar_set_back_visible").getDeclaringClass() : null;
        if (barClass == null && tbClass == null && lbClass == null) return;
        boolean hideBack = shouldHideTopBack(activity, ui);
        walkViews(decor, barClass, tbClass, lbClass, hideBack, ui);
    }

    private static void walkViews(View view, Class<?> barClass, Class<?> tbClass, Class<?> lbClass,
            boolean hideBack, NativeScriptUi ui) {
        if (barClass != null && barClass.isInstance(view) && view instanceof LinearLayout bar) {
            safely(() -> {
                BarState state = ensureBar(bar);
                applySlots(state, ui);
                syncNavForState(state, ui);
            });
        }
        if (tbClass != null && tbClass.isInstance(view)) {
            toolbars.put(view, Boolean.TRUE);
            safely(() -> {
                Object ctrl = ChromeHostResolver.get("toolbar_phone_menu_ctrl", view);
                if (ctrl != null) topMenuControllers.put(ctrl, new WeakReference<>(view));
                ChromeHostResolver.call("toolbar_phone_update_menu", view);
            });
        }
        if (lbClass != null && lbClass.isInstance(view)) {
            locationBars.putIfAbsent(view, null);
            if (hideBack) {
                setTopBackVisible(view, false);
            } else if (Boolean.TRUE.equals(locationBars.get(view))) {
                setTopBackVisible(view, true);
            }
        }
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                walkViews(group.getChildAt(i), barClass, tbClass, lbClass, hideBack, ui);
            }
        }
    }

    private static void installLayoutGroup(NativeScriptUi ui) {
        try {
            Method inflate = ChromeHostResolver.require("bottom_bar_inflate");
            Method layout = ChromeHostResolver.require("bottom_bar_layout");
            Method setSlotVisible = ChromeHostResolver.require("bottom_bar_set_slot_visible");
            Method applyTheme = ChromeHostResolver.require("bottom_bar_apply_theme");
            Method btnTint = ChromeHostResolver.require("bottom_bar_btn_tint");
            Method hostAttach = ChromeHostResolver.require("bottom_bar_host_attach");
            Method iphShow = ChromeHostResolver.require("bottom_bar_iph_show");
            ChromeHostResolver.require("bottom_bar_slot_container");
            ChromeHostResolver.require("bottom_bar_host_notify");
            ChromeHostResolver.requireField("bottom_bar_btn_child");
            ChromeHostResolver.requireField("bottom_bar_host_coordinator");
            ChromeHostResolver.requireField("bottom_bar_coord_view");

            Map<Method, HookInstaller.Callback> group = new LinkedHashMap<>();
            group.put(inflate, new AltCallback(ID_LAYOUT) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !(hook.thisObject instanceof LinearLayout bar)) return;
                    safely(() -> {
                        BarState state = ensureBar(bar);
                        applySlots(state, ui);
                        syncNavForState(state, ui);
                    });
                }
            });
            group.put(layout, new AltCallback(ID_LAYOUT) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !(hook.thisObject instanceof LinearLayout bar)) return;
                    safely(() -> {
                        BarState state = bars.get(bar);
                        if (state != null) syncPaddingAndRippleInsets(state);
                    });
                }
            });
            group.put(setSlotVisible, new AltCallback(ID_LAYOUT) {
                @Override protected void beforeCall(HookInstaller.Call hook) {
                    if (!(hook.thisObject instanceof LinearLayout bar)) return;
                    BarState state = bars.get(bar);
                    if (state == null) return;
                    int slotId = (Integer) hook.args[0];
                    boolean visible = Boolean.TRUE.equals(hook.args[1]);
                    state.nativeRequestedVisible.put(slotId, visible);
                    if (state.customized && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM) && isNativeBottomBarEnabled(bar.getContext())) {
                        // Keep Chrome from reviving hidden native slots or hiding our active reused slot.
                        hook.setResult(null);
                    }
                }
            });
            group.put(applyTheme, new AltCallback(ID_LAYOUT) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !(hook.thisObject instanceof LinearLayout bar)) return;
                    safely(() -> {
                        BarState state = bars.get(bar);
                        if (state == null) return;
                        state.lastTintType = (Integer) hook.args[0];
                        syncThemeToCustomButtons(state);
                    });
                }
            });
            group.put(btnTint, new AltCallback(ID_LAYOUT) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !(hook.thisObject instanceof View container)) return;
                    WeakReference<BarState> ref = containerOwner.get(container);
                    BarState state = ref == null ? null : ref.get();
                    if (state == null) return;
                    safely(() -> {
                        ColorStateList tint = (ColorStateList) hook.args[0];
                        int type = (Integer) hook.args[1];
                        boolean typeChanged = state.lastTintType != type;
                        state.lastTintList = tint;
                        state.lastTintType = type;
                        if (typeChanged) syncThemeToCustomButtons(state);
                        else applyTintOnly(state, tint);
                    });
                }
            });
            group.put(hostAttach, new AltCallback(ID_LAYOUT) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || hook.thisObject == null) return;
                    safely(() -> {
                        Object coord = ChromeHostResolver.get("bottom_bar_host_coordinator", hook.thisObject);
                        if (coord == null) return;
                        Object view = ChromeHostResolver.get("bottom_bar_coord_view", coord);
                        if (!(view instanceof LinearLayout bar)) return;
                        BarState state = ensureBar(bar);
                        state.hostRef = new WeakReference<>(hook.thisObject);
                    });
                }
            });
            group.put(iphShow, new AltCallback(ID_LAYOUT) {
                @Override protected void beforeCall(HookInstaller.Call hook) {
                    if (navReady && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM)) {
                        hook.setResult(null);
                    }
                }
            });
            HookInstaller.group(group);
            layoutReady = true;
        } catch (Throwable failure) {
            HookStatus.failed(ID_LAYOUT, failure);
            log(failure);
        }
    }

    private static void installNavSyncGroup(NativeScriptUi ui) {
        try {
            Method tabSet = ChromeHostResolver.require("activity_tab_set");
            ChromeHostResolver.require("tab_can_go_back");
            ChromeHostResolver.require("tab_go_back");
            ChromeHostResolver.require("tab_can_go_forward");
            ChromeHostResolver.require("tab_go_forward");

            Map<Method, HookInstaller.Callback> group = new LinkedHashMap<>();
            group.put(tabSet, new AltCallback(ID_NAV) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (!hook.hasThrowable()) scheduleNavSync(ui);
                }
            });
            Class<?> proxyClass = ChromeHostResolver.require("observer_proxy").getDeclaringClass();
            for (String name : new String[]{
                    "didFinishNavigationInPrimaryMainFrame",
                    "navigationEntriesChanged"}) {
                for (Method method : proxyClass.getDeclaredMethods()) {
                    if (!name.equals(method.getName())) continue;
                    group.put(method, new AltCallback(ID_NAV) {
                        @Override protected void afterCall(HookInstaller.Call hook) {
                            if (!hook.hasThrowable()) scheduleNavSync(ui);
                        }
                    });
                }
            }
            HookInstaller.group(group);
            navReady = true;
        } catch (Throwable failure) {
            HookStatus.failed(ID_NAV, failure);
            log(failure);
        }
    }

    private static void installTopHideGroup(NativeScriptUi ui) {
        try {
            Method showBack = ChromeHostResolver.require("toolbar_phone_show_back");
            Method updateMenu = ChromeHostResolver.require("toolbar_phone_update_menu");
            Method menuSetVisible = ChromeHostResolver.require("menu_btn_set_visible");
            Method locBackVisible = ChromeHostResolver.require("location_bar_set_back_visible");
            ChromeHostResolver.requireField("toolbar_phone_menu_ctrl");

            Map<Method, HookInstaller.Callback> group = new LinkedHashMap<>();
            group.put(showBack, new AltCallback(ID_TOP_HIDE) {
                @Override protected void beforeCall(HookInstaller.Call hook) {
                    if (!(hook.thisObject instanceof View tb)) return;
                    toolbars.put(tb, Boolean.TRUE);
                    if (shouldHideTopBack(tb.getContext(), ui)) hook.setResult(false);
                }
            });
            group.put(locBackVisible, new AltCallback(ID_TOP_HIDE) {
                @Override protected void beforeCall(HookInstaller.Call hook) {
                    if (!(hook.thisObject instanceof View lb)) return;
                    if (!updatingTopBack) {
                        locationBars.put(lb, Boolean.TRUE.equals(hook.args[0]));
                    }
                    if (shouldHideTopBack(lb.getContext(), ui)) hook.args[0] = Boolean.FALSE;
                }
            });
            group.put(updateMenu, new AltCallback(ID_TOP_HIDE) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !(hook.thisObject instanceof View tb)) return;
                    toolbars.put(tb, Boolean.TRUE);
                    safely(() -> {
                        Object ctrl = ChromeHostResolver.get("toolbar_phone_menu_ctrl", tb);
                        if (ctrl == null) return;
                        topMenuControllers.put(ctrl, new WeakReference<>(tb));
                        if (shouldHideTopMenu(tb.getContext(), ui)) {
                            ChromeHostResolver.call("menu_btn_set_visible", ctrl, false);
                        }
                    });
                }
            });
            group.put(menuSetVisible, new AltCallback(ID_TOP_HIDE) {
                @Override protected void beforeCall(HookInstaller.Call hook) {
                    WeakReference<View> ref = topMenuControllers.get(hook.thisObject);
                    View tb = ref == null ? null : ref.get();
                    if (tb != null && shouldHideTopMenu(tb.getContext(), ui)) {
                        hook.args[0] = Boolean.FALSE;
                    }
                }
            });
            HookInstaller.group(group);
            topHideReady = true;
        } catch (Throwable failure) {
            HookStatus.failed(ID_TOP_HIDE, failure);
            log(failure);
        }
    }

    private static void installMenuDelegateGroup() {
        try {
            Constructor<?> ctor = ChromeHostResolver.requireConstructor("app_menu_delegate_ctor");
            Method extras = ChromeHostResolver.require("app_menu_item_extras");
            HookInstaller.group(Map.of(ctor, new AltCallback(ID_MENU) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || hook.args.length == 0 || !(hook.args[0] instanceof Context ctx)) return;
                    Activity activity = unwrapActivity(ctx);
                    if (activity != null) {
                        delegatesByActivity.put(activity, new WeakReference<>(hook.thisObject));
                    }
                }
            }, extras, new AltCallback(ID_MENU) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    // Passive callback to verify menu delegate health even if ctor ran before resolver ready.
                }
            }));
            menuReady = true;
        } catch (Throwable failure) {
            HookStatus.failed(ID_MENU, failure);
            log(failure);
        }
    }

    private static boolean shouldHideTopBack(Context context, NativeScriptUi ui) {
        return ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM)
                && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK)
                && isNativeBottomBarEnabled(context);
    }

    private static boolean shouldHideTopMenu(Context context, NativeScriptUi ui) {
        return ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM)
                && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU)
                && isNativeBottomBarEnabled(context);
    }

    private static void setTopBackVisible(View lb, boolean visible) {
        safely(() -> {
            updatingTopBack = true;
            try {
                ChromeHostResolver.call("location_bar_set_back_visible", lb, visible);
            } finally {
                updatingTopBack = false;
            }
        });
    }

    private static BarState ensureBar(LinearLayout bar) {
        BarState existing = bars.get(bar);
        if (existing != null) return existing;
        BarState state = new BarState(bar);
        for (int i = 0; i < bar.getChildCount(); i++) {
            View child = bar.getChildAt(i);
            state.originalOrder.add(child);
            state.originalParams.put(child, child.getLayoutParams());
            state.originalVisibility.put(child, child.getVisibility());
        }
        for (int slotId : NATIVE_SLOT_IDS) {
            Object container = ChromeHostResolver.call("bottom_bar_slot_container", bar, slotId);
            if (container instanceof View view) {
                state.nativeSlots.put(slotId, view);
                state.nativeRequestedVisible.putIfAbsent(slotId, view.getVisibility() == View.VISIBLE);
                containerOwner.put(view, new WeakReference<>(state));
            }
        }
        bars.put(bar, state);
        return state;
    }

    private static void applySlots(BarState state, NativeScriptUi ui) {
        LinearLayout bar = state.bar;
        Context ctx = bar.getContext();
        boolean customOn = navReady && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM) && isNativeBottomBarEnabled(ctx);
        if (!customOn) {
            restoreNativeOrder(state);
            return;
        }
        boolean replaceTabs = ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_TABS);
        boolean customMenu = menuReady && ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_MENU);
        if (state.customized && state.replaceTabs == replaceTabs && state.customMenu == customMenu) return;
        if (state.customized) restoreNativeOrder(state);
        state.replaceTabs = replaceTabs;
        state.customMenu = customMenu;
        state.customButtons.clear();
        Set<View> placedNative = new HashSet<>();
        List<View> ordered = new ArrayList<>(BottomToolbarConfig.SLOT_COUNT + NATIVE_SLOT_IDS.length);

        for (ToolbarButton action : ToolbarButton.values()) {
            View reused = tryReuseNativeSlot(state, action, placedNative);
            if (reused != null) {
                placedNative.add(reused);
                reused.setVisibility(View.VISIBLE);
                reused.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                ordered.add(reused);
            } else {
                ordered.add(createCustomSlot(state, action, ui));
            }
        }

        // Keep unused native containers attached and GONE so Chrome's internal field updates never see null parents.
        for (View nativeView : state.originalOrder) {
            if (!placedNative.contains(nativeView)) {
                nativeView.setVisibility(View.GONE);
                nativeView.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0f));
                ordered.add(nativeView);
            }
        }

        bar.removeAllViews();
        for (View view : ordered) {
            if (replaceTabs && view == state.nativeSlots.get(SLOT_TAB_SWITCHER)) {
                // Keep Chrome drawing the live tab count. Leave its listeners intact for
                // long press, unsupported hosts and restoration when customization is off.
                FrameLayout slot = new FrameLayout(ctx);
                bar.addView(slot, new LinearLayout.LayoutParams(0, -1, 1f));
                state.tabAccessibility = view.getImportantForAccessibility();
                view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
                slot.addView(view, new FrameLayout.LayoutParams(-1, -1));
                View overlay = new View(ctx);
                overlay.setContentDescription(ModuleStrings.string(ctx, R.string.bottom_bar_action_tab_switcher));
                overlay.setTooltipText(ModuleStrings.string(ctx, R.string.tabs_native));
                overlay.setAccessibilityDelegate(new View.AccessibilityDelegate() {
                    @Override public void onInitializeAccessibilityNodeInfo(View host,
                            android.view.accessibility.AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        CharSequence live = liveTabDescription(view);
                        if (live != null && live.length() > 0) info.setContentDescription(live);
                    }
                });
                overlay.setBackground(createRipple(ctx, state.lastTintType));
                overlay.setFocusable(true);
                overlay.setOnClickListener(v -> {
                    Activity owner = unwrapActivity(ctx);
                    if (owner != null && ui.alive(owner)) {
                        if (!ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_TABS)
                                || !TabSheet.open(owner, ui.material, bar, () -> openNativeTabs(view))) openNativeTabs(view);
                    }
                });
                overlay.setOnLongClickListener(v -> openNativeTabs(view));
                state.tabOverlay = overlay;
                slot.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
            } else {
                bar.addView(view);
            }
        }
        state.customized = true;
        state.lastBackEnabled = null;
        state.lastForwardEnabled = null;
        syncPaddingAndRippleInsets(state);
        syncThemeToCustomButtons(state);
        notifySnapshot(state);
    }

    private static boolean openNativeTabs(View container) {
        try {
            Object child = ChromeHostResolver.get("bottom_bar_btn_child", container);
            return (child instanceof View button && button.performClick()) || container.performClick();
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private static CharSequence liveTabDescription(View container) {
        try {
            Object child = ChromeHostResolver.get("bottom_bar_btn_child", container);
            if (child instanceof View button && button.getContentDescription() != null
                    && button.getContentDescription().length() > 0) {
                return button.getContentDescription();
            }
        } catch (RuntimeException | LinkageError ignored) {}
        return container.getContentDescription();
    }

    private static void restoreNativeOrder(BarState state) {
        if (!state.customized) return;
        LinearLayout bar = state.bar;
        bar.removeAllViews();
        View tab = state.nativeSlots.get(SLOT_TAB_SWITCHER);
        if (tab != null && tab.getParent() instanceof FrameLayout slot) {
            slot.removeView(tab);
            tab.setImportantForAccessibility(state.tabAccessibility);
        }
        state.tabOverlay = null;
        state.customButtons.clear();
        for (View nativeView : state.originalOrder) {
            ViewGroup.LayoutParams savedParams = state.originalParams.get(nativeView);
            nativeView.setLayoutParams(savedParams != null ? savedParams
                    : new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            Integer slotId = slotIdForView(state, nativeView);
            if (slotId != null && state.nativeRequestedVisible.containsKey(slotId)) {
                nativeView.setVisibility(Boolean.TRUE.equals(state.nativeRequestedVisible.get(slotId))
                        ? View.VISIBLE : View.GONE);
            } else {
                nativeView.setVisibility(state.originalVisibility.getOrDefault(nativeView, View.VISIBLE));
            }
            bar.addView(nativeView);
        }
        state.customized = false;
        notifySnapshot(state);
    }

    private static Integer slotIdForView(BarState state, View view) {
        for (Map.Entry<Integer, View> entry : state.nativeSlots.entrySet()) {
            if (entry.getValue() == view) return entry.getKey();
        }
        return null;
    }

    private static View tryReuseNativeSlot(BarState state, ToolbarButton action, Set<View> alreadyPlaced) {
        int slotId = switch (action) {
            case TAB_SWITCHER -> SLOT_TAB_SWITCHER;
            case MENU -> state.customMenu ? -1 : SLOT_APP_MENU;
            case HOME -> SLOT_HOME;
            default -> -1;
        };
        if (slotId < 0) return null;
        View container = state.nativeSlots.get(slotId);
        if (container == null || alreadyPlaced.contains(container)) return null;
        if (slotId == SLOT_HOME) {
            // Only reuse native home if Chrome already inflated and wired a click handler.
            Object inner = ChromeHostResolver.get("bottom_bar_btn_child", container);
            if (!(inner instanceof View innerView) || innerView instanceof ViewStub || !innerView.hasOnClickListeners()) {
                return null;
            }
        }
        return container;
    }

    private static View createCustomSlot(BarState state, ToolbarButton action, NativeScriptUi ui) {
        Context ctx = state.bar.getContext();
        FrameLayout wrapper = new FrameLayout(ctx);
        wrapper.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        ImageButton button = new ImageButton(ctx);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setBackground(null);
        ChromeUiIcon icon = new ChromeUiIcon(ctx, action.icon, 24);
        button.setImageDrawable(icon);
        String label = ModuleStrings.string(ctx, action.label);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setMinimumWidth(NativeUi.dp(ctx, 48));
        button.setMinimumHeight(NativeUi.dp(ctx, 48));
        button.setOnClickListener(v -> {
            Activity activity = unwrapActivity(ctx);
            if (activity == null || !ui.alive(activity)) return;
            dispatchAction(activity, action, ui, state.bar);
        });
        wrapper.addView(button, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        state.customButtons.add(new CustomButton(action, button));
        return wrapper;
    }

    private static void syncPaddingAndRippleInsets(BarState state) {
        if (state.customButtons.isEmpty() && state.tabOverlay == null) return;
        View refContainer = state.nativeSlots.get(SLOT_TAB_SWITCHER);
        if (refContainer == null) refContainer = state.nativeSlots.get(SLOT_APP_MENU);
        if (refContainer == null) return;
        Object inner = ChromeHostResolver.get("bottom_bar_btn_child", refContainer);
        if (!(inner instanceof View innerView)) return;
        int ps = innerView.getPaddingStart();
        int pt = innerView.getPaddingTop();
        int pe = innerView.getPaddingEnd();
        int pb = innerView.getPaddingBottom();
        for (CustomButton custom : state.customButtons) {
            custom.button.setPaddingRelative(ps, pt, pe, pb);
            if (custom.button.getBackground() instanceof LayerDrawable ripple && ripple.getNumberOfLayers() > 0) {
                ripple.setLayerInset(0, 0, pt, 0, pb);
            }
        }
        if (state.tabOverlay != null
                && state.tabOverlay.getBackground() instanceof LayerDrawable ripple && ripple.getNumberOfLayers() > 0) {
            ripple.setLayerInset(0, 0, pt, 0, pb);
        }
    }

    private static void syncThemeToCustomButtons(BarState state) {
        if (state.customButtons.isEmpty() && state.tabOverlay == null) return;
        Context ctx = state.bar.getContext();
        int tintType = state.lastTintType;
        ColorStateList tint = state.lastTintList != null ? state.lastTintList : readReferenceTint(state);
        for (CustomButton custom : state.customButtons) {
            Drawable ripple = createRipple(ctx, tintType);
            if (ripple instanceof LayerDrawable layer && layer.getNumberOfLayers() > 0) {
                layer.setLayerInset(0, 0, custom.button.getPaddingTop(), 0, custom.button.getPaddingBottom());
            }
            custom.button.setBackground(ripple);
            if (tint != null) custom.button.setImageTintList(tint);
        }
        if (state.tabOverlay != null) {
            Drawable ripple = createRipple(ctx, tintType);
            if (ripple instanceof LayerDrawable layer && layer.getNumberOfLayers() > 0) {
                View refContainer = state.nativeSlots.get(SLOT_TAB_SWITCHER);
                Object inner = refContainer == null ? null : ChromeHostResolver.get("bottom_bar_btn_child", refContainer);
                if (inner instanceof View innerView) {
                    layer.setLayerInset(0, 0, innerView.getPaddingTop(), 0, innerView.getPaddingBottom());
                }
            }
            state.tabOverlay.setBackground(ripple);
        }
    }

    private static void applyTintOnly(BarState state, ColorStateList tint) {
        if (tint == null) return;
        for (CustomButton custom : state.customButtons) {
            custom.button.setImageTintList(tint);
        }
    }

    private static ColorStateList readReferenceTint(BarState state) {
        for (int slotId : new int[]{SLOT_TAB_SWITCHER, SLOT_HOME, SLOT_NEW_TAB}) {
            View container = state.nativeSlots.get(slotId);
            if (container == null) continue;
            Object inner = ChromeHostResolver.get("bottom_bar_btn_child", container);
            if (inner instanceof ImageView iv && iv.getImageTintList() != null) {
                return iv.getImageTintList();
            }
        }
        int base = NativeUi.color(state.bar.getContext(), android.R.attr.textColorPrimary);
        return NativeUi.enabledColors(base);
    }

    private static Drawable createRipple(Context ctx, int tintType) {
        if (ChromeHostResolver.has("bottom_bar_ripple_factory")) {
            try {
                Object created = ChromeHostResolver.call("bottom_bar_ripple_factory", null, ctx, tintType);
                if (created instanceof Drawable drawable) return drawable;
            } catch (Throwable ignored) {}
        }
        int accent = NativeUi.color(ctx, android.R.attr.textColorPrimary);
        return new RippleDrawable(ColorStateList.valueOf((accent & 0xffffff) | 0x1a000000), null, null);
    }

    private static void scheduleNavSync(NativeScriptUi ui) {
        if (navSyncScheduled) return;
        navSyncScheduled = true;
        MAIN.post(() -> {
            navSyncScheduled = false;
            for (BarState state : new ArrayList<>(bars.values())) {
                syncNavForState(state, ui);
            }
        });
    }

    private static void syncNavForState(BarState state, NativeScriptUi ui) {
        if (!state.customized || state.customButtons.isEmpty()) return;
        Activity activity = unwrapActivity(state.bar.getContext());
        if (activity == null || !ui.alive(activity)) return;
        Object tab = null;
        try {
            tab = ChromeHost.activeTab(activity);
        } catch (Throwable ignored) {}
        boolean canBack = tab != null && callBool("tab_can_go_back", tab);
        boolean canForward = tab != null && callBool("tab_can_go_forward", tab);
        if (Boolean.valueOf(canBack).equals(state.lastBackEnabled)
                && Boolean.valueOf(canForward).equals(state.lastForwardEnabled)) return;
        state.lastBackEnabled = canBack;
        state.lastForwardEnabled = canForward;
        for (CustomButton custom : state.customButtons) {
            if (custom.action == ToolbarButton.BACK) custom.button.setEnabled(canBack);
            if (custom.action == ToolbarButton.FORWARD) custom.button.setEnabled(canForward);
        }
        notifySnapshot(state);
    }

    private static void notifySnapshot(BarState state) {
        Object host = state.hostRef == null ? null : state.hostRef.get();
        if (host != null && ChromeHostResolver.has("bottom_bar_host_notify")) {
            safely(() -> ChromeHostResolver.call("bottom_bar_host_notify", host));
        } else {
            state.bar.invalidate();
        }
    }

    private static void dispatchAction(Activity activity, ToolbarButton action, NativeScriptUi ui, LinearLayout bar) {
        try {
            switch (action) {
                case BACK -> {
                    Object tab = ChromeHost.activeTab(activity);
                    if (tab != null && callBool("tab_can_go_back", tab)) {
                        ChromeHostResolver.call("tab_go_back", tab);
                    }
                }
                case FORWARD -> {
                    Object tab = ChromeHost.activeTab(activity);
                    if (tab != null && callBool("tab_can_go_forward", tab)) {
                        ChromeHostResolver.call("tab_go_forward", tab);
                    }
                }
                case MENU -> {
                    if (ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_MENU)) BottomBarMenuSheet.show(activity, ui, bar);
                    else clickHostButton(activity, "menu_button");
                }
                case HOME -> dispatchChromeMenuId(activity, "homepage_menu_id");
                case TAB_SWITCHER -> {
                    Runnable nativeOpen = () -> {
                        BarState state = bars.get(bar);
                        View tabSlot = state == null ? null : state.nativeSlots.get(SLOT_TAB_SWITCHER);
                        if (tabSlot == null || !openNativeTabs(tabSlot)) clickHostButton(activity, "tab_switcher_button");
                    };
                    if (!ui.store.chrome(ChromeFlag.BOTTOM_TOOLBAR_TABS)
                            || !TabSheet.open(activity, ui.material, bar, nativeOpen)) {
                        nativeOpen.run();
                    }
                }
            }
        } catch (Throwable failure) {
            log(failure);
        }
    }

    private static void clickHostButton(Activity activity, String name) {
        int id = hostId(activity, name);
        View button = id == 0 ? null : activity.findViewById(id);
        if (button != null) button.performClick();
    }

    static int hostId(Activity activity, String name) {
        return activity.getResources().getIdentifier(name, "id", activity.getPackageName());
    }

    private static void dispatchChromeMenuId(Activity activity, String resName) {
        int id = hostId(activity, resName);
        if (id == 0) return;
        ChromeHostResolver.call("menu_click", activity, id, true, null, null);
    }

    private static boolean callBool(String key, Object receiver) {
        try {
            return Boolean.TRUE.equals(ChromeHostResolver.call(key, receiver));
        } catch (Throwable ignored) {
            return false;
        }
    }

    static Activity unwrapActivity(Context context) {
        Context current = context;
        for (int i = 0; i < 16 && current != null; i++) {
            if (current instanceof Activity activity) return activity;
            if (!(current instanceof ContextWrapper wrapper)) break;
            Context next = wrapper.getBaseContext();
            if (next == current) break;
            current = next;
        }
        return null;
    }

    private static void safely(Runnable action) {
        try { action.run(); } catch (Throwable failure) { log(failure); }
    }

    private static void log(Throwable failure) {
        HookInstaller.error(failure);
        Log.i(ChromixPolicy.LOG_TAG, "US_BOTTOM_BAR_FAILED type=" + failure.getClass().getName());
    }

    private abstract static class AltCallback extends HookInstaller.Callback {
        AltCallback(String id) { super(id); }
        @Override protected boolean alternativeEntry() { return true; }
    }

    private enum ToolbarButton {
        BACK(Icon.BACK, R.string.bottom_bar_action_back),
        FORWARD(Icon.FORWARD, R.string.bottom_bar_action_forward),
        HOME(Icon.HOME, R.string.bottom_bar_action_home),
        TAB_SWITCHER(Icon.TAB_SWITCHER, R.string.bottom_bar_action_tab_switcher),
        MENU(Icon.MENU, R.string.bottom_bar_action_menu);

        final Icon icon;
        final int label;

        ToolbarButton(Icon icon, int label) {
            this.icon = icon;
            this.label = label;
        }
    }

    private record CustomButton(ToolbarButton action, ImageButton button) {}

    private static final class BarState {
        final LinearLayout bar;
        final List<View> originalOrder = new ArrayList<>();
        final Map<View, ViewGroup.LayoutParams> originalParams = new HashMap<>();
        final Map<View, Integer> originalVisibility = new HashMap<>();
        final Map<Integer, View> nativeSlots = new HashMap<>();
        final Map<Integer, Boolean> nativeRequestedVisible = new HashMap<>();
        final List<CustomButton> customButtons = new ArrayList<>();
        View tabOverlay;
        WeakReference<Object> hostRef;
        ColorStateList lastTintList;
        int tabAccessibility;
        int lastTintType = 0;
        boolean customized;
        boolean replaceTabs;
        boolean customMenu;
        Boolean lastBackEnabled;
        Boolean lastForwardEnabled;

        BarState(LinearLayout bar) {
            this.bar = bar;
        }
    }
}
