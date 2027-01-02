// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

/** Intercept only horizontal gestures. Leave vertical scrolling and ordinary taps to the surrounding views. */
abstract class HorizontalSwipeLayout extends LinearLayout {
    private final int slop;
    private final int distance;
    private float startX, startY;
    private boolean tracking, dragging;

    HorizontalSwipeLayout(Context context) {
        super(context);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        distance = NativeUi.dp(context, 56);
        setOrientation(VERTICAL);
    }

    abstract boolean canStart(float y);
    abstract void drag(float dx);
    abstract void finish(int step);

    private boolean horizontal(MotionEvent e) {
        if (!tracking || dragging) return dragging;
        float dx = Math.abs(e.getX() - startX);
        float dy = Math.abs(e.getY() - startY);
        if (Math.max(dx, dy) > slop) {
            dragging = dx > dy * 1.3f;
            tracking = dragging;
        }
        return dragging;
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                tracking = canStart(e.getY());
                dragging = false;
                startX = e.getX();
                startY = e.getY();
            }
            case MotionEvent.ACTION_MOVE -> {
                if (horizontal(e)) {
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    drag(e.getX() - startX);
                    return true; // Android sends CANCEL to the pressed row or button.
                }
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> tracking = false;
        }
        return false;
    }

    // Blank space has no clickable child, so its DOWN and all subsequent moves arrive here.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    @Override public boolean onTouchEvent(MotionEvent e) {
        if (!tracking && !dragging) return super.onTouchEvent(e);
        float dx = e.getX() - startX;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE -> {
                if (horizontal(e)) drag(dx);
            }
            case MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                boolean commit = e.getActionMasked() == MotionEvent.ACTION_UP && dragging
                        && Math.abs(dx) >= distance && Math.abs(dx) > Math.abs(e.getY() - startY);
                boolean moved = dragging;
                tracking = dragging = false;
                if (moved) finish(commit ? (dx < 0 ? 1 : -1) : 0);
            }
        }
        return true;
    }
}
