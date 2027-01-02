// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import io.github.chromix.script.BottomToolbarConfig;

/** Place the tab sheet's three actions against Chrome's outer slots or the sheet's own bounds. */
final class TabSheetActions extends FrameLayout {
    private final LinearLayout bar;
    private final int[] location = new int[2];
    private Placement placement;

    TabSheetActions(Context ctx, LinearLayout bar) {
        super(ctx);
        this.bar = bar;
        setMinimumHeight(NativeUi.dp(ctx, UiMetrics.CONTROL_HEIGHT));
    }

    record Span(int left, int right) {
        int width() { return right - left; }
        int center() { return left + width() / 2; }
    }

    record Placement(Span first, Span add, Span last, boolean aligned) {
        static Placement fit(int width, int control, boolean rtl, Span first, Span last) {
            // The host toolbar may span the entire screen while the sheet is capped at 600dp.
            // Leave room for both touch targets and the button in between, even after rotation.
            boolean aligned = first != null && last != null && first.width() >= control && last.width() >= control
                    && Math.max(first.right, last.right) - Math.min(first.left, last.left) <= width
                    && Math.abs(last.center() - first.center()) >= 2 * control;
            if (!aligned) {
                int columns = BottomToolbarConfig.SLOT_COUNT;
                int size = Math.min(control, width / 3);
                Span left = new Span(0, Math.max(size, width / columns));
                Span right = new Span(Math.min(width - size, width * (columns - 1) / columns), width);
                first = rtl ? right : left;
                last = rtl ? left : right;
                control = size;
            }
            int start = Math.min(first.center(), last.center()) - control / 2 + control;
            int end = Math.max(first.center(), last.center()) - control / 2;
            return new Placement(first, new Span(start, end), last, aligned);
        }

        int offset(int origin, int width) {
            return Math.max(-Math.min(first.left, last.left),
                    Math.min(origin, width - Math.max(first.right, last.right)));
        }

        Span child(int index) {
            return switch (index) {
                case 0 -> first;
                case 1 -> add;
                case 2 -> last;
                default -> throw new IndexOutOfBoundsException(Integer.toString(index));
            };
        }
    }

    private boolean hasSlots() {
        if (bar == null || bar.getWidth() == 0 || bar.getChildCount() < BottomToolbarConfig.SLOT_COUNT) return false;
        for (int i = 0; i < BottomToolbarConfig.SLOT_COUNT; i++) {
            View slot = bar.getChildAt(i);
            if (slot.getVisibility() != VISIBLE || slot.getWidth() == 0) return false;
        }
        return true;
    }

    private Span slot(int index) {
        View view = bar.getChildAt(index);
        return new Span(view.getLeft(), view.getRight());
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = resolveSize(Math.max(getMinimumHeight(), bar == null ? 0 : bar.getHeight()), heightSpec);
        setMeasuredDimension(width, height);
        boolean measured = hasSlots();
        placement = Placement.fit(width, getMinimumHeight(), getLayoutDirection() == LAYOUT_DIRECTION_RTL,
                measured ? slot(0) : null, measured ? slot(BottomToolbarConfig.SLOT_COUNT - 1) : null);
        for (int i = 0; i < getChildCount(); i++) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(placement.child(i).width(), MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
        }
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int offset = 0;
        if (placement.aligned() && bar.isAttachedToWindow()) {
            getLocationOnScreen(location);
            int origin = location[0];
            bar.getLocationOnScreen(location);
            offset = placement.offset(location[0] - origin, right - left);
        }
        for (int i = 0; i < getChildCount(); i++) {
            Span slot = placement.child(i);
            getChildAt(i).layout(offset + slot.left(), 0, offset + slot.right(), bottom - top);
        }
    }
}
