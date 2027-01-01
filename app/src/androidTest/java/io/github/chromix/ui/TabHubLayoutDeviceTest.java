// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.test.InstrumentationTestCase;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

public final class TabHubLayoutDeviceTest extends InstrumentationTestCase {
    private static final class Hub {
        final FrameLayout main, header, row;
        final LinearLayout toolbar, start;
        final View panes, search, backdrop, tabs, add, menu;
        final TabHubLayout.Placement placement;
        int clicks;

        Hub(Context context) {
            main = new FrameLayout(context);
            header = new FrameLayout(context);
            toolbar = new LinearLayout(context);
            toolbar.setOrientation(LinearLayout.VERTICAL);
            panes = new LinearLayout(context);
            FrameLayout.LayoutParams content = new FrameLayout.LayoutParams(-1, -1);
            content.topMargin = 56;
            content.bottomMargin = 8;
            main.addView(panes, content);
            main.addView(header, new FrameLayout.LayoutParams(-1, -2));
            backdrop = new View(context);
            FrameLayout.LayoutParams bg = new FrameLayout.LayoutParams(-1, 56);
            bg.topMargin = 56;
            header.addView(backdrop, bg);
            header.addView(toolbar, new FrameLayout.LayoutParams(-1, -2));
            row = new FrameLayout(context);
            toolbar.addView(row, new LinearLayout.LayoutParams(-1, 56));
            search = new View(context);
            toolbar.addView(search, new LinearLayout.LayoutParams(-1, 56));
            start = new LinearLayout(context);
            start.addView(new View(context), new LinearLayout.LayoutParams(16, 56));
            add = new View(context);
            add.setOnClickListener(v -> clicks++);
            start.addView(add, new LinearLayout.LayoutParams(40, 56));
            row.addView(start, new FrameLayout.LayoutParams(-2, 56, Gravity.START));
            tabs = new View(context);
            row.addView(tabs, new FrameLayout.LayoutParams(92, 48, Gravity.CENTER));
            menu = new View(context);
            row.addView(menu, new FrameLayout.LayoutParams(48, 56, Gravity.END));
            layout(400);
            placement = new TabHubLayout.Placement(toolbar, main, panes, backdrop, row, tabs, start, add);
        }

        void layout(int width) {
            main.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY));
            main.layout(0, 0, width, 800);
        }

        void checkPositions(int width) {
            assertEquals(width / 2f, start.getX() + add.getX() + add.getWidth() / 2f, .01f);
            assertTrue(tabs.getX() + tabs.getWidth() <= start.getX() + add.getX());
            assertEquals(width, menu.getRight());
            assertEquals(800, row.getBottom());
            assertEquals(0, search.getTop());
            assertEquals(row.getTop() - 8, panes.getBottom());
        }
    }

    public void testReuseNativeViewsAndRestoreInsets() throws Throwable {
        runTestOnUiThread(() -> {
            Hub hub = new Hub(getInstrumentation().getTargetContext());
            hub.placement.move();
            hub.layout(400);
            hub.checkPositions(400);
            assertSame(hub.toolbar, hub.search.getParent());
            assertSame(hub.row, hub.menu.getParent());
            assertEquals(0, hub.backdrop.getTop());
            assertEquals(0, hub.panes.getTop());
            assertTrue(hub.add.performClick());
            assertEquals(1, hub.clicks);
            hub.placement.restore();
            hub.layout(400);
            assertSame(hub.row, hub.toolbar.getChildAt(0));
            assertEquals(56, hub.search.getTop());
            assertEquals(56, hub.backdrop.getTop());
            assertEquals(56, hub.panes.getTop());
            assertEquals(792, hub.panes.getBottom());
            assertEquals(0f, hub.start.getTranslationX(), .01f);
            assertEquals(0f, hub.tabs.getTranslationX(), .01f);
        });
    }

    public void testSwitcherGrowthAndNarrowWindowFallback() throws Throwable {
        runTestOnUiThread(() -> {
            Hub hub = new Hub(getInstrumentation().getTargetContext());
            hub.placement.move();
            hub.layout(400);
            hub.tabs.setLayoutParams(new FrameLayout.LayoutParams(138, 48, Gravity.CENTER));
            hub.layout(320);
            hub.checkPositions(320);
            hub.layout(288);
            assertEquals(0f, hub.start.getTranslationX(), .01f);
            assertEquals(0f, hub.tabs.getTranslationX(), .01f);
            assertEquals(800, hub.row.getBottom());
            hub.layout(410);
            hub.checkPositions(410);
        });
    }

    public void testNativeTransitionReversesAndRestoresOnDetach() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = getInstrumentation().getTargetContext();
            Hub hub = new Hub(ctx);
            hub.toolbar.setBackgroundColor(0xff35363a);
            hub.placement.move();
            hub.layout(400);
            FrameLayout container = new FrameLayout(ctx);
            container.addView(hub.main);
            container.addView(new ImageView(ctx));
            View placeholder = new View(ctx);
            placeholder.setPivotY(56);
            placeholder.setBackgroundColor(0xff202124);
            container.addView(placeholder, new FrameLayout.LayoutParams(-1, 56, Gravity.BOTTOM));
            View bar = new View(ctx);
            bar.layout(0, 0, 400, 56);
            bar.setTranslationY(2f);
            hub.placement.bindTransition(container, bar);
            assertNotNull(hub.row.getBackground());
            for (float fraction : new float[]{1f, .75f, .5f, 0f, .25f, 1f}) {
                placeholder.setScaleY(fraction);
                hub.placement.updateTransition();
                assertEquals(0f, placeholder.getAlpha(), .001f);
                assertEquals(56 * fraction, hub.row.getTranslationY(), .001f);
                assertEquals(hub.row.getTranslationY() - 56, bar.getTranslationY() - 2f, .001f);
            }
            container.removeView(placeholder);
            hub.placement.updateTransition();
            assertEquals(1f, placeholder.getAlpha(), .001f);
            assertEquals(2f, bar.getTranslationY(), .001f);
            assertEquals(0f, hub.row.getTranslationY(), .001f);
            container.addView(placeholder);
            placeholder.setScaleY(.4f);
            hub.placement.updateTransition();
            hub.placement.restore();
            assertEquals(1f, placeholder.getAlpha(), .001f);
            assertEquals(2f, bar.getTranslationY(), .001f);
            assertEquals(0f, hub.row.getTranslationY(), .001f);
            assertNull(hub.row.getBackground());
        });
    }

    public void testNewTabFollowsToolbarAlphaAndSkipsUnrelatedViews() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = getInstrumentation().getTargetContext();
            Hub hub = new Hub(ctx);
            hub.placement.move();
            hub.layout(400);
            FrameLayout container = new FrameLayout(ctx);
            container.addView(hub.main);
            container.addView(new ImageView(ctx));
            View bar = new View(ctx);
            bar.layout(0, 0, 400, 56);
            hub.placement.bindTransition(container, bar);
            hub.toolbar.setAlpha(.25f);
            hub.placement.updateTransition();
            assertEquals(42f, hub.row.getTranslationY(), .001f);
            assertEquals(-14f, bar.getTranslationY(), .001f);
            View other = new View(ctx);
            other.setClickable(true);
            other.setPivotY(56);
            other.setBackgroundColor(0xff454545);
            container.addView(other, new FrameLayout.LayoutParams(-1, 56, Gravity.BOTTOM));
            hub.placement.updateTransition();
            assertEquals(1f, other.getAlpha(), .001f);
            assertEquals(0f, bar.getTranslationY(), .001f);
            assertEquals(0f, hub.row.getTranslationY(), .001f);
            assertFalse(TabHubLayout.Placement.matchesPlaceholder(other, 56));
            other.setClickable(false);
            assertFalse(TabHubLayout.Placement.matchesPlaceholder(other, 48));
            hub.placement.restore();
        });
    }
}
