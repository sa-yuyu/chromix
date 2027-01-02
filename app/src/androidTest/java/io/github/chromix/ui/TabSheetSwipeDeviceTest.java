// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.test.InstrumentationTestCase;
import android.view.MotionEvent;
import android.view.View;
import java.util.ArrayList;
import java.util.List;

public final class TabSheetSwipeDeviceTest extends InstrumentationTestCase {
    public void testOpenCentersActiveTabOnceAndClampsAtEnds() throws Throwable {
        runTestOnUiThread(() -> {
            var context = getInstrumentation().getTargetContext();
            int row = NativeUi.dp(context, UiMetrics.ROW_HEIGHT);
            var list = new TabSheet.TabList(context);
            list.setDivider(null);
            list.setPadding(0, 0, 0, 0);
            list.setAdapter(new android.widget.BaseAdapter() {
                @Override public int getCount() { return 100; }
                @Override public Object getItem(int position) { return position; }
                @Override public long getItemId(int position) { return position; }
                @Override public View getView(int position, View recycled, android.view.ViewGroup parent) {
                    View item = recycled == null ? new View(context) : recycled;
                    item.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, row));
                    return item;
                }
            });
            var saved = new TabSheetPosition(TabSheetPosition.Mode.REGULAR, null,
                    TabSheetPosition.Sort.ORIGINAL, 8, -10);
            Runnable layout = () -> {
                int spec = View.MeasureSpec.makeMeasureSpec(5 * row, View.MeasureSpec.EXACTLY);
                list.measure(spec, spec);
                list.layout(0, 0, 5 * row, 5 * row);
            };
            list.openAt(50, saved, false);
            layout.run();
            assertEquals(48, list.getFirstVisiblePosition());
            assertEquals(2 * row, list.getChildAt(2).getTop());
            list.setSelectionFromTop(10, 0);
            layout.run();
            assertEquals(10, list.getFirstVisiblePosition());
            list.openAt(99, saved, false);
            layout.run();
            assertEquals(99, list.getLastVisiblePosition());
            assertEquals(5 * row, list.getChildAt(list.getChildCount() - 1).getBottom());
            list.openAt(0, saved, false);
            layout.run();
            assertEquals(0, list.getFirstVisiblePosition());
            assertEquals(0, list.getChildAt(0).getTop());
            list.openAt(TabSheet.TabList.INVALID_POSITION, saved, false);
            layout.run();
            assertEquals(8, list.getFirstVisiblePosition());
            assertEquals(-10, list.getChildAt(0).getTop());
        });
    }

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
