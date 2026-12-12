package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;
import io.github.chromix.R;


import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** Content-sized sheet following Chrome's NTP customization layout and theme. */
final class ScriptPanelLayout extends LinearLayout {
    final ScrollView scroll;
    final LinearLayout content;
    private final android.widget.FrameLayout dragHandle;

    ScriptPanelLayout(Context context) {
        super(context);
        setOrientation(VERTICAL);
        GradientDrawable background = NativeUi.shape(context, NativeUi.panelSurface(context), 0);
        float radius = dp(28);
        background.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        setBackground(background);
        setClipToOutline(true);
        dragHandle = new android.widget.FrameLayout(context);
        View handle = new View(context);
        int handleColor = NativeUi.color(context, android.R.attr.textColorSecondary);
        handle.setBackground(NativeUi.shape(context, (handleColor & 0xffffff) | 0x66000000, 2));
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        android.widget.FrameLayout.LayoutParams handleParams = new android.widget.FrameLayout.LayoutParams(
                dp(32), dp(4), Gravity.CENTER);
        dragHandle.addView(handle, handleParams);
        int margin = dp(12);
        addView(dragHandle, new LayoutParams(-1, handleParams.height + margin * 2));
        scroll = new ScrollView(context);
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);
        scroll.setClipToPadding(false);
        addView(scroll, new LayoutParams(-1, -2));
        content = new LinearLayout(context);
        content.setOrientation(VERTICAL);
        // One shared inset keeps panel titles, site labels and script rows aligned.
        content.setPaddingRelative(dp(24), 0, dp(24), dp(16));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        setOnApplyWindowInsetsListener((view, insets) -> {
            setPadding(insets.getSystemWindowInsetLeft(), 0, insets.getSystemWindowInsetRight(),
                    insets.getSystemWindowInsetBottom());
            return insets;
        });
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    @Override protected void onMeasure(int width, int height) {
        int limit = (int) (getResources().getDisplayMetrics().heightPixels * .85f);
        if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) limit = Math.min(limit, MeasureSpec.getSize(height));
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
    }

    boolean show(android.app.Activity activity, Dialog dialog) {
        dialog.setContentView(this);
        dialog.setCanceledOnTouchOutside(true);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setElevation(0f);
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                window.setBackgroundBlurRadius(0);
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND);
            }
            window.setGravity(Gravity.BOTTOM);
            window.setWindowAnimations(android.R.style.Animation_InputMethod);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.6f);
        }
        if (!NativeUi.showDialog(activity, dialog)) return false;
        if (window != null) {
            window.setLayout(Math.min(getResources().getDisplayMetrics().widthPixels, dp(640)), -2);
        }
        requestApplyInsets();
        // The handle owns dragging; toolbar buttons and list scrolling retain their gestures.
        dragHandle.setContentDescription(string(getContext(), R.string.drag_down_to_close));
        dragHandle.setOnClickListener(view -> dialog.dismiss());
        dragHandle.setOnTouchListener(new OnTouchListener() {
            float startX, startY;
            boolean dragging;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startX = event.getRawX(); startY = event.getRawY(); dragging = false;
                        view.getParent().requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float delta = event.getRawY() - startY;
                        if (!dragging && delta > ViewConfiguration.get(getContext()).getScaledTouchSlop()
                                && delta > Math.abs(event.getRawX() - startX)) {
                            dragging = true; view.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (dragging) setTranslationY(Math.max(0, delta));
                        else if (delta < -ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                            view.getParent().requestDisallowInterceptTouchEvent(false);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.getParent().requestDisallowInterceptTouchEvent(false);
                        if (event.getActionMasked() == MotionEvent.ACTION_UP && dragging && getTranslationY() > dp(72)) {
                            dialog.dismiss();
                        } else animate().translationY(0).setDuration(180).start();
                        if (!dragging && event.getActionMasked() == MotionEvent.ACTION_UP) view.performClick();
                        return true;
                    }
                    default -> { return false; }
                }
            }
        });
        return true;
    }
}
