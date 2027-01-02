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
    private static final String ANIMATION = "bottom_address_animation";
    private static final String SWIPE = "bottom_address_swipe";
    private static final int LAYOUT_HUB = 2;
    private static final WeakHashMap<Activity, WeakReference<View>> buttons = new WeakHashMap<>();
    private static boolean buttonReady;

    private BottomAddressBarHooks() {}

    static boolean needsRefresh() { return buttonReady || NewTabAddressBar.installed(); }

    static boolean install(NativeScriptUi ui, boolean enabled) {
        boolean wasReady = NewTabAddressBar.installed();
        if (!enabled) {
            unbindAll();
            BottomSuggestions.disable();
            NewTabAddressBar.disable();
            HookInstaller.disable(NTP);
        } else {
            if (!wasReady) installNewTabPosition(ui);
            NewTabAddressBar.installInsets();
            BottomSuggestions.install(ui, NewTabAddressBar.installed());
        }
        if (enabled && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU)) {
            if (!HookStatus.isInstalled(MENU)) installMenu(ui);
        } else HookInstaller.disable(MENU);
        if (enabled && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS)) {
            if (!HookStatus.isInstalled(BUTTON)) installButton(ui);
            if (!HookStatus.isInstalled(SWIPE)) installSwipe(ui);
            if (!HookStatus.isInstalled(ANIMATION)) installAnimation(ui);
        } else {
            buttonReady = false;
            unbindTabs();
            HookInstaller.disable(BUTTON);
            HookInstaller.disable(SWIPE);
            HookInstaller.disable(ANIMATION);
        }
        return !wasReady && NewTabAddressBar.installed();
    }

    private static void installMenu(NativeScriptUi ui) {
        try {
            HookInstaller.optionalMethod(ChromeHostResolver.require("address_menu_show"), new HookInstaller.Callback(MENU) {
                @Override protected void beforeCall(HookInstaller.Call hook) throws Exception {
                    Activity owner = ChromeUiHooks.lastResumedActivity();
                    if (ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_MENU)
                            && hook.args[0] instanceof View menu && eligible(owner, ui, menu)
                            && menu == find(owner, "menu_button") && BottomBarMenuSheet.tryShow(owner, ui)) {
                        hook.setResult(true);
                    }
                }
            });
        } catch (Throwable failure) {
            HookStatus.failed(MENU, failure);
        }
    }

    private static void installButton(NativeScriptUi ui) {
        try {
            HookInstaller.optionalMethod(ChromeHostResolver.require("tabs_button_init"), new HookInstaller.Callback(BUTTON) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !tabsEnabled(ui)) return;
                    Activity owner = ChromeUiHooks.lastResumedActivity();
                    if (owner != null && ui.alive(owner)) refresh(owner, ui);
                }
            });
            buttonReady = true;
        } catch (Throwable failure) {
            HookStatus.failed(BUTTON, failure);
        }
    }

    private static void installAnimation(NativeScriptUi ui) {
        try {
            HookInstaller.optionalMethod(ChromeHostResolver.require("tabs_animation_rects"), new HookInstaller.Callback(ANIMATION) {
                @Override protected void afterCall(HookInstaller.Call hook) {
                    if (hook.hasThrowable() || !tabsEnabled(ui)) return;
                    int start = (int) hook.args[0];
                    if (!toolbarStart(start)) return;
                    Activity owner = ChromeUiHooks.lastResumedActivity();
                    if (owner == null || !ui.alive(owner)) return;

                    // Chrome chooses the vertical edge and scales both rectangles. Move only
                    // the horizontal origin, while the original toolbar button is still pressed.
                    View decor = owner.getWindow().peekDecorView();
                    if (decor == null) return;
                    int width = decor.getWidth();
                    int x;
                    View anchor = TabSheet.addressAddAnchor();
                    if (anchor != null) {
                        // The sheet is in another window and can be inset on just one side.
                        int[] location = new int[2];
                        anchor.getLocationOnScreen(location);
                        int center = location[0] + anchor.getWidth() / 2;
                        decor.getLocationOnScreen(location);
                        x = anchor.isAttachedToWindow() && anchor.getWidth() > 0
                                ? center - location[0] : width / 2;
                    } else {
                        View button = find(owner, "optional_toolbar_button");
                        if (button == null || !button.isPressed() || button.getRootView() != decor) return;
                        Rect bounds = new Rect();
                        if (!button.getGlobalVisibleRect(bounds)) return;
                        x = bounds.centerX();
                    }
                    Rect initial = (Rect) hook.args[2];
                    Rect end = (Rect) hook.args[3];
                    if (initial.isEmpty() || initial.width() > width || end.width() < width) return;
                    initial.offsetTo(startLeft(x, initial.width(), width), initial.top);
                    end.offsetTo((width - end.width()) / 2, end.top);
                }
            });
        } catch (Throwable failure) {
            HookStatus.failed(ANIMATION, failure);
        }
    }

    // NewTabAnimationUtils.RectStart includes transitions between toolbar positions.
    static boolean toolbarStart(int start) {
        return switch (start) {
            case 0, 1, 2, 3 -> true; // TOP, TOP_TOOLBAR, BOTTOM, BOTTOM_TOOLBAR
            default -> false; // CENTER, BOTTOM_CENTER and unknown future values
        };
    }

    static int startLeft(int center, int width, int viewport) {
        return Math.max(0, Math.min(center - width / 2, viewport - width));
    }

    private static void installSwipe(NativeScriptUi ui) {
        try {
            Method swipe = ChromeHostResolver.require("tabs_toolbar_swipe");
            Field manager = ChromeHostResolver.requireField("tabs_layout_manager");
            HookInstaller.optionalMethod(ChromeHostResolver.require("tabs_show_layout"), new HookInstaller.Callback(SWIPE) {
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
            if (HookStatus.isInstalled(NTP)) {
                NewTabAddressBar.install(ui, preference);
                return;
            }
            Method transition = ChromeHostResolver.require("address_transition");
            Method inline = ChromeHostResolver.require("address_ntp_inline");
            // Keep the two changes atomic. Moving the toolbar alone leaves its URL
            // field translated to the search box in the middle of the new tab page.
            HookInstaller.optionalGroup(Map.of(
                    transition, new HookInstaller.Callback(NTP) {
                        @Override protected void beforeCall(HookInstaller.Call hook) {
                            if (NewTabAddressBar.installed() && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)) {
                                adjustPosition(hook.args, BottomSuggestions.enabled(ui));
                            }
                        }
                    },
                    inline, new HookInstaller.Callback(NTP) {
                        @Override protected void afterCall(HookInstaller.Call hook) throws Exception {
                            if (NewTabAddressBar.installed() && !hook.hasThrowable() && Boolean.TRUE.equals(hook.getResult())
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

    // The APK drops the unused form-field argument from calculateStateTransition.
    // Suppress only the position overrides. The real focus supplier still drives IME offsets.
    static void adjustPosition(Object[] args, boolean inputAtBottom) {
        if (args.length != 9 || !Boolean.FALSE.equals(args[7])) return;
        args[1] = false;
        if (inputAtBottom) args[3] = false;
    }

    private static boolean tabsEnabled(NativeScriptUi ui) {
        return ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM) && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_TABS);
    }

    static void refresh(Activity owner, NativeScriptUi ui) {
        if (!buttonReady || !tabsEnabled(ui)) return;
        View button = find(owner, "tab_switcher_button");
        if (button == null || !button.hasOnClickListeners()
                || !"org.chromium.chrome.browser.toolbar.top.ToggleTabStackButton".equals(button.getClass().getName())) return;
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
                && inBottomRow(tabs.centerY(), url.top, url.bottom, button.getRootView().getHeight());
    }

    static boolean inBottomRow(int center, int top, int bottom, int viewportHeight) {
        return center > viewportHeight / 2 && center >= top && center < bottom;
    }
}
