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
    private final Opening opening;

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
        opening = new Opening(imeHeight(), position[1]);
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
        if (opening.settled(ime)) return true;
        field.getLocationInWindow(position);
        return opening.shouldDraw(ime, position[1], field.getHeight());
    }

    static final class Opening {
        // At most one target-layout frame and two initial navigation-inset frames.
        // Never wait indefinitely for a keyboard that stops or cancels its animation.
        private static final int MAX_DEFERRED_FRAMES = 3;
        private int previousIme;
        private int stableY;
        private int remaining;

        Opening(int ime, int y) {
            previousIme = ime;
            stableY = y;
        }

        boolean settled(int ime) {
            return previousIme > 0 && ime > 0 && remaining == 0;
        }

        boolean shouldDraw(int ime, int y, int fieldHeight) {
            // Chrome can apply the final keyboard offset first, then drop the navigation
            // bar inset before the keyboard reaches it. Keep the original edge for both.
            if (previousIme == 0 && ime > 0) remaining = MAX_DEFERRED_FRAMES;
            previousIme = ime;
            int rise = stableY - y;
            boolean jump = ime > 0 && rise > fieldHeight && rise > ime / 2;
            if (ime > 0 && remaining > 0 && (jump || y > stableY)) {
                remaining--;
                return false;
            }
            remaining = 0;
            stableY = y;
            return true;
        }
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
