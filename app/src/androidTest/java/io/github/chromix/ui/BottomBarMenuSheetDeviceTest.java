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
import android.widget.TextView;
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

    public void testTabActionsAlignWithFirstMiddleAndLastToolbarButtons() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.ENGLISH, true, 1.3f);
            LinearLayout bar = new LinearLayout(ctx);
            int width = NativeUi.dp(ctx, 320);
            int height = NativeUi.dp(ctx, 56);
            int exactWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
            int exactHeight = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY);
            var actions = BottomBarMenuSheet.tabActions(ctx, bar);
            for (int i = 0; i < 3; i++) actions.addView(new View(ctx));
            for (boolean measured : new boolean[]{false, true}) {
                if (measured) {
                    bar.setPadding(NativeUi.dp(ctx, 8), 0, NativeUi.dp(ctx, 8), 0);
                    for (int i = 0; i < 5; i++) bar.addView(new View(ctx), new LinearLayout.LayoutParams(0, -1, 1));
                    bar.measure(exactWidth, exactHeight);
                    bar.layout(0, 0, width, height);
                    actions.requestLayout();
                }
                actions.measure(exactWidth, exactHeight);
                actions.layout(0, 0, width, height);
                for (int i = 0; i < 3; i++) {
                    View button = actions.getChildAt(i);
                    assertEquals(measured ? bar.getChildAt(i * 2).getLeft() : width * (i * 2) / 5, button.getLeft());
                    assertEquals(measured ? bar.getChildAt(i * 2).getRight() : width * (i * 2 + 1) / 5, button.getRight());
                    assertTrue(button.getWidth() >= NativeUi.dp(ctx, 48));
                    assertEquals(height, button.getHeight());
                }
            }
        });
    }

    public void testBottomAddressBarUsesVisibleRowAndEqualActionWidths() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, false, 1f);
            FrameLayout root = new FrameLayout(ctx);
            View button = new View(ctx);
            View address = new View(ctx);
            root.addView(button);
            root.addView(address);
            root.layout(0, 0, 800, 1200);
            button.layout(700, 0, 800, 100);
            address.layout(0, 10, 700, 90);
            assertFalse(BottomAddressBarHooks.atBottom(button, address));
            button.layout(700, 1050, 800, 1150);
            assertFalse(BottomAddressBarHooks.atBottom(button, address));
            address.layout(0, 1060, 700, 1140);
            assertTrue(BottomAddressBarHooks.atBottom(button, address));
            assertFalse(BottomAddressBarHooks.atBottom(button, null));
            address.layout(0, 1200, 700, 1300);
            assertFalse(BottomAddressBarHooks.atBottom(button, address));

            var actions = BottomBarMenuSheet.tabActions(ctx, null);
            for (int i = 0; i < 3; i++) actions.addView(new View(ctx));
            int height = NativeUi.dp(ctx, 56);
            actions.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            actions.layout(0, 0, 800, height);
            for (int i = 0; i < 3; i++) {
                assertEquals(i * 320, actions.getChildAt(i).getLeft());
                assertEquals(160, actions.getChildAt(i).getWidth());
                assertEquals(height, actions.getChildAt(i).getHeight());
            }
        });
    }

    public void testNewTabEngineVisibilityRecoversAfterBlur() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, false, 1f);
            FrameLayout slot = new FrameLayout(ctx);
            android.widget.ImageView image = new android.widget.ImageView(ctx);
            slot.addView(image);
            int[] clicks = {0};
            slot.setOnClickListener(v -> clicks[0]++);
            for (int i = 0; i < 2; i++) {
                slot.setVisibility(View.GONE);
                slot.setAlpha(0f);
                image.setVisibility(View.GONE);
                image.setAlpha(0f);
                NewTabEngineIcon.restoreVisibility(slot, image);
                assertEquals(View.VISIBLE, slot.getVisibility());
                assertEquals(View.VISIBLE, image.getVisibility());
                assertEquals(1f, slot.getAlpha(), 0f);
                assertEquals(1f, image.getAlpha(), 0f);
                assertTrue(slot.performClick());
            }
            assertEquals(2, clicks[0]);
        });
    }

    public void testTabletPickerPreservesNativeLayoutAndReleasesTemporaryIcon() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, true, 1f);
            FrameLayout bar = new FrameLayout(ctx);
            FrameLayout slot = new FrameLayout(ctx);
            bar.addView(slot);
            android.widget.ImageView image = new android.widget.ImageView(ctx);
            slot.addView(image);
            TextView field = new TextView(ctx);
            NewTabEngineIcon binding = new NewTabEngineIcon(null, null, field, slot, slot, image,
                    true, () -> true, ignored -> {});
            bar.setTranslationX(12f);
            slot.setAlpha(.75f);
            binding.attach();
            binding.onPreDraw();
            assertEquals(12f, bar.getTranslationX(), 0f);
            assertEquals(.75f, slot.getAlpha(), 0f);
            binding.draw(new GradientDrawable());
            binding.onPreDraw();
            assertEquals(0f, image.getAlpha(), 0f);
            assertEquals(.75f, slot.getAlpha(), 0f);
            binding.load();
            assertEquals(1f, image.getAlpha(), 0f);
            field.setText("example");
            binding.onPreDraw();
            assertFalse(binding.attached());
        });
    }

    public void testNewTabGlyphSurvivesNativeDrawableClearAndReleasesOnDetach() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.ENGLISH, true, 1f);
            FrameLayout slot = new FrameLayout(ctx);
            FrameLayout locationBar = new FrameLayout(ctx);
            locationBar.addView(slot);
            locationBar.layout(156, 0, 968, 182);
            FrameLayout container = new FrameLayout(ctx);
            android.widget.ImageView image = new android.widget.ImageView(ctx);
            TextView field = new TextView(ctx);
            container.addView(image);
            slot.addView(container);
            slot.layout(0, 0, 120, 120);
            container.layout(0, 0, 120, 120);
            image.layout(10, 10, 110, 110);
            NewTabEngineIcon binding = new NewTabEngineIcon(null, null, field, slot, container, image,
                    false, () -> true, ignored -> {});
            binding.attach();
            GradientDrawable glyph = new GradientDrawable();
            binding.draw(glyph);
            for (int i = 0; i < 2; i++) {
                locationBar.setTranslationX(i == 0 ? -149f : 149f);
                image.setImageDrawable(null);
                image.setAlpha(1f);
                slot.setAlpha(0f);
                slot.setVisibility(View.GONE);
                binding.onPreDraw();
                assertEquals(156f, locationBar.getX(), 0f);
                assertFalse(glyph.getBounds().isEmpty());
                assertEquals(60, glyph.getBounds().centerX());
                assertEquals(1f, slot.getAlpha(), 0f);
                assertEquals(View.VISIBLE, slot.getVisibility());
                assertEquals(0f, image.getAlpha(), 0f);
                assertFalse(field.hasFocus());
            }
            binding.detach();
            assertEquals(1f, image.getAlpha(), 0f);
            assertFalse(binding.attached());
        });
    }

    public void testSearchHintKeepsUserTextAndNativeSiteSearch() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                Context ctx = context(locale, locale == Locale.ENGLISH, 1.5f);
                var field = new android.widget.EditText(ctx);
                var hint = new ChromeSearchEngineHooks.SearchHint();
                field.setHint("Chrome");
                hint.apply(field, null);
                hint.apply(field, null);
                String expected = locale == Locale.ENGLISH ? "Search or enter URL" : "搜索或输入网址";
                assertEquals(expected, field.getHint().toString());
                String named = locale == Locale.ENGLISH ? "Search Example" : "在 Example 中搜索";
                var site = new ChromeSearchEngineHooks.SiteSearchInfo("ex", "Example", 0);
                hint.apply(field, site);
                assertEquals(named, field.getHint().toString());
                hint.apply(field, null);
                assertEquals(expected, field.getHint().toString());
                hint.restore(field);
                assertEquals("Chrome", field.getHint().toString());
                field.setText("query");
                field.setSelection(2);
                hint.apply(field, null);
                assertEquals("Chrome", field.getHint().toString());
                assertEquals("query", field.getText().toString());
                assertEquals(2, field.getSelectionStart());
                field.setText("");
                hint.apply(field, null);
                field.setHint("Site search");
                hint.restore(field);
                assertEquals("Site search", field.getHint().toString());
                hint.apply(field, new ChromeSearchEngineHooks.SiteSearchInfo("@tabs", "Tabs", 1));
                assertEquals("Site search", field.getHint().toString());
                field.setHint(named + (locale == Locale.ENGLISH ? " or type URL" : "或输入网址"));
                ChromeSearchEngineHooks.shortenNamedHint(field);
                assertEquals(named, field.getHint().toString());
                field.setHint(expected);
                ChromeSearchEngineHooks.shortenNamedHint(field);
                assertEquals(expected, field.getHint().toString());
            }
        });
    }

    public void testNewTabAddressBarRestoresHintAndClearsBlurOffset() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                Context ctx = context(locale, locale == Locale.ENGLISH, 1f);
                TextView url = new TextView(ctx);
                url.setFocusableInTouchMode(true);
                url.setHint("original");
                String hint = ctx.getString(R.string.omnibox_search_hint);
                NewTabAddressBar state = new NewTabAddressBar(url, hint);
                state.update();
                state.update();
                assertEquals(hint, url.getHint().toString());
                assertTrue(url.requestFocus());
                url.setTranslationX(25f);
                state.update();
                assertEquals("original", url.getHint().toString());
                assertEquals(25f, url.getTranslationX(), 0f);
                url.clearFocus();
                url.scrollTo(73, 0);
                state.update();
                assertEquals(0f, url.getTranslationX(), 0f);
                assertEquals(0, url.getScrollX());
                assertEquals(hint, url.getHint().toString());
                url.setText("query");
                url.setTranslationX(-10f);
                state.update();
                assertEquals("query", url.getText().toString());
                assertEquals("original", url.getHint().toString());
                assertEquals(-10f, url.getTranslationX(), 0f);
                url.setText("");
                state.update();
                state.restore();
                assertEquals("original", url.getHint().toString());
                state.update();
                url.setHint("updated");
                state.update();
                state.restore();
                assertEquals("updated", url.getHint().toString());
            }
        });
    }

    public void testSeparateBottomSettingsAndSharedMenuEditor() {
        assertEquals(R.string.bottom_toolbar, ChromeSettingsPages.titleResource("bottom_toolbar_settings", false));
        assertEquals(R.string.bottom_address, ChromeSettingsPages.titleResource("bottom_address_settings", false));
        assertEquals(R.string.bottom_menu_order,
                ChromeSettingsPages.titleResource(BottomBarSettingsPage.MENU_ORDER_ROUTE, false));
        for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
            Context ctx = context(locale, false, 1f);
            assertFalse(ctx.getString(R.string.bottom_toolbar).equals(ctx.getString(R.string.bottom_address)));
            assertFalse(ctx.getString(R.string.bottom_menu_shared_summary).isEmpty());
        }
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
