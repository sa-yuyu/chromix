// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.graphics.Canvas;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.script.ChromeFlag;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.WeakHashMap;

/** Only move focused input once the matching dropdown can follow it. */
final class BottomSuggestions {
    static final String ID = "bottom_address_input";
    private static volatile boolean ready;
    private static Runnable restoreStyles;

    static void disable() {
        ready = false;
        HookInstaller.disable(ID);
        if (restoreStyles != null) {
            restoreStyles.run();
            restoreStyles = null;
        }
    }

    private BottomSuggestions() {}

    static boolean enabled(NativeScriptUi ui) {
        return ready && ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_INPUT);
    }

    static void install(NativeScriptUi ui, boolean positionReady) {
        if (!ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_INPUT)) {
            disable();
            return;
        }
        if (ready) return;
        if (!positionReady) {
            HookStatus.failed(ID, new IllegalStateException("Address bar unavailable"));
            return;
        }
        try {
            Field dropdown = ChromeHostResolver.requireField("address_suggestions_list");
            Field manager = ChromeHostResolver.requireField("address_suggestions_manager");
            Field reverse = ChromeHostResolver.requireField("address_suggestions_reverse");
            Method preference = ChromeHostResolver.require("address_top_preference");
            Method measure = ChromeHostResolver.require("address_suggestions_measure");
            Method touch = ChromeHostResolver.require("address_suggestions_touch");
            Method divider = ChromeHostResolver.require("address_suggestions_divider");
            Field height = ChromeHostResolver.requireField("address_suggestions_divider_height");
            // The container spans the available space. Only the list wraps its content.
            WeakHashMap<View, BottomSuggestionStyle> styles = new WeakHashMap<>();
            HookInstaller.optionalGroup(Map.of(
                    measure, new HookInstaller.Callback(ID) {
                        @Override protected void beforeCall(HookInstaller.Call hook) throws Exception {
                            View container = (View) hook.thisObject;
                            BottomSuggestionStyle saved = styles.get(container);
                            boolean bottom = editingAtBottom(container, ui, preference, saved != null);
                            if (bottom == (saved != null)) return;
                            if (!(dropdown.get(container) instanceof ViewGroup list) || list.getParent() != container
                                    || !(list.getLayoutParams() instanceof FrameLayout.LayoutParams params)) return;
                            Object target = manager.get(list);
                            if (target == null || (bottom && reverse.getBoolean(target))) return;
                            reverse.setBoolean(target, bottom);
                            if (bottom) {
                                styles.put(container, new BottomSuggestionStyle(params.gravity));
                                params.gravity = bottomGravity(params.gravity);
                            } else {
                                params.gravity = saved.gravity;
                                styles.remove(container);
                                saved.restore(list);
                            }
                        }
                    },
                    divider, new HookInstaller.Callback(ID) {
                        @Override protected void beforeCall(HookInstaller.Call hook) throws Exception {
                            ViewGroup list = (ViewGroup) hook.args[1];
                            BottomSuggestionStyle style = styles.get(list.getParent());
                            if (style != null && dropdown.get(list.getParent()) == list
                                    && style.draw((Canvas) hook.args[0], list, height.getInt(hook.thisObject))) {
                                hook.setResult(null);
                            }
                        }
                    },
                    touch, new HookInstaller.Callback(ID) {
                        @Override protected void beforeCall(HookInstaller.Call hook) {
                            // Unhandled touches in empty space should reach Chrome's dismissal scrim.
                            if (styles.containsKey(hook.thisObject)) hook.setResult(false);
                        }
                    }));
            restoreStyles = () -> {
                for (View container : new java.util.ArrayList<>(styles.keySet())) {
                    try {
                        if (!(dropdown.get(container) instanceof ViewGroup list) || list.getParent() != container
                                || !(list.getLayoutParams() instanceof FrameLayout.LayoutParams params)) continue;
                        Object target = manager.get(list);
                        if (target != null) reverse.setBoolean(target, false);
                        BottomSuggestionStyle saved = styles.get(container);
                        params.gravity = saved.gravity;
                        saved.restore(list);
                        list.requestLayout();
                    } catch (Exception | LinkageError failure) {
                        HookInstaller.error(failure);
                    }
                }
                styles.clear();
            };
            ready = true;
        } catch (Throwable failure) {
            HookStatus.failed(ID, failure);
        }
    }

    static int bottomGravity(int gravity) {
        int horizontal = gravity == -1 ? Gravity.START : gravity & ~Gravity.VERTICAL_GRAVITY_MASK;
        return horizontal | Gravity.BOTTOM;
    }

    private static boolean editingAtBottom(View container, NativeScriptUi ui, Method preference,
            boolean alreadyBottom) throws Exception {
        if (!ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)
                || !enabled(ui)) return false;
        Activity owner = ChromeUiHooks.lastResumedActivity();
        if (owner == null || container.getRootView() != owner.getWindow().peekDecorView()) return false;
        if (!Boolean.FALSE.equals(preference.invoke(null))) return false;
        View focus = owner.getCurrentFocus();
        if (focus == null) return alreadyBottom && container.isShown();
        return focus.getId() == ChromeBottomBarHooks.hostId(owner, "url_bar");
    }
}
