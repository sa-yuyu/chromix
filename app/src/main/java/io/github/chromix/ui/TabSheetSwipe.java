// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;

/** Keep the tab sheet height stable when switching between lists. */
abstract class TabSheetSwipe extends HorizontalSwipeLayout {
    TabSheetSwipe(Context context) {
        super(context);
    }

    private int previousWidthSpec, previousHeightSpec;
    private int retainedHeight;

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        // LinearLayout distributes the retained space to the weighted list. A new
        // window size or a shorter available viewport must still be able to shrink.
        if (widthSpec != previousWidthSpec || heightSpec != previousHeightSpec) {
            retainedHeight = 0;
            previousWidthSpec = widthSpec;
            previousHeightSpec = heightSpec;
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected int getSuggestedMinimumHeight() {
        return Math.max(super.getSuggestedMinimumHeight(), retainedHeight);
    }

    @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
        super.onLayout(changed, l, t, r, b);
        retainedHeight = b - t;
    }
}
