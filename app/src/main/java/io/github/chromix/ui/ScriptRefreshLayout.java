package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;


import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;

/** Top-only pull gesture around a native scroll list; ordinary scrolling stays with the child. */
@android.annotation.SuppressLint("ViewConstructor") // Created with the host's resolved accent; never inflated from XML.
final class ScriptRefreshLayout extends FrameLayout {
    final ScrollView scroll;
    private final ProgressBar indicator;
    private final float trigger;
    private final int slop;
    private float startX, startY, distance;
    private boolean eligible, dragging, refreshing;
    Runnable onRefresh = () -> {};
    boolean canRefresh = true;

    ScriptRefreshLayout(Context context, int accent) {
        super(context);
        float density = getResources().getDisplayMetrics().density;
        trigger = 72 * density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        scroll = new ScrollView(context); scroll.setFillViewport(true);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        addView(scroll, new LayoutParams(-1, -1));
        indicator = new ProgressBar(context); indicator.setIndeterminateTintList(ColorStateList.valueOf(accent));
        int size = Math.round(40 * density), padding = Math.round(8 * density);
        indicator.setPadding(padding, padding, padding, padding);
        indicator.setBackground(NativeUi.shape(context, NativeUi.groupSurface(context), 24));
        indicator.setElevation(3 * density); indicator.setVisibility(GONE);
        LayoutParams params = new LayoutParams(size, size, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        params.topMargin = padding; addView(indicator, params);
    }

    void refreshing(boolean value) {
        refreshing = value; indicator.setVisibility(value ? VISIBLE : GONE);
        indicator.setAlpha(1); indicator.setTranslationY(0);
        indicator.setContentDescription(value ? string(getContext(), R.string.checking_for_updates) : string(getContext(), R.string.pull_down_to_check_for_updates));
    }

    @Override public void requestDisallowInterceptTouchEvent(boolean disallow) {
        // ScrollView can claim the gesture on DOWN when the list overflows. Keep
        // observing until direction is known, otherwise top-edge pulls never arrive.
        if (disallow && eligible && !refreshing) return;
        super.requestDisallowInterceptTouchEvent(disallow);
    }

    @Override public boolean onInterceptTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            startX = event.getX(); startY = event.getY(); dragging = false; distance = 0;
            eligible = canRefresh && !refreshing && !scroll.canScrollVertically(-1);
        } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && eligible && event.getPointerCount() == 1) {
            float dy = event.getY() - startY, dx = Math.abs(event.getX() - startX);
            if (dy > slop && dy > dx * 1.5f && !scroll.canScrollVertically(-1)) {
                dragging = true; return true;
            }
            if (dy < -slop || dx > slop) eligible = false;
        }
        return false;
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!dragging) return super.onTouchEvent(event);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_MOVE -> {
                distance = Math.max(0, event.getY() - startY);
                indicator.setVisibility(VISIBLE); indicator.setAlpha(Math.min(1, distance / trigger));
                indicator.setTranslationY(Math.min(distance * .35f, trigger * .35f));
            }
            case MotionEvent.ACTION_UP -> {
                dragging = false;
                if (canRefresh && distance >= trigger) { refreshing(true); onRefresh.run(); }
                else refreshing(false);
                performClick();
            }
            case MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> { dragging = false; refreshing(false); }
        }
        return true;
    }
    @Override public boolean performClick() { super.performClick(); return true; }
}
