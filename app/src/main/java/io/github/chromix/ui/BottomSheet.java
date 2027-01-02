// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import io.github.chromix.R;

/** Common edge-to-edge window and drag handle for the menu, tabs and page panels. */
final class BottomSheet {
    private BottomSheet() {}

    static GradientDrawable sheetBackground(Context ctx) {
        GradientDrawable bg = NativeUi.shape(ctx, NativeUi.panelSurface(ctx), 0);
        float radius = NativeUi.dp(ctx, UiMetrics.SHEET_RADIUS);
        bg.setCornerRadii(new float[]{radius, radius, radius, radius, 0, 0, 0, 0});
        return bg;
    }

    // Window insets are physical. FrameLayout.CENTER_HORIZONTAL adds the full difference
    // between the two margins, shifting a sheet too far away from a one-sided cutout.
    record Bounds(int left, int width) {
        static Bounds fit(int viewport, int leftInset, int rightInset, int maxWidth) {
            int available = Math.max(0, viewport - leftInset - rightInset);
            int width = Math.min(available, maxWidth);
            return new Bounds(leftInset + (available - width) / 2, width);
        }
    }

    static boolean show(Activity activity, Dialog dialog, View card) {
        Context ctx = card.getContext();
        dialog.setCanceledOnTouchOutside(true);
        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.LEFT);
        Rect safe = new Rect();
        int maxSheetWidth = NativeUi.dp(ctx, UiMetrics.SHEET_MAX_WIDTH);
        FrameLayout root = new FrameLayout(ctx) {
            @Override protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                    int viewport = MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight();
                    Bounds bounds = Bounds.fit(viewport, safe.left, safe.right, maxSheetWidth);
                    cardLp.width = bounds.width();
                    cardLp.leftMargin = bounds.left();
                }
                super.onMeasure(widthMeasureSpec, heightMeasureSpec);
            }
        };

        View scrim = new View(ctx);
        scrim.setBackgroundColor(0x66000000);
        scrim.setClickable(true);
        scrim.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        scrim.setOnClickListener(v -> dialog.dismiss());
        root.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card.setClickable(true);
        root.addView(card, cardLp);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int left = safe.left;
            int right = safe.right;
            EdgeToEdgeDialog.readInsets(insets, safe);
            if (left != safe.left || right != safe.right || cardLp.topMargin != safe.top) {
                cardLp.topMargin = safe.top;
                view.requestLayout();
            }
            // The surface extends behind navigation, while buttons and scroll content stay clear.
            card.setPadding(0, 0, 0, safe.bottom);
            return insets;
        });

        if (!EdgeToEdgeDialog.showSheet(activity, dialog, root)) return false;
        if (ValueAnimator.areAnimatorsEnabled()) {
            scrim.setAlpha(0f);
            scrim.animate().alpha(1f).setDuration(140).start();
            card.setAlpha(0.85f);
            card.setTranslationY(NativeUi.dp(ctx, 24));
            card.animate().alpha(1f).translationY(0f)
                    .setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
        }

        return true;
    }

    static View addHandle(LinearLayout card, Dialog dialog) {
        Context ctx = card.getContext();
        FrameLayout dragHandle = new FrameLayout(ctx);
        View handle = new View(ctx);
        handle.setBackground(NativeUi.shape(ctx, NativeUi.surfaceHighest(ctx), UiMetrics.HANDLE_RADIUS));
        handle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams handleLp = new FrameLayout.LayoutParams(
                NativeUi.dp(ctx, UiMetrics.HANDLE_WIDTH), NativeUi.dp(ctx, UiMetrics.HANDLE_HEIGHT), Gravity.CENTER);
        dragHandle.addView(handle, handleLp);
        dragHandle.setContentDescription(ModuleStrings.string(ctx, R.string.drag_down_to_close));
        dragHandle.setOnClickListener(v -> dialog.dismiss());
        attachDragDismiss(ctx, dragHandle, card, dialog);
        card.addView(dragHandle, 0, new LinearLayout.LayoutParams(-1, NativeUi.dp(ctx, UiMetrics.CONTROL_HEIGHT)));

        return handle;
    }

    private static void attachDragDismiss(Context ctx, View handle, View card, Dialog dialog) {
        int slop = ViewConfiguration.get(ctx).getScaledTouchSlop();
        int threshold = NativeUi.dp(ctx, 72);
        handle.setOnTouchListener(new View.OnTouchListener() {
            float startX, startY;
            boolean dragging;
            @Override public boolean onTouch(View view, MotionEvent event) {
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        startX = event.getRawX();
                        startY = event.getRawY();
                        dragging = false;
                        ViewParent parent = view.getParent();
                        if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float delta = event.getRawY() - startY;
                        if (!dragging && delta > slop && delta > Math.abs(event.getRawX() - startX)) {
                            dragging = true;
                        }
                        if (dragging) card.setTranslationY(Math.max(0f, delta));
                        return true;
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        ViewParent parent = view.getParent();
                        if (parent != null) parent.requestDisallowInterceptTouchEvent(false);
                        if (event.getActionMasked() == MotionEvent.ACTION_UP && dragging
                                && card.getTranslationY() > threshold) {
                            dialog.dismiss();
                        } else if (!dragging && event.getActionMasked() == MotionEvent.ACTION_UP) {
                            view.performClick();
                        } else if (card.getTranslationY() != 0f) {
                            if (ValueAnimator.areAnimatorsEnabled()) {
                                card.animate().translationY(0f).setDuration(180).start();
                            } else {
                                card.setTranslationY(0f);
                            }
                        }
                        return true;
                    }
                    default -> { return false; }
                }
            }
        });
    }
}
