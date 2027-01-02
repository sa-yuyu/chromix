package io.github.chromix.ui;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.test.InstrumentationTestCase;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.core.ModuleLog;
import io.github.chromix.host.BrowserTabs;
import io.github.chromix.script.BottomToolbarConfig;
import io.github.chromix.script.ScriptStore;
import java.util.Locale;
import java.util.function.Predicate;

public final class ChromeUiDeviceTest extends InstrumentationTestCase {
    private static final class Host extends Activity {
        Host(Context context) {
            attachBaseContext(context);
        }
        // This detached activity has no window. The base context already carries the test theme.
        @Override public Resources.Theme getTheme() { return getBaseContext().getTheme(); }
        @Override public String getPackageName() { return "com.android.chrome"; }
        @Override public Object getSystemService(String name) {
            return getBaseContext().getSystemService(name);
        }
    }

    private static <T extends View> T find(View root, Class<T> type, Predicate<T> match) {
        if (type.isInstance(root) && match.test(type.cast(root))) return type.cast(root);
        if (root instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                T child = find(group.getChildAt(i), type, match);
                if (child != null) return child;
            }
        }
        return null;
    }

    public void testNewTabToolbarPositionFollowsHairlineDuringKeyboardTranslation() throws Throwable {
        runTestOnUiThread(() -> {
            var toolbar = new View(getInstrumentation().getTargetContext());
            assertFalse(NewTabAddressBar.atBottom(toolbar));
            var layout = new ViewGroup.MarginLayoutParams(1280, 334);
            toolbar.setLayoutParams(layout);
            toolbar.setPaddingRelative(0, 152, 0, 0);
            assertFalse(NewTabAddressBar.atBottom(toolbar));
            assertFalse(NewTabAddressBar.atTop(toolbar));
            layout.bottomMargin = 3;
            assertTrue(NewTabAddressBar.atTop(toolbar));
            assertFalse(NewTabAddressBar.atBottom(toolbar));
            layout.topMargin = 3;
            assertFalse(NewTabAddressBar.atTop(toolbar));
            assertFalse(NewTabAddressBar.atBottom(toolbar));
            layout.bottomMargin = 0;
            assertTrue(NewTabAddressBar.atBottom(toolbar));
            toolbar.setTranslationY(-1100);
            layout.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            assertTrue(NewTabAddressBar.atBottom(toolbar));
            toolbar.setPaddingRelative(0, 0, 0, 0);
            assertTrue(NewTabAddressBar.atBottom(toolbar));
        });
    }

    public void testRejectedSiteExceptionRevertsSwitchWithoutAnotherWrite() throws Throwable {
        Context context = getInstrumentation().getTargetContext();
        try (var store = new ScriptStore(context, null); var log = new io.github.chromix.core.ModuleLog()) {
            var sites = new org.json.JSONArray();
            for (int i = 0; i < 1000; i++) sites.put("s" + i + ".test");
            store.updateAdBlockField("disabledSites", sites, null, () -> true);
            long revision = store.adBlockRevision();
            runTestOnUiThread(() -> {
                var service = new io.github.chromix.adblock.AdBlockService(context, store, log, context.getApplicationInfo());
                var ui = new NativeScriptUi(context.getClassLoader(), store, null, service, log);
                try {
                    var row = new android.widget.LinearLayout(context);
                    var changes = new java.util.ArrayList<Boolean>();
                    AdBlockPanels.siteSwitch(ui, row, "overflow.test", changes::add);
                    CompoundButton toggle = find(row, CompoundButton.class, v -> true);
                    assertNotNull(toggle);
                    assertTrue(toggle.isChecked());
                    toggle.performClick();
                    assertTrue(toggle.isChecked());
                    assertTrue(changes.isEmpty());
                    assertEquals(revision, store.adBlockRevision());
                    row.removeAllViews();
                    AdBlockPanels.siteSwitch(ui, row, "s1.test", changes::add);
                    toggle = find(row, CompoundButton.class, v -> true);
                    assertFalse(toggle.isChecked());
                    toggle.performClick();
                    assertTrue(toggle.isChecked());
                    assertEquals(java.util.List.of(true), changes);
                    assertEquals(revision + 1, store.adBlockRevision());
                } finally { ui.close(); service.close(); }
            });
        }
    }

    public void testDiagnosticSummariesAreOptionalAndFitAtLargeFontScale() throws Throwable {
        runTestOnUiThread(() -> {
            ModuleStrings.initialize(getInstrumentation().getTargetContext().getApplicationInfo());
            try {
                for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                    for (boolean dark : new boolean[]{true, false}) {
                        Context theme = narrowTheme(locale, dark);
                        var host = new Host(theme);
                        var material = new NativeUi();
                        for (int label : new int[]{R.string.diagnostic_network_counts, R.string.diagnostic_script_counts}) {
                            CompoundButton toggle = DiagnosticReportDialog.summarySwitch(host, material, label);
                            assertEquals(theme.getString(label), toggle.getText().toString());
                            assertFalse(toggle.isChecked());
                            int width = NativeUi.dp(theme, 232);
                            toggle.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                            toggle.layout(0, 0, width, toggle.getMeasuredHeight());
                            assertTrue(toggle.getHeight() >= NativeUi.dp(theme, 48));
                            int last = toggle.getLineCount() - 1;
                            assertTrue(last >= 0);
                            assertEquals(0, toggle.getLayout().getEllipsisCount(last));
                            assertEquals(toggle.getText().length(), toggle.getLayout().getLineEnd(last));
                            toggle.performClick();
                            assertTrue(toggle.isChecked());
                        }
                    }
                }
            } finally { ModuleStrings.initialize(null); }
        });
    }

    public void testLogRoutesOnlyChangeTheirOwnSwitch() throws Throwable {
        runTestOnUiThread(() -> {
            ModuleStrings.initialize(getInstrumentation().getTargetContext().getApplicationInfo());
            try {
                for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                    for (boolean dark : new boolean[]{true, false}) checkLogRoutes(narrowTheme(locale, dark));
                }
            } finally { ModuleStrings.initialize(null); }
        });
    }

    private void checkLogRoutes(Context context) {
        try (var store = new ScriptStore(context, null); var log = new ModuleLog()) {
            var ui = new NativeScriptUi(context.getClassLoader(), store, null, null, log);
            try {
                String[] routes = {"module_log", "request_log", "script_log"};
                int[] labels = {R.string.log_detailed_diagnostics, R.string.record_network_requests, R.string.log_retain_scripts};
                var scopes = new ModuleLog.Scope[]{ModuleLog.Scope.MODULE, ModuleLog.Scope.NETWORK, ModuleLog.Scope.SCRIPT};
                for (int i = 0; i < routes.length; i++) {
                    var args = ChromeSettingsPages.args(routes[i]);
                    var page = ui.pages.new Page(null, new Host(context), args);
                    page.active = true;
                    View root = ui.page(page);
                    CompoundButton toggle = find(root, CompoundButton.class, view -> true);
                    assertNotNull(routes[i], toggle);
                    assertEquals(context.getString(labels[i]), toggle.getContentDescription().toString());
                    toggle.performClick();
                    for (int j = 0; j < scopes.length; j++) assertEquals(routes[i], i == j, log.enabled(scopes[j]));
                    toggle.performClick();
                    assertFalse(log.enabled(scopes[i]));
                    page.active = false;
                }
            } finally { ui.close(); }
        }
    }

    public void testMenuEditorSeparatesVisibleToolsWithoutBreakingMoveActions() throws Throwable {
        runTestOnUiThread(() -> {
            ModuleStrings.initialize(getInstrumentation().getTargetContext().getApplicationInfo());
            try {
                checkMenuEditor(narrowTheme(Locale.ENGLISH, false));
                checkMenuEditor(narrowTheme(Locale.SIMPLIFIED_CHINESE, true));
            } finally { ModuleStrings.initialize(null); }
        });
    }

    private void checkMenuEditor(Context context) {
        try (var store = new ScriptStore(context, null)) {
            var ui = new NativeScriptUi(context.getClassLoader(), store, null, null, null);
            try {
                var args = ChromeSettingsPages.args(BottomBarSettingsPage.MENU_ORDER_ROUTE);
                var page = ui.pages.new Page(null, new Host(context), args);
                View root = ui.page(page);
                int width = NativeUi.dp(context, 320);
                root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(NativeUi.dp(context, 640), View.MeasureSpec.EXACTLY));
                root.layout(0, 0, width, root.getMeasuredHeight());
                TextView heading = find(root, TextView.class, v -> v.isAccessibilityHeading()
                        && context.getString(R.string.menu_group_tools).contentEquals(v.getText()));
                assertNotNull(heading);
                ViewGroup list = (ViewGroup) heading.getParent();
                checkToolSpacing(list, 18);
                for (int label : new int[]{R.string.bottom_bar_action_share, R.string.userscripts, R.string.adblock}) {
                    String title = context.getString(label);
                    assertNull(find(root, Button.class, v -> context.getString(R.string.bottom_menu_move_up, title)
                            .equals(v.getContentDescription())));
                    var toggle = menuToggle(root, title);
                    assertTrue(toggle.isChecked());
                    toggle.performClick();
                    var off = menuToggle(root, title);
                    assertFalse(off.isChecked());
                    assertTrue(list.indexOfChild((View) off.getParent()) < list.indexOfChild(find(root, TextView.class,
                            v -> context.getString(R.string.menu_group_tools).contentEquals(v.getText()))));
                }
                checkToolSpacing(list, 18);
                String install = context.getString(R.string.menu_install);
                String down = context.getString(R.string.bottom_menu_move_down, install);
                Button move = find(root, Button.class, v -> down.equals(v.getContentDescription()));
                assertNotNull(move);
                assertTrue(move.performClick());
                var saved = store.bottomToolbarConfig().editorSections();
                assertEquals("quick_delete_menu_id", saved.tools().get(7));
                assertEquals("universal_install", saved.tools().get(8));
                menuToggle(root, install).performClick();
                assertFalse(menuToggle(root, install).isChecked());
                checkToolSpacing(list, 17);
                String edit = context.getString(R.string.bottom_menu_edit_order);
                menuToggle(root, edit).performClick();
                assertFalse(menuToggle(root, edit).isChecked());
                checkToolSpacing(list, 16);
                assertFalse(menuToggle(root, install).isChecked());
                menuToggle(root, install).performClick();
                menuToggle(root, edit).performClick();
                assertTrue(menuToggle(root, edit).isChecked());
                assertEquals(saved, store.bottomToolbarConfig().editorSections());
                View reopened = ui.page(ui.pages.new Page(null, new Host(context), args));
                assertFalse(menuToggle(reopened, context.getString(R.string.userscripts)).isChecked());
                assertTrue(menuToggle(reopened, install).isChecked());
                String up = context.getString(R.string.bottom_menu_move_up, install);
                assertTrue(find(reopened, Button.class, v -> up.equals(v.getContentDescription())).performClick());
                assertEquals("universal_install", store.bottomToolbarConfig().editorSections().tools().get(7));

                var config = store.bottomToolbarConfig();
                for (int count : new int[]{9, 8, 1, 0}) {
                    var hidden = new java.util.HashSet<>(config.menuHidden());
                    var tools = config.editorSections().tools();
                    hidden.addAll(tools.subList(count, tools.size()));
                    store.saveBottomToolbarConfig(new BottomToolbarConfig(config.menuOrder(), hidden));
                    page.refresh.run();
                    checkToolSpacing(list, count);
                }
            } catch (org.json.JSONException error) {
                throw new AssertionError(error);
            } finally { ui.close(); }
        }
    }

    private static CompoundButton menuToggle(View root, String title) {
        String label = ModuleStrings.forHost(root.getContext()).getString(R.string.bottom_menu_show_item, title);
        var toggle = find(root, CompoundButton.class, v -> label.equals(v.getContentDescription()));
        assertNotNull(title, toggle);
        return toggle;
    }

    private static void checkToolSpacing(ViewGroup list, int expectedTools) {
        int tools = 0;
        Context context = list.getContext();
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            assertFalse("Unexpected divider", child.getClass() == View.class);
            if (!(child instanceof ViewGroup row) || row.getChildCount() != 5) continue;
            assertEquals(tools > 0, row.getChildAt(2).isEnabled());
            assertEquals(tools + 1 < expectedTools, row.getChildAt(3).isEnabled());
            int gap = tools == 0 ? 0 : tools % 8 == 0 ? 8 : 2;
            assertEquals(NativeUi.dp(context, gap), ((ViewGroup.MarginLayoutParams) row.getLayoutParams()).topMargin);
            int top = tools == 0 ? 20 : tools % 8 == 0 ? 12 : 5;
            int bottom = tools + 1 == expectedTools ? 20 : (tools + 1) % 8 == 0 ? 12 : 5;
            float[] radii = ((android.graphics.drawable.GradientDrawable) row.getBackground()).getCornerRadii();
            for (int corner = 0; corner < 8; corner++) {
                assertEquals("Tool " + tools, NativeUi.dp(context, corner < 4 ? top : bottom), radii[corner], 0f);
            }
            tools++;
        }
        assertEquals(expectedTools, tools);
    }

    public void testScriptToggleRefreshesFilterCountAndRecycledRows() throws Throwable {
        runTestOnUiThread(() -> {
            ModuleStrings.initialize(getInstrumentation().getTargetContext().getApplicationInfo());
            try {
                checkScriptFilter(narrowTheme(Locale.ENGLISH, false));
                checkScriptFilter(narrowTheme(Locale.SIMPLIFIED_CHINESE, true));
            } finally { ModuleStrings.initialize(null); }
        });
    }

    private void checkScriptFilter(Context context) {
        String source = "// ==UserScript==\n// @name Alpha\n// @match https://example.test/*\n// ==/UserScript==\n";
        try (var store = new ScriptStore(context, null)) {
            String id = store.save(null, source, true);
            store.save(null, source.replace("Alpha", "Beta"), true);
            var ui = new NativeScriptUi(context.getClassLoader(), store, null, null, null);
            try {
                var args = ChromeSettingsPages.args("scripts");
                args.putString("query", "alp");
                args.putInt("script_filter", 1);
                var page = ui.pages.new Page(null, new Host(context), args);
                page.active = true;
                View root = ui.page(page);
                ListView list = find(root, ListView.class, v -> true);
                assertNotNull(list);
                Button enabled = find(root, Button.class, Button::isSelected);
                assertNotNull(enabled);
                assertTrue(enabled.getText().toString().endsWith(context.getString(R.string.enabled_scripts_count, 2)));
                var rows = list.getAdapter();
                assertEquals(1, rows.getCount());
                View row = rows.getView(0, null, list);
                var toggle = find(row, CompoundButton.class, v -> true);
                assertNotNull(toggle);
                assertTrue(toggle.isChecked());
                assertEquals(context.getString(R.string.enable_script) + "Alpha", toggle.getContentDescription().toString());
                toggle.performClick();
                assertFalse(store.find(id).enabled);
                assertEquals(0, rows.getCount());
                assertTrue(enabled.isSelected());
                assertTrue(enabled.getText().toString().endsWith(context.getString(R.string.enabled_scripts_count, 1)));
                assertEquals(context.getString(R.string.no_matches), ((TextView) list.getEmptyView()).getText().toString());

                Button all = find(root, Button.class, b -> b.getText().toString()
                        .endsWith(context.getString(R.string.all_scripts_count, 2)));
                assertNotNull(all);
                all.performClick();
                assertEquals(1, rows.getCount());
                assertSame(row, rows.getView(0, row, list));
                assertFalse(toggle.isChecked());
                toggle.performClick();
                assertTrue(store.find(id).enabled);
                assertTrue(enabled.getText().toString().endsWith(context.getString(R.string.enabled_scripts_count, 2)));
                assertSame(row, rows.getView(0, row, list));
                assertTrue(toggle.isChecked());
                enabled.performClick();
                assertEquals(1, rows.getCount());
                assertEquals(id, ((ScriptStore.Entry) rows.getItem(0)).id);
            } finally { ui.close(); }
        }
    }

    private Bitmap draw(Context context, Icon key) {
        ChromeUiIcon icon = new ChromeUiIcon(context, key);
        Bitmap bitmap = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
        icon.setBounds(0, 0, 72, 72);
        icon.draw(new Canvas(bitmap));
        return bitmap;
    }

    public void testTabIconGridAndRecycledWebsiteRow() throws Throwable {
        runTestOnUiThread(() -> {
            for (boolean dark : new boolean[]{true, false}) {
                Context context = narrowTheme(dark ? Locale.ENGLISH : Locale.SIMPLIFIED_CHINESE, dark);
                ImageView view = new ImageView(context);
                view.layout(0, 0, 72, 72);
                Bitmap icon = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(icon);
                Bitmap site = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
                site.eraseColor(0xff21964a);
                int accent = NativeUi.accent(context);
                int secondary = NativeUi.color(context, android.R.attr.textColorSecondary);
                for (boolean active : new boolean[]{true, false}) {
                    TabSheet.bindTabIcon(view, new BrowserTabs.Page("", "newtab", site), active, accent, secondary);
                    icon.eraseColor(0);
                    view.draw(canvas);
                    for (int x : new int[]{21, 51}) for (int y : new int[]{21, 51}) {
                        assertEquals(active ? accent : secondary, icon.getPixel(x, y));
                        assertEquals(0, icon.getPixel(x, 36));
                        assertEquals(0, icon.getPixel(36, y));
                    }
                }
                TabSheet.bindTabIcon(view, new BrowserTabs.Page("", "example.test", null), true, accent, secondary);
                icon.eraseColor(0);
                view.draw(canvas);
                assertEquals(secondary, icon.getPixel(36, 36));
                assertEquals(0, icon.getPixel(36, 25));
                TabSheet.bindTabIcon(view, new BrowserTabs.Page("", "example.test", site), true, accent, secondary);
                view.draw(canvas);
                assertTrue(site.sameAs(icon));
            }
        });
    }

    public void testGlyphsAreVisibleAndOnlyAddDrawsAPlus() {
        Context context = getInstrumentation().getTargetContext();
        Bitmap empty = Bitmap.createBitmap(72, 72, Bitmap.Config.ARGB_8888);
        Bitmap add = draw(context, Icon.ADD);
        for (Icon key : Icon.values()) {
            Bitmap image = draw(context, key);
            assertFalse(key.name(), image.sameAs(empty));
            if (key != Icon.ADD) assertFalse(key.name(), image.sameAs(add));
        }
    }

    public void testLauncherRowIsOneAccessibleSwitch() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                for (boolean dark : new boolean[]{false, true}) {
                    checkLauncherRow(narrowTheme(locale, dark));
                }
            }
        });
    }

    private void checkLauncherRow(Context theme) {
        String title = theme.getString(R.string.hide_launcher_icon);
        String summary = theme.getString(R.string.hide_launcher_icon_summary);
        var toggle = new NativeUi().toggle(theme);
        int[] changes = {0};
        toggle.setOnCheckedChangeListener((button, checked) -> changes[0]++);
        var row = AboutPage.toggleRow(theme, AboutPage.GLYPH_EYE_OFF, title, summary,
                NativeUi.color(theme, android.R.attr.textColorPrimary),
                NativeUi.color(theme, android.R.attr.textColorSecondary), toggle);
        int width = NativeUi.dp(theme, 280);
        row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        row.layout(0, 0, width, row.getMeasuredHeight());
        assertTrue(row.getHeight() >= NativeUi.dp(theme, 48));
        assertTrue(toggle.getRight() <= width && toggle.getLeft() > 0);
        assertTrue(row.isFocusable() && row.isClickable());
        assertFalse(toggle.isFocusable() || toggle.isClickable());
        assertEquals(title + "\n" + summary, row.getContentDescription());
        for (int i = 0; i < row.getChildCount(); i++) {
            assertFalse(row.getChildAt(i).isImportantForAccessibility());
        }
        // A detached view has no window metadata. The delegate still supplies role and state.
        for (int i = 0; i < 3; i++) {
            var node = row.createAccessibilityNodeInfo();
            assertEquals(toggle.getAccessibilityClassName(), node.getClassName());
            assertTrue(node.isCheckable());
            assertEquals(i == 1, node.isChecked());
            assertEquals(i, changes[0]);
            if (i < 2) assertTrue(row.performClick());
        }
    }

    public void testHiddenSiteRowStaysDetachedAfterLateHistoryResult() throws Throwable {
        runTestOnUiThread(() -> {
            var context = getInstrumentation().getTargetContext();
            var parent = new android.widget.LinearLayout(context);
            var connection = new View(context);
            var about = new View(context);
            var history = new View(context);
            var other = new View(context);
            for (var row : new View[]{connection, about, history, other}) {
                row.setId(View.generateViewId());
                parent.addView(row);
            }
            history.setVisibility(View.GONE);
            ChromePageInfoHooks.removeRow(parent, connection, View.NO_ID);
            ChromePageInfoHooks.removeRow(parent, connection, connection.getId());
            assertEquals(4, parent.getChildCount());
            ChromePageInfoHooks.removeRow(parent, connection, history.getId());
            history.setVisibility(View.VISIBLE);
            assertNull(history.getParent());
            assertSame(parent, about.getParent());
            ChromePageInfoHooks.removeRow(parent, connection, about.getId());
            ChromePageInfoHooks.removeRow(parent, connection, about.getId());
            assertEquals(2, parent.getChildCount());
            assertSame(connection, parent.getChildAt(0));
            assertSame(other, parent.getChildAt(1));
        });
    }

    public void testSiteControlsLabelsFitAndIdentifyEachSwitch() throws Throwable {
        runTestOnUiThread(() -> {
            ModuleStrings.initialize(getInstrumentation().getTargetContext().getApplicationInfo());
            try {
                for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                    for (boolean dark : new boolean[]{false, true}) {
                        Context theme = narrowTheme(locale, dark);
                        Host host = new Host(theme);
                        var pages = new ChromeSettingsPages(theme.getClassLoader(), null);
                        var page = pages.new Page(null, host, ChromeSettingsPages.args("site_controls_settings"));
                        assertEquals(R.string.site_controls, ChromeSettingsPages.titleResource(page.args));
                        var prefs = new NativePreferences(page, route -> {});
                        var strings = ModuleStrings.forHost(host);
                        Object group = prefs.category(strings.getString(R.string.shortcuts));
                        for (int id : new int[]{R.string.keep_site_controls, R.string.site_controls_entry,
                                R.string.site_controls_about, R.string.site_controls_history, R.string.qr_replace, R.string.menu_entry}) {
                            String title = strings.getString(id);
                            String summary = id == R.string.site_controls_entry
                                    ? strings.getString(R.string.site_controls_unavailable) : "";
                            View row = (View) prefs.toggle(group, title, summary, () -> true, checked -> {});
                            assertEquals(title, find(row, CompoundButton.class, v -> true).getContentDescription());
                            TextView label = find(row, TextView.class, v -> title.contentEquals(v.getText()));
                            assertNotNull(label);
                            int width = NativeUi.dp(theme, 280);
                            row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                            row.layout(0, 0, width, row.getMeasuredHeight());
                            int last = label.getLineCount() - 1;
                            assertTrue(last >= 0);
                            assertEquals(0, label.getLayout().getEllipsisCount(last));
                            assertEquals(title.length(), label.getLayout().getLineEnd(last));
                            assertTrue(label.getLayout().getLineBottom(last) <= label.getHeight());
                            if (!summary.isEmpty()) {
                                TextView detail = find(row, TextView.class, v -> summary.contentEquals(v.getText()));
                                assertNotNull(detail);
                                int end = detail.getLineCount() - 1;
                                assertEquals(0, detail.getLayout().getEllipsisCount(end));
                                assertEquals(summary.length(), detail.getLayout().getLineEnd(end));
                                assertTrue(detail.getLayout().getLineBottom(end) <= detail.getHeight());
                            }
                        }
                    }
                }
            } finally { ModuleStrings.initialize(null); }
        });
    }

    public void testCompatibilityRowUpdatesAndOpensHookDetails() throws Throwable {
        runTestOnUiThread(() -> {
            ModuleStrings.initialize(getInstrumentation().getTargetContext().getApplicationInfo());
            try {
                for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                    for (boolean dark : new boolean[]{false, true}) {
                        Context theme = narrowTheme(locale, dark);
                        Host activity = new Host(theme);
                        var pages = new ChromeSettingsPages(theme.getClassLoader(), null);
                        var page = pages.new Page(null, activity, ChromeSettingsPages.args("module"));
                        var routes = new java.util.ArrayList<String>();
                        var prefs = new NativePreferences(page, routes::add);
                        var update = prefs.compatibility(prefs.screen);
                        var row = find(prefs.contents, View.class, View::isClickable);
                        assertNotNull(row);
                        for (var state : ChromeCompatibility.Status.values()) {
                            update.accept(state);
                            TextView label = find(row, TextView.class, v -> theme.getString(state.label).contentEquals(v.getText()));
                            assertNotNull(label);
                            assertNotNull(label.getCompoundDrawablesRelative()[0]);
                            int width = NativeUi.dp(theme, 280);
                            row.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                            row.layout(0, 0, width, row.getMeasuredHeight());
                            assertTrue(row.getHeight() >= NativeUi.dp(theme, 48));
                            assertTrue(label.getLineCount() > 0);
                            assertEquals(0, label.getLayout().getEllipsisCount(label.getLineCount() - 1));
                        }
                        assertTrue(row.performClick());
                        assertEquals(java.util.List.of("hooks"), routes);
                    }
                }
            } finally { ModuleStrings.initialize(null); }
        });
    }

    private Context narrowTheme(Locale locale, boolean dark) {
        Configuration config = new Configuration();
        config.setLocale(locale);
        config.fontScale = 1.5f;
        config.uiMode = dark ? Configuration.UI_MODE_NIGHT_YES : Configuration.UI_MODE_NIGHT_NO;
        Context base = getInstrumentation().getTargetContext().createConfigurationContext(config);
        return new ContextThemeWrapper(base, dark ? android.R.style.Theme_Material
                : android.R.style.Theme_Material_Light);
    }

    public void testLongDialogTextFitsNarrowScreens() throws Throwable {
        runTestOnUiThread(() -> {
            for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE}) {
                for (boolean dark : new boolean[]{false, true}) {
                    Context theme = narrowTheme(locale, dark);
                    assertEquals(dark, NativeUi.dark(theme));
                    assertEquals(locale.equals(Locale.ENGLISH) ? "Match patterns (128)" : "匹配范围（128）",
                            theme.getString(R.string.match_patterns, 128));
                    String message = theme.getString(R.string.unsupported_declarations_script_will_not_run)
                            + "@require, @resource, @run-at, @grant, @connect";
                    TextView view = NativeUi.dialogBody(theme, message, false);
                    int width = NativeUi.dp(theme, 256);
                    view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    view.layout(0, 0, width, view.getMeasuredHeight());
                    int last = view.getLineCount() - 1;
                    assertTrue(last > 0);
                    assertEquals(message.length(), view.getLayout().getLineEnd(last));
                    assertEquals(0, view.getLayout().getEllipsisCount(last));
                }
            }
        });
    }
}
