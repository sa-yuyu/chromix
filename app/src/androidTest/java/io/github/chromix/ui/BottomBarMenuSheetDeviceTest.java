// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.test.InstrumentationTestCase;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.script.BottomToolbarConfig;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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

    public void testPrivateMenuKeepsHostWindowWhenForcingDarkTheme() throws Throwable {
        runTestOnUiThread(() -> {
            for (boolean dark : new boolean[]{false, true}) {
                Context host = new android.view.ContextThemeWrapper(
                        context(Locale.SIMPLIFIED_CHINESE, dark, 1.3f), dark
                        ? android.R.style.Theme_Material_NoActionBar
                        : android.R.style.Theme_Material_Light_NoActionBar);
                Context menu = NativeUi.darkSettingsContext(host);
                assertTrue(NativeUi.dark(menu));
                assertEquals(Configuration.UI_MODE_NIGHT_YES,
                        menu.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK);
                assertSame("A private dialog must use its host window manager",
                        host.getSystemService(Context.WINDOW_SERVICE),
                        new android.app.Dialog(menu).getContext().getSystemService(Context.WINDOW_SERVICE));
                assertEquals(dark, NativeUi.dark(host));
                assertEquals(ModuleStrings.locale(host), ModuleStrings.locale(menu));

                Context incognito = NativeUi.incognitoSettingsContext(host);
                assertTrue(NativeUi.dark(incognito));
                assertEquals(UiPalette.INCOGNITO_SURFACE, NativeUi.panelSurface(incognito));
                assertEquals(UiPalette.INCOGNITO_SURFACE_CONTAINER, NativeUi.surfaceContainer(incognito));
                assertEquals(UiPalette.INCOGNITO_SURFACE_CONTAINER_LOW, NativeUi.surfaceContainerLow(incognito));
                assertEquals(UiPalette.INCOGNITO_SURFACE_CONTAINER_HIGH, NativeUi.surface(incognito));
                assertEquals(UiPalette.INCOGNITO_SURFACE_CONTAINER_HIGHEST, NativeUi.surfaceHighest(incognito));
                assertEquals(UiPalette.INCOGNITO_PRIMARY, NativeUi.accent(incognito));
                assertSame("An incognito dialog must use its host window manager",
                        host.getSystemService(Context.WINDOW_SERVICE),
                        new android.app.Dialog(incognito).getContext().getSystemService(Context.WINDOW_SERVICE));
                assertEquals(ModuleStrings.locale(host), ModuleStrings.locale(incognito));

                Context opposite = NativeUi.themedSettingsContext(host, !dark);
                assertEquals(!dark, NativeUi.dark(opposite));
                assertSame(host.getSystemService(Context.WINDOW_SERVICE),
                        new android.app.Dialog(opposite).getContext().getSystemService(Context.WINDOW_SERVICE));
                assertEquals(ModuleStrings.locale(host), ModuleStrings.locale(opposite));
            }
        });
    }

    public void testTabActionLabelsAndTargets() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
                for (boolean dark : new boolean[]{false, true}) {
                    Context base = new android.view.ContextThemeWrapper(context(locale, dark, 1.3f),
                            dark ? android.R.style.Theme_Material_NoActionBar
                                    : android.R.style.Theme_Material_Light_NoActionBar);
                    Context ctx = NativeUi.settingsContext(base);
                    for (var mode : TabSheetPosition.Mode.values()) {
                        checkAddSlot(ctx, locale, mode, false);
                    }
                    checkAddSlot(ctx, locale, TabSheetPosition.Mode.REGULAR, true);
                    var locked = TabSheet.addSlot(ctx, TabSheetPosition.Mode.PRIVATE, false, v -> {}, false);
                    assertFalse(locked.getChildAt(0).isEnabled());
                    assertEquals(1f, locked.getChildAt(0).getAlpha(), 0f);
                }
            }
        });
    }

    private static void checkAddSlot(Context ctx, Locale locale, TabSheetPosition.Mode mode, boolean grouped) {
        String label = ctx.getString(grouped ? R.string.tabs_new_in_group : R.string.tabs_new_short);
        var slot = TabSheet.addSlot(ctx, mode, grouped, v -> {}, true);
        int w = NativeUi.dp(ctx, 208), h = NativeUi.dp(ctx, 48);
        slot.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
        slot.layout(0, 0, slot.getMeasuredWidth(), h);
        var button = (LinearLayout) slot.getChildAt(0);
        var text = (TextView) button.getChildAt(1);
        assertEquals(label, button.getContentDescription());
        assertEquals(label, text.getText().toString());
        assertTrue(button.getWidth() >= NativeUi.dp(ctx, 48));
        assertEquals(NativeUi.dp(ctx, 48), button.getHeight());
        assertTrue(button.isClickable());
        assertTrue(button.isFocusable());
        var ripple = (android.graphics.drawable.RippleDrawable) button.getBackground();
        int fill = ((GradientDrawable) ripple.getDrawable(0)).getColor().getDefaultColor();
        if (mode == TabSheetPosition.Mode.PRIVATE) {
            float bg = android.graphics.Color.luminance(fill);
            float fg = android.graphics.Color.luminance(text.getCurrentTextColor());
            assertTrue(bg < .18f);
            assertTrue((fg + .05f) / (bg + .05f) >= 4.5f);
        } else {
            assertEquals(NativeUi.accent(ctx), fill);
            assertEquals(NativeUi.onAccent(ctx), text.getCurrentTextColor());
        }
    }

    public void testTabActionsAlignWithFirstMiddleAndLastToolbarButtons() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.ENGLISH, true, 1.3f);
            LinearLayout bar = new LinearLayout(ctx);
            int width = NativeUi.dp(ctx, 320);
            int height = NativeUi.dp(ctx, 56);
            int exactWidth = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
            int exactHeight = View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY);
            var actions = new TabSheetActions(ctx, bar);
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
                for (int i : new int[]{0, 2}) {
                    View button = actions.getChildAt(i);
                    assertEquals(measured ? bar.getChildAt(i * 2).getLeft() : width * (i * 2) / 5, button.getLeft());
                    assertEquals(measured ? bar.getChildAt(i * 2).getRight() : width * (i * 2 + 1) / 5, button.getRight());
                    assertTrue(button.getWidth() >= NativeUi.dp(ctx, 48));
                    assertEquals(height, button.getHeight());
                }
                assertNewTabSpan(actions);
            }
        });
    }

    private static void assertNewTabSpan(FrameLayout actions) {
        View first = actions.getChildAt(0);
        View add = actions.getChildAt(1);
        View last = actions.getChildAt(2);
        int a = first.getLeft() + first.getWidth() / 2;
        int b = last.getLeft() + last.getWidth() / 2;
        int size = NativeUi.dp(actions.getContext(), 48);
        assertEquals(Math.min(a, b) - size / 2 + size, add.getLeft());
        assertEquals(Math.max(a, b) - size / 2, add.getRight());
        assertEquals(actions.getWidth() / 2, add.getLeft() + add.getWidth() / 2, 1);
        assertTrue(add.getWidth() > size);
    }

    public void testBottomAddressBarUsesVisibleRowAndWideNewTabAction() throws Throwable {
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

            var actions = new TabSheetActions(ctx, null);
            for (int i = 0; i < 3; i++) actions.addView(new View(ctx));
            int height = NativeUi.dp(ctx, 56);
            int width = NativeUi.dp(ctx, 360);
            for (int direction : new int[]{View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL}) {
                actions.setLayoutDirection(direction);
                actions.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                actions.layout(0, 0, width, height);
                assertNewTabSpan(actions);
                for (int i : new int[]{0, 2}) {
                    int column = direction == View.LAYOUT_DIRECTION_RTL ? 4 - i * 2 : i * 2;
                    assertEquals(width * column / 5, actions.getChildAt(i).getLeft());
                    assertEquals(width * (column + 1) / 5, actions.getChildAt(i).getRight());
                    assertEquals(height, actions.getChildAt(i).getHeight());
                }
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

    private static final class MenuActions implements BottomMenuContent.Actions {
        int starts, stops, edits, exits, dismisses;
        String selected;
        Runnable copy;
        BottomMenuContent.LiveBadge adblock, scripts;
        public Runnable copySiteUrl() { return copy; }
        public BottomMenuContent.LiveBadge adblockBadge() { return adblock; }
        public BottomMenuContent.LiveBadge scriptsBadge() { return scripts; }
        LinearLayout expanded;
        NativeScriptUi.PanelHost lastHost;
        boolean current = true;
        public boolean current() { return current; }
        public void dismiss() { dismisses++; }
        public void select(BottomBarMenuModel.MenuEntry item) { selected = item.stableKey(); }
        public void edit() { edits++; }
        public void exit() { exits++; }
        public NativeScriptUi.PanelSession panel(boolean scripts, LinearLayout container,
                NativeScriptUi.PanelHost host) {
            assertTrue(host.inMenu() && host.embedded());
            lastHost = host;
            expanded = container;
            for (int i = 0; i < (scripts ? 24 : 2); i++) {
                TextView row = new TextView(container.getContext());
                row.setText(Integer.toString(i));
                row.setMinimumHeight(NativeUi.dp(container.getContext(), 60));
                container.addView(row);
            }
            return new NativeScriptUi.PanelSession(() -> starts++, () -> stops++);
        }
    }

    private static BottomBarMenuModel.MenuEntry item(String key) {
        return new BottomBarMenuModel.MenuEntry(1, key, key, null, true, false, false, false, false, null);
    }

    private static View find(View root, String prefix) {
        if (root.getContentDescription() != null && root.getContentDescription().toString().startsWith(prefix)) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View child = find(group.getChildAt(i), prefix);
            if (child != null) return child;
        }
        return null;
    }

    private static void layout(View root) {
        int width = NativeUi.dp(root.getContext(), 320);
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(NativeUi.dp(root.getContext(), 640), View.MeasureSpec.AT_MOST));
        root.layout(0, 0, width, root.getMeasuredHeight());
    }

    private static int fill(View view) {
        return ((GradientDrawable) view.getBackground()).getColor().getDefaultColor();
    }

    public void testSiteHeaderCopiesOnlyWhenControlsAreExplicitlyHidden() throws Throwable {
        runTestOnUiThread(() -> {
            String url = "https://example.org/path?q=one%20two#part";
            var show = io.github.chromix.script.BottomToolbarConfig.defaults();
            var hide = new io.github.chromix.script.BottomToolbarConfig(List.of(), java.util.Set.of("info_menu_id"));
            assertFalse(BottomBarMenuSheet.canCopySiteUrl(show, url));
            assertTrue(BottomBarMenuSheet.canCopySiteUrl(hide, url));
            assertTrue(BottomBarMenuSheet.canCopySiteUrl(hide, "http://example.org/"));
            for (String invalid : new String[]{null, "", "chrome://newtab/", "about:blank", "https:///"}) {
                assertFalse(BottomBarMenuSheet.canCopySiteUrl(hide, invalid));
            }
            for (boolean secret : new boolean[]{false, true}) {
                Context ctx = context(secret ? Locale.ENGLISH : Locale.SIMPLIFIED_CHINESE, secret, 1f);
                var clip = NativeUi.textClip("URL", url, secret);
                assertEquals(url, clip.getItemAt(0).getText());
                var extras = clip.getDescription().getExtras();
                assertEquals(secret, extras != null && extras.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE));
                var page = new io.github.chromix.host.BrowserTabs.Page("Example", "example.org", null);
                var actions = new MenuActions();
                var missing = new BottomMenuContent(ctx, List.of(), page, actions);
                assertNull(find(missing.scroll, "Example"));
                int[] copies = {0};
                actions.copy = () -> copies[0]++;
                var info = new BottomMenuContent(ctx, List.of(item("info_menu_id")), page, actions);
                assertTrue(find(info.scroll, "Example").performClick());
                assertEquals("info_menu_id", actions.selected);
                assertEquals(0, copies[0]);
                var menu = new BottomMenuContent(ctx, List.of(item("share_menu_id")), page, actions);
                View site = find(menu.scroll, "Example");
                assertTrue(site.getContentDescription().toString().contains(ctx.getString(R.string.copy_url)));
                assertTrue(site.performClick());
                assertEquals(1, copies[0]);
                assertEquals(0, actions.dismisses);
                assertTrue(site.performClick());
                assertEquals(0, actions.dismisses);
                assertEquals(secret ? "URL copied" : "已复制网址", ModuleStrings.string(ctx, R.string.menu_url_copied));
                assertEquals(2, copies[0]);
                assertTrue(find(menu.scroll, "share_menu_id").performClick());
                assertEquals("share_menu_id", actions.selected);
                actions.current = false;
                assertTrue(site.performClick());
                assertEquals(2, copies[0]);
                assertEquals(1, actions.dismisses);
                var ntp = new io.github.chromix.host.BrowserTabs.Page("打开新的标签页", "newtab", null);
                Context ntpCtx = secret ? NativeUi.incognitoSettingsContext(ctx) : ctx;
                var ntpMenu = new BottomMenuContent(ntpCtx, List.of(), ntp, actions);
                String expectedNtp = ntpCtx.getString(secret ? R.string.tabs_new_private : R.string.tabs_new);
                var ntpLabels = new ArrayList<View>();
                ntpMenu.scroll.findViewsWithText(ntpLabels, expectedNtp, View.FIND_VIEWS_WITH_TEXT);
                assertFalse(ntpLabels.isEmpty());
                var rawLabels = new ArrayList<View>();
                ntpMenu.scroll.findViewsWithText(rawLabels, "打开新的标签页", View.FIND_VIEWS_WITH_TEXT);
                assertTrue(rawLabels.isEmpty());
            }
        });
    }

    public void testDownloadsAndDownloadPageKeepDistinctNamesAndActions() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
                boolean zh = locale.equals(Locale.SIMPLIFIED_CHINESE);
                Context ctx = context(locale, !zh, 1.3f);
                var entries = new ArrayList<BottomBarMenuModel.MenuEntry>();
                for (String key : io.github.chromix.script.BottomToolbarConfig.DEFAULT_MENU_ORDER) {
                    entries.add(item(key));
                }
                MenuActions actions = new MenuActions();
                var menu = new BottomMenuContent(ctx, entries, null, actions);
                layout(menu.scroll);
                for (String key : List.of("downloads_menu_id", "offline_page_id")) {
                    String expected = key.equals("downloads_menu_id")
                            ? (zh ? "下载" : "Downloads") : (zh ? "离线网页" : "Offline page");
                    assertEquals(expected, BottomBarSettingsPage.menuLabel(ctx, key, "Chrome"));
                    View button = find(menu.scroll, expected);
                    assertNotNull(expected, button);
                    assertEquals(expected, button.getContentDescription().toString());
                    var labels = new ArrayList<View>();
                    button.findViewsWithText(labels, expected, View.FIND_VIEWS_WITH_TEXT);
                    assertEquals(expected, 1, labels.size());
                    assertEquals(expected, ((TextView) labels.get(0)).getText().toString());
                    assertTrue(button.performClick());
                    assertEquals(key, actions.selected);
                }
            }
        });
    }

    public void testInlineExpansionUsesOneScrollAndReleasesPreviousPanel() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                Context ctx = context(locale, locale == Locale.ENGLISH, 1.4f);
                MenuActions actions = new MenuActions();
                var entries = new ArrayList<BottomBarMenuModel.MenuEntry>();
                for (String key : List.of("all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id",
                        "find_in_page_id", BottomToolbarConfig.SYNTHETIC_USERSCRIPTS, BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                        "request_desktop_site_id", "translate_id", "reader_mode_menu_id", "universal_install",
                        "offline_page_id", "recent_tabs_menu_id")) entries.add(item(key));
                entries.add(item("info_menu_id"));
                entries.add(item("other"));
                entries.add(item("quick_delete_menu_id"));
                entries.add(item("second"));
                entries.add(item("third"));
                entries.add(item("last"));
                actions.adblock = new BottomMenuContent.LiveBadge("14", "Blocked here", false);
                actions.scripts = new BottomMenuContent.LiveBadge("3", "Running", false);
                var menu = new BottomMenuContent(ctx, entries, null, actions);
                var scroll = menu.scroll;
                layout(scroll);
                View scripts = find(scroll, "chromix_userscripts");
                View ads = find(scroll, "chromix_adblock");
                assertSame(scripts.getParent(), ads.getParent());
                assertTrue(scripts.getHeight() >= NativeUi.dp(ctx, 48));
                var adHits = new ArrayList<View>();
                ads.findViewsWithText(adHits, "14", View.FIND_VIEWS_WITH_TEXT);
                assertFalse(adHits.isEmpty());
                int normalFill = fill(ads);
                assertTrue(scripts.performClick());
                assertTrue(fill(scripts) != normalFill);
                layout(scroll);
                assertTrue(scroll.canScrollVertically(1));
                assertTrue(scripts.isSelected());
                assertTrue(ads.performClick());
                assertFalse(scripts.isSelected());
                assertTrue(ads.isSelected());
                assertTrue(UiPalette.contrastRatio(
                        NativeUi.onSecondaryContainer(ctx),
                        UiPalette.compositeOver(NativeUi.secondaryContainer(ctx), NativeUi.panelSurface(ctx))) >= 7.0);
                String adDesc = ads.getContentDescription().toString();
                assertFalse(adDesc, adDesc.contains("· ,") || adDesc.contains("· ，"));
                assertEquals(2, actions.starts);
                assertEquals(1, actions.stops);
                assertTrue(menu.back());
                assertEquals(2, actions.stops);
                assertFalse(menu.back());
                layout(scroll);
                int height = scroll.getHeight();
                // 15 non-hero, non-edit items -> 2 pages (8 + 7).
                var indicator = (LinearLayout) find(scroll, ctx.getString(R.string.menu_tools_page, 1, 2));
                assertNotNull(indicator);
                assertFalse(indicator.isClickable());
                assertEquals(NativeUi.dp(ctx, 24), indicator.getHeight());
                assertEquals(indicator.getHeight(), indicator.getChildAt(0).getTop()
                        + indicator.getChildAt(0).getBottom(), 1);
                assertEquals(2, indicator.getChildCount());
                assertTrue(indicator.getChildAt(0).isSelected());
                assertEquals(NativeUi.dp(ctx, 14), indicator.getChildAt(0).getWidth());
                assertEquals(NativeUi.dp(ctx, 4), indicator.getChildAt(1).getWidth());
                assertFalse(indicator.getChildAt(1).isClickable());
                assertFalse(indicator.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD, null));
                assertTrue(indicator.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
                assertTrue(indicator.getChildAt(1).isSelected());
                assertEquals(ctx.getString(R.string.menu_tools_page, 2, 2), indicator.getContentDescription());
                assertFalse(indicator.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
                layout(scroll);
                assertEquals(height, scroll.getHeight());
                View first = find(scroll, "other");
                View delete = find(scroll, ctx.getString(R.string.bottom_menu_label_quick_delete));
                View last = find(scroll, "last");
                assertTrue(first.getWidth() >= NativeUi.dp(ctx, 48));
                assertTrue(delete.performClick());
                assertEquals("quick_delete_menu_id", actions.selected);
                assertTrue(first.performClick());
                assertEquals("other", actions.selected);
                assertTrue(menu.back());
                assertTrue(find(scroll, "Chrome").performClick());
                assertEquals("info_menu_id", actions.selected);
                actions.current = false;
                find(scroll, "chromix_adblock").performClick();
                assertEquals(1, actions.dismisses);
                menu.close();
                assertEquals(2, actions.stops);
            }
        });
    }

    public interface Changes {
        void added(int index, int count);
        void removed(int index, int count);
        void changed(int index, int count, Object payload);
    }

    public static final class LiveRows {
        final List<Changes> listeners = new ArrayList<>();
        public void add(Changes listener) { listeners.add(listener); }
        public void remove(Changes listener) { listeners.remove(listener); }
    }

    public void testNativeListChangesRefreshReadAloudAndKeepPanelsAndPages() throws Throwable {
        var addMethod = LiveRows.class.getMethod("add", Changes.class);
        var removeMethod = LiveRows.class.getMethod("remove", Changes.class);
        runTestOnUiThread(() -> {
            for (Locale locale : List.of(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
                boolean zh = locale.equals(Locale.SIMPLIFIED_CHINESE);
                Context ctx = context(locale, !zh, 1.3f);
                String label = zh ? "朗读" : "Read aloud";
                String key = BottomToolbarConfig.READ_ALOUD;
                assertEquals(Icon.READ_ALOUD, BottomBarSettingsPage.fallbackMenuIcon(key));
                assertEquals(label, BottomBarSettingsPage.menuLabel(ctx, key, "Host title"));
                var live = new ArrayList<BottomBarMenuModel.MenuEntry>();
                for (String id : BottomToolbarConfig.DEFAULT_MENU_ORDER) {
                    if (!id.equals(key) && !id.equals(BottomToolbarConfig.SYNTHETIC_EDIT)
                            && !id.equals(BottomToolbarConfig.SYNTHETIC_SETTINGS)) live.add(item(id));
                }
                var rows = new LiveRows();
                var actions = new MenuActions();
                java.util.function.Function<String, BottomBarMenuModel.MenuEntry> placeholder =
                        id -> BottomBarMenuSheet.buildPlaceholder(ctx, id, java.util.Map.of());
                java.util.function.Supplier<List<BottomBarMenuModel.MenuEntry>> entries = () ->
                        BottomBarMenuSheet.menuEntries(ctx, live, BottomToolbarConfig.defaults(), placeholder);
                var menu = new BottomMenuContent(ctx, entries.get(), null, actions);
                layout(menu.scroll);
                assertFalse(find(menu.scroll, label).isEnabled());
                var remove = BottomBarMenuModel.observe(rows, addMethod, removeMethod,
                        () -> menu.refresh(entries.get()));
                assertNotNull(remove);
                var listener = rows.listeners.get(0);
                assertTrue(find(menu.scroll, BottomToolbarConfig.SYNTHETIC_USERSCRIPTS).performClick());
                var original = actions.expanded;
                live.add(item(key));
                listener.added(live.size() - 1, 1);
                layout(menu.scroll);
                assertSame(original, actions.expanded);
                assertNotNull(original.getParent());
                assertEquals(1, actions.starts);
                assertEquals(0, actions.stops);
                assertTrue(menu.back());
                assertEquals(1, actions.stops);
                View button = find(menu.scroll, label);
                assertTrue(button.isEnabled());
                assertTrue(button.performClick());
                assertEquals(key, actions.selected);
                View indicator = find(menu.scroll, ctx.getString(R.string.menu_tools_page, 1, 3));
                assertTrue(indicator.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
                live.add(item("new_host_tool"));
                listener.added(live.size() - 1, 1);
                layout(menu.scroll);
                View updated = find(menu.scroll, ctx.getString(R.string.menu_tools_page, 2, 3));
                assertNotNull(updated);
                assertTrue(updated.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, null));
                layout(menu.scroll);
                assertTrue(find(menu.scroll, "new_host_tool").performClick());
                assertEquals("new_host_tool", actions.selected);
                live.removeIf(i -> key.equals(i.stableKey()));
                listener.removed(0, 1);
                assertFalse(find(menu.scroll, label).isEnabled());
                actions.current = false;
                live.add(item(key));
                listener.changed(0, 1, null);
                assertFalse(find(menu.scroll, label).isEnabled());
                remove.run();
                assertTrue(rows.listeners.isEmpty());
                live.add(item("extra"));
                var legacy = new BottomToolbarConfig(List.of("extra"), java.util.Set.of());
                live.removeIf(i -> key.equals(i.stableKey()));
                var migrated = BottomBarMenuSheet.menuEntries(ctx, live, legacy, placeholder);
                assertEquals("extra", migrated.get(0).stableKey());
                assertEquals(key, migrated.get(1).stableKey());
                assertFalse(migrated.get(1).enabled());
                live.add(item(key));
                var hidden = new BottomToolbarConfig(List.of("extra"), java.util.Set.of(key));
                assertFalse(BottomBarMenuSheet.menuEntries(ctx, live, hidden, placeholder).stream()
                        .anyMatch(i -> key.equals(i.stableKey())));
                menu.close();
            }
        });
    }

    public void testEmptyMenuStillReachesEditorAndExit() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, false, 1f);
            MenuActions actions = new MenuActions();
            var entries = BottomBarMenuSheet.menuEntries(ctx, List.of(), BottomToolbarConfig.defaults(), null);
            var menu = new BottomMenuContent(ctx, entries, null, actions);
            layout(menu.scroll);
            assertTrue(find(menu.scroll, ctx.getString(R.string.bottom_menu_exit_browser)).performClick());
            assertEquals(1, actions.exits);
            assertNull(find(menu.scroll, ctx.getString(R.string.menu_tools_page, 1, 1)));
            View edit = find(menu.scroll, ctx.getString(R.string.bottom_menu_edit_order));
            assertTrue(edit.getWidth() >= NativeUi.dp(ctx, 48));
            assertTrue(edit.performClick());
            assertEquals(1, actions.edits);
        });
    }

    public void testBuiltInMenuKeepsEighteenToolsOnNewTabsWithoutCatalog() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : List.of(Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE)) {
                Context ctx = context(locale, locale == Locale.ENGLISH, 1.3f);
                var host = item("preferences_id");
                var entries = BottomBarMenuSheet.menuEntries(ctx, List.of(host), BottomToolbarConfig.defaults(),
                        id -> BottomBarMenuSheet.buildPlaceholder(ctx, id, java.util.Map.of()));
                var parts = BottomToolbarConfig.sections(entries, BottomBarMenuModel.MenuEntry::stableKey);
                assertSame(host, parts.fixed().get("preferences_id"));
                assertEquals(2, parts.cards().size());
                var pages = BottomToolbarConfig.toolPages(parts.tools());
                assertEquals(3, pages.size());
                assertEquals(8, pages.get(0).size());
                assertEquals(8, pages.get(1).size());
                assertEquals(2, pages.get(2).size());
                for (int i = 0; i < 18; i++) {
                    assertEquals(BottomToolbarConfig.DEFAULT_MENU_ORDER.get(i < 4 ? i : i + 2),
                            parts.tools().get(i).stableKey());
                }
                assertFalse(pages.get(1).get(6).enabled());
                assertTrue(pages.get(2).get(0).enabled());
                assertTrue(pages.get(2).get(1).enabled());
            }
        });
    }

    public void testNewTabKeepsAllTenConfiguredToolSlots() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
                Context ctx = context(locale, locale == Locale.ENGLISH, 1.3f);
                List<String> order = List.of("all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id",
                        "find_in_page_id", BottomToolbarConfig.SYNTHETIC_USERSCRIPTS, BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                        "request_desktop_site_id", "translate_id", "reader_mode_menu_id", "quick_delete_menu_id",
                        "recent_tabs_menu_id", "universal_install");
                var live = new ArrayList<BottomBarMenuModel.MenuEntry>();
                for (int i : new int[]{0, 1, 2, 4, 5, 9, 10}) live.add(item(order.get(i)));
                live.add(item("preferences_id"));
                var hidden = java.util.Set.of(BottomToolbarConfig.SYNTHETIC_EDIT, BottomToolbarConfig.READ_ALOUD);
                var config = new BottomToolbarConfig(order, hidden);
                var catalog = java.util.Map.of("catalog_only_id", "Saved action");
                java.util.function.Function<String, BottomBarMenuModel.MenuEntry> fallback =
                        key -> BottomBarMenuSheet.buildPlaceholder(ctx, key, catalog);
                var entries = BottomBarMenuSheet.menuEntries(ctx, live, config, fallback);
                var parts = BottomToolbarConfig.sections(entries, BottomBarMenuModel.MenuEntry::stableKey);
                assertEquals(2, parts.cards().size());
                assertEquals(10, parts.tools().size());
                assertEquals(2, BottomToolbarConfig.toolPages(parts.tools()).size());
                for (int i = 0; i < 10; i++) {
                    assertEquals(order.get(i < 4 ? i : i + 2), parts.tools().get(i).stableKey());
                }
                assertFalse(parts.tools().get(9).enabled());
                var ntp = new io.github.chromix.host.BrowserTabs.Page("New tab", "newtab", null, true);
                var menu = new BottomMenuContent(ctx, entries, ntp, new MenuActions());
                layout(menu.scroll);
                assertEquals(Icon.RECENT_TABS, BottomBarSettingsPage.fallbackMenuIcon("recent_tabs_menu_id"));
                assertNotSame(Icon.HISTORY, BottomBarSettingsPage.fallbackMenuIcon("recent_tabs_menu_id"));
                String title = BottomBarSettingsPage.menuLabel(ctx, "universal_install", "");
                View last = find(menu.scroll, title);
                assertNotNull(last);
                assertFalse(last.isEnabled());
                assertEquals(1f, last.getAlpha(), 0f);
                assertNull(fallback.apply("info_menu_id"));
                assertNull(fallback.apply("unknown_id"));
                assertFalse(fallback.apply("catalog_only_id").enabled());
                assertEquals("Saved action", fallback.apply("catalog_only_id").title());
                var webAction = item("universal_install");
                live.add(webAction);
                var web = BottomBarMenuSheet.menuEntries(ctx, live, config, fallback);
                assertSame(webAction, BottomToolbarConfig.sections(web,
                        BottomBarMenuModel.MenuEntry::stableKey).tools().get(9));
                live.remove(webAction);
                var filtered = new BottomToolbarConfig(order,
                        java.util.Set.of("universal_install", BottomToolbarConfig.SYNTHETIC_EDIT, BottomToolbarConfig.READ_ALOUD));
                assertEquals(9, BottomToolbarConfig.sections(BottomBarMenuSheet.menuEntries(ctx, live, filtered,
                        fallback), BottomBarMenuModel.MenuEntry::stableKey).tools().size());
            }
        });
    }

    public void testFixedSettingsAndOptionalSettingsTileUseTheSameHostAction() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.SIMPLIFIED_CHINESE, Locale.ENGLISH}) {
                Context ctx = context(locale, locale == Locale.ENGLISH, 1f);
                String tile = BottomToolbarConfig.SYNTHETIC_SETTINGS;
                String key = "preferences_id";
                Object model = new Object();
                var host = new BottomBarMenuModel.MenuEntry(37, key, "Chrome", null, true, false, false,
                        false, false, model);
                for (var cfg : List.of(BottomToolbarConfig.defaults(),
                        new BottomToolbarConfig(List.of(key), java.util.Set.of(key)),
                        new BottomToolbarConfig(List.of(tile, key), java.util.Set.of(key)),
                        new BottomToolbarConfig(List.of(tile), java.util.Set.of(tile)))) {
                    var entries = BottomBarMenuSheet.menuEntries(ctx, List.of(host), cfg, null);
                    var parts = BottomToolbarConfig.sections(entries, BottomBarMenuModel.MenuEntry::stableKey);
                    assertSame(host, parts.fixed().get(key));
                    assertEquals(cfg.showSettingsTile() ? 2 : 1, parts.tools().size());
                    if (cfg.showSettingsTile()) {
                        var extra = parts.tools().get(0);
                        assertEquals(tile, extra.stableKey());
                        assertEquals(host.itemId(), extra.itemId());
                        assertSame(model, extra.model());
                    }
                    var actions = new MenuActions();
                    var menu = new BottomMenuContent(ctx, entries, null, actions);
                    layout(menu.scroll);
                    View exitBtn = find(menu.scroll, ctx.getString(R.string.bottom_menu_exit_browser));
                    View collapseBtn = find(menu.scroll, ctx.getString(R.string.menu_collapse));
                    var footer = (ViewGroup) exitBtn.getParent();
                    assertEquals(3, footer.getChildCount());
                    assertSame(exitBtn, footer.getChildAt(0));
                    assertSame(collapseBtn, footer.getChildAt(2));
                    assertTrue(footer.getChildAt(1).performClick());
                    assertEquals(key, actions.selected);
                    assertTrue(footer.getChildAt(2).performClick());
                    assertEquals(1, actions.dismisses);
                    if (cfg.showSettingsTile()) {
                        assertTrue(find(menu.scroll, ctx.getString(R.string.settings)).performClick());
                        assertEquals(tile, actions.selected);
                    }
                }
            }
        });
    }

    public void testEditMenuIsLastByDefaultMovableAndHideable() throws Throwable {
        runTestOnUiThread(() -> {
            Context ctx = context(Locale.SIMPLIFIED_CHINESE, false, 1f);
            String edit = BottomToolbarConfig.SYNTHETIC_EDIT;
            var live = new ArrayList<BottomBarMenuModel.MenuEntry>();
            for (int i = 0; i < 20; i++) live.add(item("tool" + i));
            live.add(item("preferences_id"));
            var config = new BottomToolbarConfig(List.of("tool8"), java.util.Set.of());
            var entries = BottomBarMenuSheet.menuEntries(ctx, live, config, null);
            assertEquals("tool8", entries.get(0).stableKey());
            assertEquals(edit, entries.get(entries.size() - 1).stableKey());
            var actions = new MenuActions();
            var menu = new BottomMenuContent(ctx, entries, null, actions);
            layout(menu.scroll);
            View button = find(menu.scroll, ctx.getString(R.string.bottom_menu_edit_order));
            assertNotNull(button);
            assertFalse(button.isLongClickable());
            assertTrue(button.performClick());
            assertEquals(1, actions.edits);
            assertNull(actions.selected);
            View exit = find(menu.scroll, ctx.getString(R.string.bottom_menu_exit_browser));
            View settings = find(menu.scroll, ctx.getString(R.string.settings));
            View collapse = find(menu.scroll, ctx.getString(R.string.menu_collapse));
            assertSame(exit.getParent(), settings.getParent());
            assertSame(exit.getParent(), collapse.getParent());
            assertNotSame(exit.getParent(), button.getParent());
            assertTrue(exit.getLeft() < settings.getLeft());
            assertTrue(settings.getLeft() < collapse.getLeft());
            assertTrue(settings.performClick());
            assertEquals("preferences_id", actions.selected);
            assertTrue(exit.performClick());
            assertEquals(1, actions.exits);
            assertTrue(collapse.performClick());
            assertEquals(1, actions.dismisses);
            var moved = new BottomToolbarConfig(List.of(edit, "tool8"), java.util.Set.of());
            assertEquals(edit, BottomBarMenuSheet.menuEntries(ctx, live, moved, null).get(0).stableKey());
            var hidden = new BottomToolbarConfig(List.of(), java.util.Set.of(edit));
            var withoutEditor = BottomBarMenuSheet.menuEntries(ctx, live, hidden, null);
            assertEquals(live.size() + 1, withoutEditor.size());
            assertEquals(BottomToolbarConfig.SYNTHETIC_SETTINGS, withoutEditor.get(0).stableKey());
            assertFalse(withoutEditor.stream().anyMatch(item -> edit.equals(item.stableKey())));
            assertTrue(withoutEditor.containsAll(live));
            assertNull(find(new BottomMenuContent(ctx, withoutEditor, null, actions).scroll,
                    ctx.getString(R.string.bottom_menu_edit_order)));
        });
    }

    public void testLiveBadgeUpdatesAndPersistsAcrossRefresh() throws Throwable {
        var instrumentation = getInstrumentation();
        var target = instrumentation.getTargetContext();
        var monitor = instrumentation.addMonitor(io.github.chromix.MainActivity.class.getName(), null, false);
        android.app.Activity host = null;
        try {
            String component = new android.content.ComponentName(target, io.github.chromix.MainActivity.class)
                    .flattenToString();
            try (var fd = instrumentation.getUiAutomation().executeShellCommand("am start -n " + component);
                 var in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) {
                while (in.read() != -1) { }
            }
            host = monitor.waitForActivityWithTimeout(5000);
            assertNotNull("host activity did not open", host);
            android.app.Activity owner = host;
            var entries = List.of(item(BottomToolbarConfig.SYNTHETIC_USERSCRIPTS),
                    item(BottomToolbarConfig.SYNTHETIC_ADBLOCK), item("preferences_id"));
            var actions = new MenuActions();
            actions.adblock = new BottomMenuContent.LiveBadge("0", "Blocked here", false);
            actions.scripts = new BottomMenuContent.LiveBadge("1", "Running", false);
            BottomMenuContent[] ref = new BottomMenuContent[1];
            runTestOnUiThread(() -> {
                Context ctx = NativeUi.settingsContext(context(Locale.SIMPLIFIED_CHINESE, false, 1f));
                ref[0] = new BottomMenuContent(ctx, entries, null, actions);
                owner.setContentView(ref[0].scroll);
            });
            instrumentation.waitForIdleSync();
            runTestOnUiThread(() -> {
                BottomMenuContent menu = ref[0];
                assertTrue(menu.scroll.isAttachedToWindow());
                assertTrue(menu.scroll.isShown());
                View ads = find(menu.scroll, BottomToolbarConfig.SYNTHETIC_ADBLOCK);
                assertNotNull(ads);
                assertTrue(ads.performClick());
                assertNotNull(actions.lastHost);
                assertTrue(actions.lastHost.isShowing());
                actions.lastHost.badge("22", "已拦截");
                var updatedHits = new ArrayList<View>();
                ads.findViewsWithText(updatedHits, "22", View.FIND_VIEWS_WITH_TEXT);
                assertFalse("Live badge update must refresh Bento numeral", updatedHits.isEmpty());
                String adDesc = ads.getContentDescription().toString();
                assertFalse(adDesc, adDesc.contains("· ,") || adDesc.contains("· ，"));
                menu.refresh(entries);
                View refreshedAds = find(menu.scroll, BottomToolbarConfig.SYNTHETIC_ADBLOCK);
                var persistedHits = new ArrayList<View>();
                refreshedAds.findViewsWithText(persistedHits, "22", View.FIND_VIEWS_WITH_TEXT);
                assertFalse("Refresh must preserve live Bento numeral", persistedHits.isEmpty());
                var persistedSub = new ArrayList<View>();
                refreshedAds.findViewsWithText(persistedSub, "已拦截", View.FIND_VIEWS_WITH_TEXT);
                assertFalse("Refresh must preserve live Bento subtitle", persistedSub.isEmpty());
                menu.close();
            });
        } finally {
            instrumentation.removeMonitor(monitor);
            if (host != null) {
                android.app.Activity owner = host;
                runTestOnUiThread(owner::finish);
            }
        }
    }

    public void testCompactToggleAndScriptIconFallback() throws Throwable {
        runTestOnUiThread(() -> {
            NativeUi ui = new NativeUi();
            for (boolean dark : new boolean[]{false, true}) {
                Context base = context(Locale.SIMPLIFIED_CHINESE, dark, 1f);
                for (Context ctx : new Context[]{NativeUi.settingsContext(base), NativeUi.incognitoSettingsContext(base)}) {
                    var toggle = (android.widget.Switch) ui.compactToggle(ctx);
                    assertEquals(NativeUi.dp(ctx, 48), toggle.getMinHeight());
                    assertEquals(NativeUi.dp(ctx, 42), toggle.getSwitchMinWidth());
                    assertEquals(NativeUi.dp(ctx, 42), toggle.getTrackDrawable().getIntrinsicWidth());
                    assertEquals(NativeUi.dp(ctx, 24), toggle.getTrackDrawable().getIntrinsicHeight());
                }
            }
            Context ctx = NativeUi.settingsContext(context(Locale.ENGLISH, false, 1f));
            var icons = new io.github.chromix.script.ScriptIcons();
            try {
                var script = io.github.chromix.script.UserScript.parse(
                        "// ==UserScript==\n// @name NoIcon\n// @match https://example.com/*\n// ==/UserScript==\n");
                var image = new android.widget.ImageView(ctx);
                var fallback = new android.widget.ImageView(ctx);
                image.setVisibility(View.VISIBLE);
                fallback.setVisibility(View.GONE);
                icons.bind(image, script, "", fallback);
                assertEquals(View.GONE, image.getVisibility());
                assertEquals(View.VISIBLE, fallback.getVisibility());
                // Rebinding the same empty icon address must preserve fallback visibility.
                icons.bind(image, script, "", fallback);
                assertEquals(View.GONE, image.getVisibility());
                assertEquals(View.VISIBLE, fallback.getVisibility());
            } finally {
                icons.close();
            }
        });
    }

    public void testExitButtonAvoidsSolidRedInDarkModesAndControlsAttachPressAnimator() throws Throwable {
        runTestOnUiThread(() -> {
            var entries = List.of(item("preferences_id"));
            var actions = new MenuActions();
            for (boolean dark : new boolean[]{false, true}) {
                Context base = new android.view.ContextThemeWrapper(
                        context(Locale.SIMPLIFIED_CHINESE, dark, 1f), dark
                        ? android.R.style.Theme_Material_NoActionBar
                        : android.R.style.Theme_Material_Light_NoActionBar);
                Context ctx = NativeUi.settingsContext(base);
                var menu = new BottomMenuContent(ctx, entries, null, actions);
                View exit = find(menu.scroll, ctx.getString(R.string.bottom_menu_exit_browser));
                assertNotNull(exit);
                int exitFill = ((GradientDrawable) ((android.graphics.drawable.InsetDrawable) exit.getBackground())
                        .getDrawable()).getColor().getDefaultColor();
                if (dark) {
                    assertEquals(NativeUi.surfaceContainer(ctx), exitFill);
                    assertNotSame(NativeUi.errorContainer(ctx), exitFill);
                } else {
                    assertEquals(NativeUi.errorContainer(ctx), exitFill);
                }
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    assertNotNull(exit.getStateListAnimator());
                }
            }
            Context incCtx = NativeUi.incognitoSettingsContext(context(Locale.SIMPLIFIED_CHINESE, false, 1f));
            var incMenu = new BottomMenuContent(incCtx, entries, null, actions);
            View incExit = find(incMenu.scroll, incCtx.getString(R.string.bottom_menu_exit_browser));
            int incFill = ((GradientDrawable) ((android.graphics.drawable.InsetDrawable) incExit.getBackground())
                    .getDrawable()).getColor().getDefaultColor();
            assertEquals(NativeUi.surfaceContainer(incCtx), incFill);
            View probe = new View(incCtx);
            NativeUi.pressable(probe, 0.94f);
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                assertNotNull(probe.getStateListAnimator());
            }
        });
    }
}
