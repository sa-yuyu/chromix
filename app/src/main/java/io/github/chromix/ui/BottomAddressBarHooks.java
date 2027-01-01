// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.graphics.Rect;
import android.view.View;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HostReflection;
import io.github.chromix.script.ChromeFlag;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Map;
import java.util.WeakHashMap;

/** Entry points on Chrome's movable address bar, separate from its five-button BottomBarView. */
final class BottomAddressBarHooks {
    private static final String NTP = "bottom_address_ntp";
    private static final String MENU = "bottom_address_menu";
    private static final String BUTTON = "bottom_address_tabs";
    private static final String SWIPE = "bottom_address_swipe";
    private static final int LAYOUT_HUB = 2;
    private static final WeakHashMap<Activity, WeakReference<View>> buttons = new WeakHashMap<>();
    private static volatile Class<?> buttonClass;
    private static boolean positionInstalled;
    private static boolean menuInstalled;
    private static boolean tabsInstalled;

    private BottomAddressBarHooks() {}

    static boolean installed() { return positionInstalled; }

    static void disabled() {
        HookStatus.disabled(NewTabAddressBar.ID);
        HookStatus.disabled(NTP);
        HookStatus.disabled(MENU);
        HookStatus.disabled(BUTTON);
        HookStatus.disabled(SWIPE);
    }

    static void install(NativeScriptUi ui) {
        if (!positionInstalled) {
            positionInstalled = true;
            installNewTabPosition(ui);
        }
        if (!menuInstalled) {
            if (ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU)) {
                menuInstalled = true;
                installMenu(ui);
            } else HookStatus.disabled(MENU);
        }
        if (!tabsInstalled) {
            if (ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS)) {
                tabsInstalled = true;
                installTabs(ui);
            } else {
                HookStatus.disabled(BUTTON);
                HookStatus.disabled(SWIPE);
            }
        }
    }

    private static void installMenu(NativeScriptUi ui) {
        try {
            HookInstaller.method(ChromeHostResolver.require("address_menu_show"), new HookInstaller.Callback(MENU) {
                @Override protected void beforeCall(HookInstaller.Call hook) throws Exception {
                    Activity owner = ChromeUiHooks.lastResumedActivity();
                    if (ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU)
                            && hook.args[0] instanceof View menu && eligible(owner, ui, menu)
                            && menu == find(owner, "menu_button") && BottomBarMenuSheet.tryShow(owner, ui, null)) {
                        hook.setResult(true);
                    }
                }
            });
        } catch (Throwable failure) {
            HookStatus.failed(MENU, failure);
        }
    }

    private static void installTabs(NativeScriptUi ui) {
        try {
            Method layout = ChromeHostResolver.require("tabs_button_layout");
            HookInstaller.method(layout, new HookInstaller.Callback(BUTTON) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !tabsEnabled(ui) || !(hook.thisObject instanceof View button)
                            || !button.hasOnClickListeners() || listener(button) instanceof TabClick) return;
                    Activity owner = ChromeUiHooks.lastResumedActivity();
                    if (owner != null && owner.getWindow().peekDecorView() == button.getRootView()) {
                        refresh(owner, ui);
                    }
                }
            });
            buttonClass = layout.getDeclaringClass();
        } catch (Throwable failure) {
            HookStatus.failed(BUTTON, failure);
        }
        try {
            Method swipe = ChromeHostResolver.require("tabs_toolbar_swipe");
            Field manager = ChromeHostResolver.requireField("tabs_layout_manager");
            HookInstaller.method(ChromeHostResolver.require("tabs_show_layout"), new HookInstaller.Callback(SWIPE) {
                @Override protected void beforeCall(HookInstaller.Call hook) throws Exception {
                    if ((int) hook.args[0] != LAYOUT_HUB || !Boolean.TRUE.equals(hook.args[1])
                            || !tabsEnabled(ui)) return;
                    Activity owner = ChromeUiHooks.lastResumedActivity();
                    if (!manager.getDeclaringClass().isInstance(owner) || manager.get(owner) != hook.thisObject) return;
                    // Check the source only on animated Hub requests. No per-motion hooks or
                    // pending gesture flag that could consume an unrelated Hub transition.
                    for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
                        if (frame.getClassName().equals(swipe.getDeclaringClass().getName())
                                && frame.getMethodName().equals(swipe.getName())) {
                            View button = find(owner, "tab_switcher_button");
                            if (button != null && open(owner, ui, button, listener(button))) hook.setResult(null);
                            return;
                        }
                    }
                }
            });
        } catch (Throwable failure) {
            HookStatus.failed(SWIPE, failure);
        }
    }

    private static void installNewTabPosition(NativeScriptUi ui) {
        try {
            Method preference = ChromeHostResolver.require("address_top_preference");
            Method transition = ChromeHostResolver.require("address_transition");
            Method inline = ChromeHostResolver.require("address_ntp_inline");
            // Keep the two changes atomic. Moving the toolbar alone leaves its URL
            // field translated to the search box in the middle of the new tab page.
            HookInstaller.group(Map.of(
                    transition, new HookInstaller.Callback(NTP) {
                        @Override protected void beforeCall(HookInstaller.Call hook) {
                            if (Boolean.TRUE.equals(hook.args[1]) && Boolean.FALSE.equals(hook.args[7])
                                    && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)) {
                                // Only remove the NTP override. Chrome still handles focus,
                                // Find in page, the tab switcher and picture-in-picture.
                                hook.args[1] = false;
                            }
                        }
                    },
                    inline, new HookInstaller.Callback(NTP) {
                        @Override protected void afterCall(HookInstaller.Call hook) throws Exception {
                            if (!hook.hasThrowable() && Boolean.TRUE.equals(hook.getResult())
                                    && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)
                                    && Boolean.FALSE.equals(preference.invoke(null))) {
                                hook.setResult(false);
                            }
                        }
                    }));
            NewTabAddressBar.install(ui, preference);
        } catch (Throwable failure) {
            HookStatus.failed(NTP, failure);
            HookStatus.failed(NewTabAddressBar.ID, failure);
        }
    }

    private static boolean tabsEnabled(NativeScriptUi ui) {
        return ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM) && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS);
    }

    static void refresh(Activity owner, NativeScriptUi ui) {
        if (buttonClass == null || !tabsEnabled(ui)) return;
        View button = find(owner, "tab_switcher_button");
        if (!buttonClass.isInstance(button) || !button.hasOnClickListeners()) return;
        View.OnClickListener original = listener(button);
        if (original == null || original instanceof TabClick) return;
        unbindClick(owner);
        button.setOnClickListener(new TabClick(ui, original));
        buttons.put(owner, new WeakReference<>(button));
    }

    static void unbindAll() {
        NewTabAddressBar.clear();
        unbindTabs();
    }

    static void unbindTabs() {
        for (Activity owner : new ArrayList<>(buttons.keySet())) unbindClick(owner);
    }

    static void unbind(Activity owner) {
        NewTabAddressBar.remove(owner);
        unbindClick(owner);
    }

    private static void unbindClick(Activity owner) {
        WeakReference<View> ref = buttons.remove(owner);
        View button = ref == null ? null : ref.get();
        if (button != null && listener(button) instanceof TabClick click) {
            button.setOnClickListener(click.original);
        }
    }

    private static View find(Activity owner, String name) {
        int id = ChromeBottomBarHooks.hostId(owner, name);
        return id == 0 ? null : owner.findViewById(id);
    }

    private static View.OnClickListener listener(View button) {
        Object info = HostReflection.getObjectField(button, "mListenerInfo");
        return info == null ? null : (View.OnClickListener) HostReflection.getObjectField(info, "mOnClickListener");
    }

    private record TabClick(NativeScriptUi ui, View.OnClickListener original) implements View.OnClickListener {
        @Override public void onClick(View button) {
            if (!open(ChromeUiHooks.lastResumedActivity(), ui, button, original)) original.onClick(button);
        }
    }

    private static boolean open(Activity owner, NativeScriptUi ui, View button, View.OnClickListener listener) {
        try {
            if (listener == null || !tabsEnabled(ui) || !eligible(owner, ui, button)) return false;
            // Incognito reauthentication still needs the original Chrome click, even after a swipe.
            View.OnClickListener original = listener instanceof TabClick click ? click.original : listener;
            return TabSheet.open(owner, ui.material, null, () -> original.onClick(button));
        } catch (Exception | LinkageError unsupported) {
            return false;
        }
    }

    private static boolean eligible(Activity owner, NativeScriptUi ui, View button) throws Exception {
        return owner != null && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)
                && ui.alive(owner) && owner.hasWindowFocus() && button.isEnabled() && button.isShown()
                && button.getRootView() == owner.getWindow().peekDecorView()
                && atBottom(button, find(owner, "location_bar")) && ChromeHost.activeTab(owner) != null;
    }

    static boolean atBottom(View button, View address) {
        if (address == null || address.getRootView() != button.getRootView()) return false;
        Rect tabs = new Rect();
        Rect url = new Rect();
        return button.getGlobalVisibleRect(tabs) && address.getGlobalVisibleRect(url)
                && tabs.centerY() > button.getRootView().getHeight() / 2
                && tabs.centerY() >= url.top && tabs.centerY() < url.bottom;
    }
}
