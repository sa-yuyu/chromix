// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.test.InstrumentationTestCase;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public final class TabSheetSwipeDeviceTest extends InstrumentationTestCase {
    private static void gesture(View view, int y, int dx, int dy, int end) {
        int x = view.getWidth() / 2;
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, end}) {
            boolean down = action == MotionEvent.ACTION_DOWN;
            MotionEvent event = MotionEvent.obtain(0, down ? 0 : action == MotionEvent.ACTION_MOVE ? 60 : 120,
                    action, down ? x : x + dx, down ? y : y + dy, 0);
            try { view.dispatchTouchEvent(event); }
            finally { event.recycle(); }
        }
    }

    public void testSwipeCancelsPressedButtonAndAlsoWorksOnEmptySpace() throws Throwable {
        runTestOnUiThread(() -> {
            var context = getInstrumentation().getTargetContext();
            int unit = NativeUi.dp(context, 40);
            List<Integer> steps = new ArrayList<>();
            var card = new TabSheetSwipe(context) {
                @Override boolean canStart(float y) { return y >= unit && y < 5 * unit; }
                @Override void drag(float dx) {}
                @Override void finish(int step) { steps.add(step); }
            };
            // Observe dispatch synchronously. A detached View queues performClick until attachment.
            View button = new View(context) {
                @Override public boolean onTouchEvent(MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_UP) performClick();
                    return true;
                }
                @Override public boolean performClick() {
                    steps.add(9);
                    return super.performClick();
                }
            };
            card.addView(button, -1, unit * 3);
            int spec = View.MeasureSpec.makeMeasureSpec(unit * 6, View.MeasureSpec.EXACTLY);
            card.measure(spec, spec);
            card.layout(0, 0, unit * 6, unit * 6);
            gesture(card, unit * 2, -2 * unit, 0, MotionEvent.ACTION_UP);
            gesture(card, unit * 4, 2 * unit, 0, MotionEvent.ACTION_UP);
            gesture(card, unit * 4, -unit, 0, MotionEvent.ACTION_UP);
            gesture(card, unit * 2, -2 * unit, 0, MotionEvent.ACTION_CANCEL);
            gesture(card, unit * 4, -2 * unit, 3 * unit, MotionEvent.ACTION_UP);
            gesture(card, unit * 5, -2 * unit, 0, MotionEvent.ACTION_UP);
            assertEquals(List.of(1, -1, 0, 0), steps);
            gesture(card, unit * 2, 0, 0, MotionEvent.ACTION_UP);
            assertEquals(List.of(1, -1, 0, 0, 9), steps);
        });
    }
}
