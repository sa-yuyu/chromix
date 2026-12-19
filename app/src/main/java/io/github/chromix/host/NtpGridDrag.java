// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/** Chrome's horizontal drag delegate can't distinguish rows. Keep its click, menu and reorder actions. */
final class NtpGridDrag {
    private final Method reorder;
    private final Method draggable;
    private final Field suggestion;
    private WeakReference<View> current = new WeakReference<>(null);
    private float downX, downY, z;
    private boolean armed, moving;
    private final Runnable arm = () -> {
        View view = current.get();
        if (view == null || !view.isAttachedToWindow() || view.getParent() == null) return;
        armed = true;
        view.getParent().requestDisallowInterceptTouchEvent(true);
    };

    NtpGridDrag(Method reorder, Method draggable, Field suggestion) {
        this.reorder = reorder;
        this.draggable = draggable;
        this.suggestion = suggestion;
    }

    void cancel(ViewGroup group) {
        View view = current.get();
        if (view != null && view.getParent() == group) reset(view);
    }

    private void reset(View view) {
        view.removeCallbacks(arm);
        if (armed && view.getParent() != null) view.getParent().requestDisallowInterceptTouchEvent(false);
        if (moving) {
            view.setTranslationX(0);
            view.setTranslationY(0);
            view.setTranslationZ(z);
        }
        armed = moving = false;
        current.clear();
    }

    void handle(HookInstaller.Call call, ViewGroup group, View view, MotionEvent event)
            throws ReflectiveOperationException {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            View previous = current.get();
            if (previous != null) reset(previous);
            if (suggestion.get(view) == null || !Boolean.TRUE.equals(draggable.invoke(view))) return;
            current = new WeakReference<>(view);
            downX = event.getRawX();
            downY = event.getRawY();
            view.postDelayed(arm, 300);
        }
        if (view != current.get()) return;
        // Returning false leaves Android's normal click and long-click handling in place.
        call.setResult(false);
        float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
        if (event.getPointerCount() != 1 || action == MotionEvent.ACTION_CANCEL) {
            call.setResult(moving);
            reset(view);
        } else if (action == MotionEvent.ACTION_MOVE) {
            if (!moving) {
                int slop = ViewConfiguration.get(view.getContext()).getScaledTouchSlop();
                if (dx * dx + dy * dy <= slop * slop) return;
                if (!armed) {
                    reset(view);
                    return;
                }
                view.cancelLongPress();
                view.setPressed(false);
                z = view.getTranslationZ();
                view.setTranslationZ(z + view.getHeight());
                moving = true;
            }
            view.setTranslationX(dx);
            view.setTranslationY(dy);
            call.setResult(true);
        } else if (action == MotionEvent.ACTION_UP) {
            boolean drop = moving;
            reset(view);
            if (!drop) return;
            call.setResult(true);
            float x = view.getLeft() + view.getWidth() / 2f + dx;
            float y = view.getTop() + view.getHeight() / 2f + dy;
            for (int i = 0; i < group.getChildCount(); i++) {
                View target = group.getChildAt(i);
                if (target == view || target.getVisibility() != View.VISIBLE
                        || x < target.getLeft() || x >= target.getRight()
                        || y < target.getTop() || y >= target.getBottom()
                        || !suggestion.getDeclaringClass().isInstance(target)) continue;
                Object to = suggestion.get(target);
                Object from = suggestion.get(view);
                if (to != null && from != null && Boolean.TRUE.equals(draggable.invoke(target)))
                    reorder.invoke(call.thisObject, 0, from, to);
                return;
            }
        }
    }
}
