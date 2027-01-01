// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.GradientDrawable;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import io.github.chromix.R;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

public final class BottomBarMenuSheetDeviceTest extends InstrumentationTestCase {
    private Context context(Locale locale, boolean night, float fontScale) {
        Context base = getInstrumentation().getTargetContext();
        Configuration config = new Configuration(base.getResources().getConfiguration());
        config.setLocale(locale);
        config.fontScale = fontScale;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                | (night ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO);
        return base.createConfigurationContext(config);
    }

    private static LinearLayout grid(Context ctx, int widthDp, int count, Consumer<String> openPage) {
        List<View> tiles = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            LinearLayout tile = new LinearLayout(ctx);
            tile.setMinimumHeight(NativeUi.dp(ctx, 72));
            tiles.add(tile);
        }
        int width = NativeUi.dp(ctx, widthDp);
        LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        var pager = BottomBarMenuSheet.buildGrid(ctx, width, tiles, openPage);
        grid.addView(pager, new LinearLayout.LayoutParams(-1, -2));
        grid.addView(BottomBarMenuSheet.buildActions(ctx, new NativeUi(), pager,
                new LinearLayout(ctx), () -> {}, () -> {}), new LinearLayout.LayoutParams(-1, -2));
        grid.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(NativeUi.dp(ctx, 640), View.MeasureSpec.AT_MOST));
        grid.layout(0, 0, width, grid.getMeasuredHeight());
        return grid;
    }

    private static ViewGroup pages(LinearLayout grid) {
        return (ViewGroup) ((HorizontalScrollView) grid.getChildAt(0)).getChildAt(0);
    }

    public void testSinglePageKeepsActionsAndEditorWithoutIndicator() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, false, 1f);
            for (int count : new int[]{0, 9}) {
                List<String> routes = new ArrayList<>();
                LinearLayout grid = grid(ctx, 360, count, routes::add);
                assertEquals(2, grid.getChildCount());
                assertEquals(2, ((ViewGroup) grid.getChildAt(1)).getChildCount());
                assertEquals(grid.getHeight(), grid.getChildAt(0).getHeight() + NativeUi.dp(ctx, 48));
                assertEquals(1, pages(grid).getChildCount());
                ViewGroup page = (ViewGroup) pages(grid).getChildAt(0);
                ViewGroup row = (ViewGroup) page.getChildAt(count / 5);
                View edit = row.getChildAt(count % 5);
                assertEquals(ctx.getString(R.string.bottom_menu_edit_order), edit.getContentDescription());
                String bounds = "count=" + count + " editor=" + edit.getWidth() + "x" + edit.getHeight()
                        + " gridHeight=" + grid.getHeight();
                assertTrue(bounds, edit.getWidth() >= NativeUi.dp(ctx, 48));
                assertTrue(bounds, edit.getHeight() >= NativeUi.dp(ctx, 48));
                assertTrue(edit.performClick());
                assertEquals(List.of("bottom_menu_order"), routes);
                assertEquals(R.string.bottom_menu_order, ChromeSettingsPages.titleResource(routes.get(0), false));
            }
        });
    }

    public void testMenuActionsDismissBeforeExitAndCloseOnlyDismisses() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
                Context ctx = context(locale, locale.equals(Locale.ENGLISH), 1f);
                int width = NativeUi.dp(ctx, locale.equals(Locale.ENGLISH) ? 320 : 360);
                List<String> events = new ArrayList<>();
                var pager = BottomBarMenuSheet.buildGrid(ctx, width, List.of(), route -> {});
                FrameLayout actions = BottomBarMenuSheet.buildActions(ctx, new NativeUi(), pager, new LinearLayout(ctx),
                        () -> events.add("dismiss"), () -> events.add("exit"));
                actions.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                actions.layout(0, 0, width, actions.getMeasuredHeight());
                View exit = actions.getChildAt(0);
                View close = actions.getChildAt(1);
                assertEquals(ctx.getString(R.string.bottom_menu_exit_browser), exit.getContentDescription());
                assertEquals(ctx.getString(R.string.bottom_menu_close), close.getContentDescription());
                assertEquals(width, close.getRight());
                assertEquals(close.getLeft(), exit.getRight());
                for (View button : List.of(exit, close)) {
                    assertTrue(button.getWidth() >= NativeUi.dp(ctx, 48));
                    assertTrue(button.getHeight() >= NativeUi.dp(ctx, 48));
                    assertEquals(button.getContentDescription(), button.getTooltipText());
                    assertNotNull(button.getForeground());
                    assertEquals(NativeUi.dp(ctx, 24), button.getForeground().getIntrinsicWidth());
                    assertEquals(NativeUi.dp(ctx, 24), button.getForeground().getIntrinsicHeight());
                    assertEquals(android.view.Gravity.CENTER, button.getForegroundGravity());
                }
                assertTrue(close.performClick());
                assertEquals(List.of("dismiss"), events);
                events.clear();
                assertTrue(exit.performClick());
                assertEquals(List.of("dismiss", "exit"), events);
            }
        });
    }

    public void testCustomizeIconHasDistinctRoundedBackgroundOnPanel() throws Throwable {
        runTestOnUiThread(() -> {
            for (boolean night : new boolean[]{false, true}) {
                Context ctx = context(Locale.SIMPLIFIED_CHINESE, night, 1f);
                LinearLayout grid = grid(ctx, 360, 0, route -> {});
                ViewGroup page = (ViewGroup) pages(grid).getChildAt(0);
                ViewGroup row = (ViewGroup) page.getChildAt(0);
                ViewGroup tile = (ViewGroup) row.getChildAt(0);
                ViewGroup badge = (ViewGroup) tile.getChildAt(0);
                View icon = badge.getChildAt(0);
                assertEquals(NativeUi.dp(ctx, 44), icon.getWidth());
                assertEquals(icon.getWidth(), icon.getHeight());
                GradientDrawable background = (GradientDrawable) icon.getBackground();
                assertEquals((float) NativeUi.dp(ctx, 16), background.getCornerRadius(), 0f);
                assertTrue("Icon blends into panel, night=" + night,
                        background.getColor().getDefaultColor() != NativeUi.panelSurface(ctx));
            }
        });
    }

    public void testIndicatorTracksScrollAndCentersAcrossFontScales() throws Throwable {
        runTestOnUiThread(() -> {
            for (int width : new int[]{320, 360}) for (float scale : new float[]{1f, 1.4f}) {
                Context ctx = context(Locale.ENGLISH, true, scale);
                int capacity = scale == 1f && width >= 340 ? 10 : 8;
                LinearLayout grid = grid(ctx, width, capacity, route -> {});
                assertEquals(2, pages(grid).getChildCount());
                assertEquals(2, grid.getChildCount());
                ViewGroup actions = (ViewGroup) grid.getChildAt(1);
                assertEquals(3, actions.getChildCount());
                assertEquals(NativeUi.dp(ctx, 48), actions.getHeight());
                View indicator = actions.getChildAt(0);
                assertEquals(actions.getHeight(), indicator.getHeight());
                for (int i = 0; i < 3; i++) {
                    View control = actions.getChildAt(i);
                    assertEquals(grid.getWidth() * (5 + 2 * i) / 10,
                            (control.getLeft() + control.getRight()) / 2, 1);
                    assertEquals(indicator.getTop(), control.getTop());
                }
                assertEquals(grid.getWidth(), indicator.getLeft() + indicator.getRight(), 1);
                assertEquals(ctx.getString(R.string.bottom_menu_page_indicator, 1, 2),
                        indicator.getContentDescription());
                View pager = grid.getChildAt(0);
                int first = capsuleCenter(ctx, indicator);
                pager.scrollTo(pager.getWidth() / 2, 0);
                int middle = capsuleCenter(ctx, indicator);
                pager.scrollTo(pager.getWidth(), 0);
                int last = capsuleCenter(ctx, indicator);
                assertTrue(first < middle && middle < last);
                assertEquals(indicator.getWidth() / 2, middle, 1);
                assertEquals(ctx.getString(R.string.bottom_menu_page_indicator, 2, 2),
                        indicator.getContentDescription());
                pager.scrollTo(0, 0);
                assertEquals(first, capsuleCenter(ctx, indicator));
            }
        });
    }

    public void testFourColumnGridUsesMeasuredToolbarSlotsAndHeight() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, true, 1.4f);
            LinearLayout bar = new LinearLayout(ctx);
            int width = NativeUi.dp(ctx, 360);
            int height = NativeUi.dp(ctx, 56);
            bar.setPadding(NativeUi.dp(ctx, 12), 0, NativeUi.dp(ctx, 4), 0);
            List<View> items = new ArrayList<>();
            for (int i = 0; i < 5; i++) {
                bar.addView(new View(ctx), new LinearLayout.LayoutParams(0, -1, i == 3 ? 1.2f : 1f));
            }
            for (int i = 0; i < 8; i++) items.add(new View(ctx));
            int exactWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
            bar.measure(exactWidth, View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            bar.layout(0, 0, width, height);
            var pager = BottomBarMenuSheet.buildGrid(ctx, width, items, route -> {});
            FrameLayout actions = BottomBarMenuSheet.buildActions(ctx, new NativeUi(), pager, bar, () -> {}, () -> {});
            actions.measure(exactWidth, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            actions.layout(0, 0, width, actions.getMeasuredHeight());
            assertEquals(3, actions.getChildCount());
            assertEquals(height, actions.getHeight());
            for (int i = 0; i < 3; i++) {
                View slot = bar.getChildAt(i + 2);
                View control = actions.getChildAt(i);
                assertEquals(slot.getLeft(), control.getLeft());
                assertEquals(slot.getRight(), control.getRight());
                assertEquals(slot.getHeight(), control.getHeight());
            }
        });
    }

    private static int capsuleCenter(Context ctx, View indicator) {
        Bitmap image = Bitmap.createBitmap(indicator.getWidth(), indicator.getHeight(), Bitmap.Config.ARGB_8888);
        indicator.draw(new Canvas(image));
        int start = image.getWidth(), end = -1;
        int accent = NativeUi.accent(ctx);
        for (int x = 0; x < image.getWidth(); x++) {
            if (image.getPixel(x, image.getHeight() / 2) == accent) {
                start = Math.min(start, x);
                end = x;
            }
        }
        image.recycle();
        assertEquals(NativeUi.dp(ctx, 12), end - start + 1, 2);
        return (start + end + 1) / 2;
    }
}
