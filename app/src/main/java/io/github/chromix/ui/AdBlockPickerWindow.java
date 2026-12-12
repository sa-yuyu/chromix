package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;

/** A genuinely small, non-modal window: touches outside it still reach the Chrome page. */
final class AdBlockPickerWindow extends LinearLayout {
    final LinearLayout header;
    final LinearLayout content;
    private final ScrollView scroll;
    private final Activity activity;
    private final Dialog dialog;
    private final View owner;
    private final ViewTreeObserver.OnGlobalLayoutListener ownerObserver = this::position;
    private final ViewTreeObserver.OnGlobalLayoutListener observer = this::laidOut;
    private boolean expanded, dockTop, manual, disposed, positioning;
    private int left, top, originX, originY;
    private boolean originKnown;
    private int maxHeight;

    AdBlockPickerWindow(Activity activity, Dialog dialog) {
        super(dialog.getContext());
        this.activity = activity; this.dialog = dialog;
        owner = activity.getWindow().getDecorView();
        Context context = getContext();
        setOrientation(VERTICAL);
        setPadding(dp(8), dp(8), dp(8), dp(8));
        setBackground(NativeUi.shape(context, NativeUi.panelSurface(context), 24));
        setClipToOutline(true);
        header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        addView(header, new LayoutParams(-1, -2));
        scroll = new ScrollView(context);
        scroll.setFillViewport(false);
        scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
        content = new LinearLayout(context); content.setOrientation(VERTICAL);
        content.setPadding(dp(16), dp(8), dp(16), dp(8));
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));
        // Only the editor scrolls when rotation, large fonts or the keyboard reduce available space.
        addView(scroll, new LayoutParams(-1, -2, 1));
        scroll.setVisibility(GONE);
        NativeUi.focusPageOnAttach(this);
    }

    private void laidOut() {
        // Read the origin only after layout acknowledges the applied attributes. Several drag
        // events can update x/y before the next layout; subtracting those from old coordinates drifts.
        Window window = dialog.getWindow();
        if (window != null && dialog.isShowing()) {
            int[] location = new int[2]; window.getDecorView().getLocationOnScreen(location);
            WindowManager.LayoutParams params = window.getAttributes();
            originX = location[0] - params.x; originY = location[1] - params.y;
            originKnown = true;
        }
        position();
    }

    private int dp(int value) { return NativeUi.dp(getContext(), value); }

    @android.annotation.SuppressLint("RtlHardcoded") // x/y are physical screen coordinates, including in RTL.
    boolean show() {
        dialog.setContentView(this); dialog.setCanceledOnTouchOutside(false);
        Window window = dialog.getWindow();
        if (window == null) return false;
        window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        window.setGravity(Gravity.TOP | Gravity.LEFT);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
        window.setWindowAnimations(0);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        if (!NativeUi.showDialog(activity, dialog)) return false;
        owner.getViewTreeObserver().addOnGlobalLayoutListener(ownerObserver);
        getViewTreeObserver().addOnGlobalLayoutListener(observer);
        position();
        return true;
    }

    void present(boolean expanded, boolean dockTop, boolean newSelection) {
        this.expanded = expanded; this.dockTop = dockTop;
        if (newSelection) manual = false;
        scroll.setVisibility(expanded ? VISIBLE : GONE);
        position();
    }

    private Rect visibleBounds() {
        Rect bounds = new Rect(); owner.getWindowVisibleDisplayFrame(bounds);
        if (bounds.isEmpty()) {
            int[] location = new int[2]; owner.getLocationOnScreen(location);
            bounds.set(location[0], location[1], location[0] + owner.getWidth(), location[1] + owner.getHeight());
        }
        // The dialog can own the IME even when Chrome's underlying window hasn't resized.
        if (dialog.isShowing()) {
            Rect visible = new Rect(); dialog.getWindow().getDecorView().getWindowVisibleDisplayFrame(visible);
            if (!visible.isEmpty() && !bounds.intersect(visible)) bounds.set(visible);
        }
        int inset = dp(8);
        if (bounds.width() > inset * 2 && bounds.height() > inset * 2) bounds.inset(inset, inset);
        return bounds;
    }

    @Override protected void onMeasure(int width, int height) {
        int limit = maxHeight > 0 ? maxHeight : getResources().getDisplayMetrics().heightPixels;
        if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED) limit = Math.min(limit, MeasureSpec.getSize(height));
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(limit, MeasureSpec.AT_MOST));
    }

    private void position() {
        if (disposed || positioning || !dialog.isShowing()) return;
        Window window = dialog.getWindow();
        if (window == null || activity.isDestroyed()) return;
        positioning = true;
        try {
            Rect bounds = visibleBounds();
            if (bounds.width() <= 0 || bounds.height() <= 0) return;
            WindowManager.LayoutParams params = window.getAttributes();
            if (!originKnown) { originX = bounds.left - dp(8); originY = bounds.top - dp(8); }
            int width = Math.min(bounds.width(), dp(expanded ? 480 : 320));
            maxHeight = Math.min(bounds.height(), Math.max(dp(64), Math.round(bounds.height() * .65f)));
            measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
            int height = getMeasuredHeight();
            if (!manual) {
                left = bounds.left + (bounds.width() - width) / 2;
                top = dockTop ? bounds.top : bounds.bottom - height;
            }
            left = clamp(left, bounds.left, bounds.right - width);
            top = clamp(top, bounds.top, bounds.bottom - height);
            int x = left - originX, y = top - originY;
            if (params.width != width || params.height != height || params.x != x || params.y != y) {
                params.width = width; params.height = height; params.x = x; params.y = y;
                window.setAttributes(params);
            }
        } finally { positioning = false; }
    }

    private static int clamp(int value, int low, int high) { return Math.max(low, Math.min(value, high)); }

    void draggable(View handle, Runnable click, Runnable beforeDrag) {
        handle.setOnClickListener(view -> click.run());
        handle.setOnTouchListener(new OnTouchListener() {
            float startX, startY;
            int startLeft, startTop;
            boolean dragging;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startX = event.getRawX(); startY = event.getRawY();
                        startLeft = left; startTop = top; dragging = false;
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = event.getRawX() - startX, dy = event.getRawY() - startY;
                        if (!dragging && Math.hypot(dx, dy) > ViewConfiguration.get(getContext()).getScaledTouchSlop()) {
                            dragging = true; beforeDrag.run();
                        }
                        if (dragging) {
                            manual = true; left = startLeft + Math.round(dx); top = startTop + Math.round(dy);
                            position();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> { if (!dragging) view.performClick(); return true; }
                    case MotionEvent.ACTION_CANCEL -> { return true; }
                    default -> { return false; }
                }
            }
        });
    }

    void dispose() {
        disposed = true;
        if (owner.getViewTreeObserver().isAlive()) owner.getViewTreeObserver().removeOnGlobalLayoutListener(ownerObserver);
        if (getViewTreeObserver().isAlive()) getViewTreeObserver().removeOnGlobalLayoutListener(observer);
    }
}
