// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.animation.ValueAnimator;
import android.os.Build;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.WindowInsets;
import java.util.WeakHashMap;

/** Keep Chrome's bottom toolbar on the IME animation path during the initial insets dispatch. */
final class BottomInputAnimation implements ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
    private static final WeakHashMap<View, Boolean> watching = new WeakHashMap<>();
    private final View field;
    private final ViewTreeObserver tree;
    private final int[] position = new int[2];
    private int previousIme;
    private int previousY;

    static void watch(View field) {
        if (Build.VERSION.SDK_INT < 30 || !field.isAttachedToWindow()
                || watching.containsKey(field) || !ValueAnimator.areAnimatorsEnabled()) return;
        watching.put(field, true);
        BottomInputAnimation animation = new BottomInputAnimation(field);
        field.addOnAttachStateChangeListener(animation);
        animation.tree.addOnPreDrawListener(animation);
    }

    private BottomInputAnimation(View field) {
        this.field = field;
        tree = field.getViewTreeObserver();
        field.getLocationInWindow(position);
        previousY = position[1];
        previousIme = imeHeight();
    }

    private int imeHeight() {
        WindowInsets insets = field.getRootWindowInsets();
        return insets == null || Build.VERSION.SDK_INT < 30 ? 0 : insets.getInsets(WindowInsets.Type.ime()).bottom;
    }

    @Override public boolean onPreDraw() {
        if (!field.hasFocus() || !field.isAttachedToWindow()) {
            stop();
            return true;
        }
        int ime = imeHeight();
        if (previousIme > 0 && ime > 0) return true;
        field.getLocationInWindow(position);
        // Android reports the final insets before the first animation progress callback.
        // Chrome can lay out at that final offset for one frame, then return to the bottom.
        boolean jump = prematureOffset(previousIme, ime, previousY - position[1], field.getHeight());
        previousIme = ime;
        previousY = position[1];
        return !jump;
    }

    static boolean prematureOffset(int previousIme, int ime, int rise, int fieldHeight) {
        return previousIme == 0 && ime > 0 && rise > fieldHeight && rise > ime / 2;
    }

    @Override public void onViewAttachedToWindow(View view) {}
    @Override public void onViewDetachedFromWindow(View view) { stop(); }

    private void stop() {
        watching.remove(field);
        field.removeOnAttachStateChangeListener(this);
        if (tree.isAlive()) tree.removeOnPreDrawListener(this);
    }
}
