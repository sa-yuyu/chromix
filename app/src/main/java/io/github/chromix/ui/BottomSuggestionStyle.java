// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Path;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;

/** Chrome's suggestion models keep their original top-to-bottom group positions. */
final class BottomSuggestionStyle {
    final int gravity;
    private final Outline outline = new Outline();
    private final Rect bounds = new Rect();
    private final Path viewport = new Path();

    BottomSuggestionStyle(int gravity) {
        this.gravity = gravity;
    }

    // Called by the dropdown's ItemDecoration before RecyclerView draws its children.
    boolean draw(Canvas canvas, ViewGroup list, int thickness) {
        if (list.getChildCount() == 0 || thickness <= 0) return false;
        float radius = 0;
        int top = list.getPaddingTop();
        int bottom = list.getHeight() - list.getPaddingBottom();
        int left = list.getWidth();
        int right = 0;
        View lower = null;
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            left = Math.min(left, row.getLeft());
            right = Math.max(right, row.getRight());
            ViewOutlineProvider provider = row.getOutlineProvider();
            if (provider instanceof Flipped flipped) provider = flipped.original;
            if ((radius == 0 || row.getClipToOutline()) && provider != null
                    && provider != ViewOutlineProvider.BACKGROUND) {
                outline.setEmpty();
                provider.getOutline(row, outline);
                if (outline.getRadius() > 0 && outline.getRect(bounds)) {
                    radius = outline.getRadius();
                    if (row.getClipToOutline() && bounds.top + bounds.bottom != row.getHeight()
                            && !(row.getOutlineProvider() instanceof Flipped)) {
                        Flipped flipped = new Flipped(provider);
                        row.setOutlineProvider(flipped);
                        row.addOnAttachStateChangeListener(flipped);
                    }
                }
            }
            // Chrome cuts a strip from the bottom of each row except the last.
            // In reverse layout only touching neighbours share a divider.
            if (lower != null && lower.getTop() == row.getBottom()) {
                // Don't leave a hairline across the rounded cap for a barely visible row.
                float y = lower.getY();
                if (y - top >= radius && bottom - y >= radius) {
                    canvas.clipOutRect(lower.getX(), y, lower.getX() + lower.getWidth(), y + thickness);
                }
            }
            lower = row;
        }
        // A long list may have both group endpoints outside the visible viewport.
        if (radius > 0 && left < right && top < bottom) {
            viewport.rewind();
            viewport.addRoundRect(left, top, right, bottom, radius, radius, Path.Direction.CW);
            canvas.clipPath(viewport);
        }
        return true;
    }

    void restore(ViewGroup list) {
        for (int i = 0; i < list.getChildCount(); i++) {
            View row = list.getChildAt(i);
            if (row.getOutlineProvider() instanceof Flipped flipped) flipped.restore(row);
        }
    }

    // Chrome extends a round rect past the square edge by one radius. Mirror
    // that extension, leaving the row contents, touch targets and ripple intact.
    private static final class Flipped extends ViewOutlineProvider implements View.OnAttachStateChangeListener {
        final ViewOutlineProvider original;
        private final Rect rect = new Rect();

        Flipped(ViewOutlineProvider original) { this.original = original; }

        @Override public void getOutline(View view, Outline out) {
            original.getOutline(view, out);
            if (out.getRect(rect)) out.offset(0, view.getHeight() - rect.top - rect.bottom);
        }

        void restore(View row) {
            row.removeOnAttachStateChangeListener(this);
            if (row.getOutlineProvider() == this) row.setOutlineProvider(original);
        }

        @Override public void onViewAttachedToWindow(View row) {}
        @Override public void onViewDetachedFromWindow(View row) { restore(row); }
    }
}
