// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;

import android.app.Activity;
import android.content.Context;
import android.widget.ImageView;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.host.BottomBarStartup;
import io.github.chromix.script.BottomToolbarConfig;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.script.ScriptStore;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Settings and accessible menu-order editor for the custom bottom toolbar. */
final class BottomBarSettingsPage {
    static final String TOOLBAR_ROUTE = "bottom_toolbar_settings";
    static final String ADDRESS_ROUTE = "bottom_address_settings";
    static final String MENU_ORDER_ROUTE = "bottom_menu_order";

    private BottomBarSettingsPage() {}

    private static final List<String> KNOWN_MENU_KEYS = List.of(
            "offline_page_id",
            "reload_menu_id",
            "new_tab_menu_id",
            "new_incognito_tab_menu_id",
            "add_to_group_menu_id",
            "quick_delete_menu_id",
            "info_menu_id",
            "recent_tabs_menu_id",
            "find_in_page_id",
            "reader_mode_menu_id",
            "universal_install",
            "help_id",
            "back_menu_id",
            "forward_menu_id",
            "homepage_menu_id");

    static Icon fallbackMenuIcon(String key) {
        return switch (key) {
            case "all_bookmarks_menu_id" -> Icon.BOOKMARK;
            case "bookmark_this_page_id" -> Icon.STAR;
            case "open_history_menu_id" -> Icon.HISTORY;
            case "downloads_menu_id" -> Icon.DOWNLOAD;
            case "translate_id" -> Icon.TRANSLATE;
            case BottomToolbarConfig.SYNTHETIC_USERSCRIPTS -> Icon.SCRIPTS;
            case BottomToolbarConfig.SYNTHETIC_ADBLOCK -> Icon.AD_BLOCK;
            case BottomToolbarConfig.SYNTHETIC_EDIT -> Icon.EDIT;
            case "share_menu_id" -> Icon.SHARE;
            case "request_desktop_site_id" -> Icon.DESKTOP;
            case "preferences_id", BottomToolbarConfig.SYNTHETIC_SETTINGS -> Icon.SETTINGS;
            case "reload_menu_id" -> Icon.UPDATE;
            case "info_menu_id" -> Icon.GLOBE;
            case "ntp_customization_id" -> Icon.EDIT;
            case "reader_mode_menu_id" -> Icon.READER;
            case BottomToolbarConfig.READ_ALOUD -> Icon.READ_ALOUD;
            case "new_tab_menu_id" -> Icon.NEW_TAB;
            case "new_incognito_tab_menu_id" -> Icon.PRIVATE;
            case "add_to_group_menu_id" -> Icon.FOLDER;
            case "recent_tabs_menu_id" -> Icon.HISTORY;
            case "universal_install", "homepage_menu_id" -> Icon.HOME;
            case "back_menu_id" -> Icon.BACK;
            case "forward_menu_id" -> Icon.FORWARD;
            case "find_in_page_id" -> Icon.SEARCH;
            case "offline_page_id" -> Icon.DOWNLOAD;
            case "quick_delete_menu_id" -> Icon.DELETE;
            default -> Icon.MORE;
        };
    }

    // Resolve the same short label for the menu and its editor, even with a cached Chrome title.
    static String menuLabel(Context context, String stableKey, String hostTitle) {
        String key = BottomToolbarConfig.canonicalKey(stableKey);
        int res = switch (key) {
            case "reader_mode_menu_id" -> R.string.menu_reader;
            case "new_incognito_tab_menu_id" -> R.string.menu_private_tab;
            case "recent_tabs_menu_id" -> R.string.menu_recent_tabs;
            case "add_to_group_menu_id" -> R.string.menu_add_group;
            case "universal_install" -> R.string.menu_install;
            case "all_bookmarks_menu_id", "downloads_menu_id", "open_history_menu_id", "find_in_page_id",
                    "translate_id", "request_desktop_site_id", "offline_page_id", "new_tab_menu_id",
                    "quick_delete_menu_id", BottomToolbarConfig.READ_ALOUD -> fallbackMenuLabelRes(key);
            default -> 0;
        };
        return res == 0 ? hostTitle : string(context, res);
    }

    static int fallbackMenuLabelRes(String key) {
        return switch (key) {
            case "all_bookmarks_menu_id" -> R.string.bottom_bar_action_bookmarks;
            case "bookmark_this_page_id" -> R.string.bottom_menu_label_add_bookmark;
            case "open_history_menu_id" -> R.string.bottom_bar_action_history;
            case "downloads_menu_id" -> R.string.bottom_bar_action_downloads;
            case "translate_id" -> R.string.bottom_menu_label_translate;
            case BottomToolbarConfig.SYNTHETIC_USERSCRIPTS -> R.string.userscripts;
            case BottomToolbarConfig.SYNTHETIC_ADBLOCK -> R.string.adblock;
            case BottomToolbarConfig.SYNTHETIC_EDIT -> R.string.bottom_menu_edit_order;
            case "share_menu_id" -> R.string.bottom_bar_action_share;
            case "request_desktop_site_id" -> R.string.bottom_menu_label_desktop_site;
            case "preferences_id", BottomToolbarConfig.SYNTHETIC_SETTINGS -> R.string.settings;
            case "offline_page_id" -> R.string.bottom_menu_label_offline_download;
            case "new_tab_menu_id" -> R.string.bottom_bar_action_new_tab;
            case "new_incognito_tab_menu_id" -> R.string.bottom_menu_label_new_incognito_tab;
            case "add_to_group_menu_id" -> R.string.bottom_menu_label_add_to_group;
            case "quick_delete_menu_id" -> R.string.bottom_menu_label_quick_delete;
            case "info_menu_id" -> R.string.bottom_menu_label_site_controls;
            case "recent_tabs_menu_id" -> R.string.bottom_menu_label_recent_tabs;
            case "reload_menu_id" -> R.string.bottom_bar_action_reload;
            case "find_in_page_id" -> R.string.bottom_bar_action_find_in_page;
            case "ntp_customization_id" -> R.string.bottom_menu_customize_ntp;
            case "reader_mode_menu_id" -> R.string.bottom_menu_label_reader_mode;
            case BottomToolbarConfig.READ_ALOUD -> R.string.menu_read_aloud;
            case "universal_install" -> R.string.bottom_menu_label_install_app;
            case "help_id" -> R.string.bottom_menu_label_help;
            case "homepage_menu_id" -> R.string.bottom_bar_action_home;
            case "back_menu_id" -> R.string.bottom_bar_action_back;
            case "forward_menu_id" -> R.string.bottom_bar_action_forward;
            default -> 0;
        };
    }

    static String toolbarSummary(Context context, boolean enabled) {
        if (enabled && BottomBarStartup.awaitingCache()) return string(context, R.string.restart_chrome_to_apply);
        return "";
    }

    static Object entry(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs,
            Object group, boolean address) {
        ChromeFlag flag = address ? ChromeFlag.BOTTOM_ADDRESS_CUSTOM : ChromeFlag.BOTTOM_TOOLBAR_CUSTOM;
        return prefs.linkToggle(group, string(page.activity, address ? R.string.bottom_address : R.string.bottom_toolbar),
                "", () -> ui.pages.open(page.activity, address ? ADDRESS_ROUTE : TOOLBAR_ROUTE),
                () -> ui.store.chrome(flag), value -> setFlag(ui, page, flag, value));
    }

    private static void setFlag(NativeScriptUi ui, ChromeSettingsPages.Page page, ChromeFlag flag, boolean value) {
        ui.store.setChrome(flag, value);
        if (value) ChromeBottomBarHooks.install(ui);
        ChromeBottomBarHooks.refreshAll(ui);
        page.refresh.run();
    }

    private static Object toggle(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs,
            Object group, ChromeFlag flag, int title, int summary) {
        return prefs.toggle(group, string(page.activity, title), summary == 0 ? "" : string(page.activity, summary),
                () -> ui.store.chrome(flag), value -> setFlag(ui, page, flag, value));
    }

    static void buildAddressSettings(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs) {
        build(ui, page, prefs, true);
    }

    static void buildToolbarSettings(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs) {
        build(ui, page, prefs, false);
    }

    private static void build(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs,
            boolean address) {
        Activity activity = page.activity;
        ScriptStore store = ui.store;
        ChromeFlag masterFlag = address ? ChromeFlag.BOTTOM_ADDRESS_CUSTOM : ChromeFlag.BOTTOM_TOOLBAR_CUSTOM;
        ChromeFlag tabsFlag = address ? ChromeFlag.BOTTOM_ADDRESS_TABS : ChromeFlag.BOTTOM_TOOLBAR_TABS;
        ChromeFlag menuFlag = address ? ChromeFlag.BOTTOM_ADDRESS_MENU : ChromeFlag.BOTTOM_TOOLBAR_MENU;
        Object master = toggle(ui, page, prefs, prefs.screen, masterFlag,
                address ? R.string.bottom_address_custom : R.string.bottom_toolbar_custom,
                address ? R.string.bottom_address_custom_summary : 0);
        Object features = prefs.category(string(activity, R.string.features));
        Object input = address ? toggle(ui, page, prefs, features, ChromeFlag.BOTTOM_ADDRESS_INPUT,
                R.string.bottom_address_input, R.string.bottom_address_input_summary) : null;
        Object tabs = toggle(ui, page, prefs, features, tabsFlag, R.string.bottom_replace_tabs,
                address ? R.string.bottom_address_tabs_summary : 0);
        Object menu = toggle(ui, page, prefs, features, menuFlag, R.string.bottom_custom_menu, 0);
        Object order = prefs.link(features, string(activity, R.string.bottom_menu_order),
                string(activity, R.string.bottom_menu_shared_summary), MENU_ORDER_ROUTE);

        Runnable refreshTop = () -> {};
        if (!address) {
            Object top = prefs.category(string(activity, R.string.bottom_toolbar_top_group));
            Object back = toggle(ui, page, prefs, top, ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK,
                    R.string.bottom_toolbar_hide_top_back, 0);
            Object more = toggle(ui, page, prefs, top, ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU,
                    R.string.bottom_toolbar_hide_top_menu, 0);
            refreshTop = () -> {
                boolean enabled = store.chrome(masterFlag);
                prefs.checked(back, store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK));
                prefs.checked(more, store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU));
                prefs.enabled(back, enabled);
                prefs.enabled(more, enabled);
                int hint = enabled && BottomBarStartup.awaitingCache() ? R.string.restart_chrome_to_apply
                        : enabled && !ChromeBottomBarHooks.isNativeBottomBarEnabled(activity)
                                ? R.string.bottom_toolbar_enable_native_hint : R.string.bottom_toolbar_custom_summary;
                prefs.summary(master, string(activity, hint));
            };
        }
        Runnable toolbarOptions = refreshTop;
        page.refresh = () -> {
            boolean enabled = store.chrome(masterFlag);
            prefs.checked(master, enabled);
            if (input != null) {
                prefs.checked(input, store.chrome(ChromeFlag.BOTTOM_ADDRESS_INPUT));
                prefs.enabled(input, enabled);
            }
            prefs.checked(tabs, store.chrome(tabsFlag));
            prefs.checked(menu, store.chrome(menuFlag));
            prefs.enabled(tabs, enabled);
            prefs.enabled(menu, enabled);
            prefs.enabled(order, enabled && store.chrome(menuFlag));
            toolbarOptions.run();
        };
    }

    /** Standalone accessible menu ordering & visibility editor page. */
    static final class MenuOrderView {
        final View root;
        private final Activity activity;
        private final Context context;
        private final NativeScriptUi ui;
        private final LinearLayout listContainer;
        private final List<String> order = new ArrayList<>();
        private final Set<String> hidden = new LinkedHashSet<>();
        private final Map<String, String> titles = new LinkedHashMap<>();

        MenuOrderView(NativeScriptUi ui, ChromeSettingsPages.Page page) {
            this.ui = ui;
            this.activity = page.activity;
            this.context = NativeUi.settingsContext(activity);

            ScrollView scroll = new ScrollView(context);
            scroll.setFillViewport(true);
            scroll.setBackgroundColor(NativeUi.surface(context));
            scroll.setVerticalScrollbarPosition(View.SCROLLBAR_POSITION_RIGHT);
            scroll.setScrollBarStyle(View.SCROLLBARS_OUTSIDE_OVERLAY);

            LinearLayout contents = new LinearLayout(context);
            contents.setOrientation(LinearLayout.VERTICAL);
            scroll.addView(contents, new ScrollView.LayoutParams(-1, -2));

            listContainer = new LinearLayout(context);
            listContainer.setOrientation(LinearLayout.VERTICAL);
            contents.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));

            Button reset = ui.material.compactOutlinedButton(context);
            reset.setText(string(context, R.string.bottom_menu_reset_order));
            reset.setOnClickListener(v -> ui.confirm(activity, string(context, R.string.bottom_menu_reset_confirm),
                    null, string(context, R.string.restore), string(context, R.string.cancel), () -> {
                        try {
                            ui.store.saveBottomToolbarConfig(BottomToolbarConfig.defaults());
                            loadState();
                            render();
                        } catch (Exception failure) {
                            ui.toast(activity, string(context, R.string.could_not_save_settings));
                        }
                    }));
            LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, -2);
            resetLp.topMargin = NativeUi.dp(context, 16);
            resetLp.gravity = Gravity.CENTER_HORIZONTAL;
            contents.addView(reset, resetLp);

            root = NativeScriptUi.settingsFrame(context, scroll, (left, right) ->
                    contents.setPadding(left, NativeUi.dp(context, 12), right, NativeUi.dp(context, 24)));

            page.refresh = () -> {
                loadState();
                render();
            };
            loadState();
            render();
        }

        private void loadState() {
            BottomToolbarConfig cfg = ui.store.bottomToolbarConfig();
            hidden.clear();
            hidden.addAll(cfg.menuHidden());
            hidden.remove("preferences_id");
            if (!cfg.showSettingsTile()) hidden.add(BottomToolbarConfig.SYNTHETIC_SETTINGS);

            titles.clear();
            for (BottomToolbarConfig.CatalogEntry entry : ui.store.bottomMenuCatalog()) {
                titles.putIfAbsent(entry.key(), entry.title());
            }
            for (String key : BottomToolbarConfig.DEFAULT_MENU_ORDER) {
                int res = fallbackMenuLabelRes(key);
                if (res != 0) titles.putIfAbsent(key, string(context, res));
            }
            for (String key : KNOWN_MENU_KEYS) {
                int res = fallbackMenuLabelRes(key);
                if (res != 0) titles.putIfAbsent(key, string(context, res));
            }

            titles.put(BottomToolbarConfig.SYNTHETIC_SETTINGS, string(context, R.string.settings));
            titles.put(BottomToolbarConfig.SYNTHETIC_EDIT, string(context, R.string.bottom_menu_edit_order));
            order.clear();
            Set<String> seen = new LinkedHashSet<>();
            List<String> base = cfg.menuOrder().isEmpty() ? BottomToolbarConfig.DEFAULT_MENU_ORDER : cfg.menuOrder();
            for (String key : base) {
                String canon = BottomToolbarConfig.canonicalKey(key);
                if (!canon.isEmpty() && seen.add(canon)) order.add(canon);
            }
            for (String key : BottomToolbarConfig.DEFAULT_MENU_ORDER) {
                if (seen.add(key)) order.add(key);
            }
            for (String key : titles.keySet()) {
                if (seen.add(key)) order.add(key);
            }
            for (String key : hidden) {
                if (seen.add(key)) order.add(key);
            }
        }

        private boolean persist() {
            try {
                ui.store.saveBottomToolbarConfig(new BottomToolbarConfig(order, hidden));
                return true;
            } catch (Exception failure) {
                ui.toast(activity, string(context, R.string.could_not_save_settings));
                return false;
            }
        }

        private int dp(int value) { return NativeUi.dp(context, value); }

        private void render() { render(null, 0); }

        private void render(String focusKey, int direction) {
            listContainer.removeAllViews();
            var parts = new BottomToolbarConfig(order, hidden).editorSections();
            addGroup(R.string.menu_group_site, parts.header(), List.of(), focusKey, direction);
            addGroup(R.string.menu_group_quick, parts.quick(), parts.movable(), focusKey, direction);
            var pages = BottomToolbarConfig.toolPages(parts.tools());
            for (int i = 0; i < pages.size(); i++) {
                String title = pages.size() == 1 ? string(context, R.string.menu_group_tools)
                        : ModuleStrings.forHost(context).getString(R.string.menu_tools_page, i + 1, pages.size());
                addGroup(title, pages.get(i), parts.movable(), focusKey, direction);
            }
            addGroup(R.string.menu_group_hidden, parts.hidden(), List.of(), focusKey, direction);
        }

        private void addGroup(int label, List<String> keys, List<String> movable, String focusKey, int direction) {
            addGroup(string(context, label), keys, movable, focusKey, direction);
        }

        private void addGroup(String label, List<String> keys, List<String> movable, String focusKey, int direction) {
            if (keys.isEmpty()) return;
            TextView heading = new TextView(context);
            heading.setText(label);
            heading.setTextSize(14);
            heading.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
            heading.setTextColor(NativeUi.accent(context));
            heading.setAccessibilityHeading(true);
            heading.setPaddingRelative(dp(14), listContainer.getChildCount() == 0 ? dp(4) : dp(20), dp(14), dp(8));
            listContainer.addView(heading, new LinearLayout.LayoutParams(-1, -2));
            for (int i = 0; i < keys.size(); i++) {
                String key = keys.get(i);
                String title = labelForKey(key);
                LinearLayout row = new LinearLayout(context);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(60));
                row.setPaddingRelative(dp(14), dp(4), dp(10), dp(4));
                row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), i, keys.size()));
                row.setClipToOutline(true);
                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rowLp.topMargin = dp(2);
                listContainer.addView(row, rowLp);

                ImageView icon = new ImageView(context);
                icon.setImageDrawable(new ChromeUiIcon(context, fallbackMenuIcon(key), 22));
                icon.setColorFilter(NativeUi.color(context, android.R.attr.textColorSecondary));
                icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                row.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
                TextView name = new TextView(context);
                name.setText(title);
                name.setTextSize(15);
                name.setTextColor(NativeUi.color(context, android.R.attr.textColorPrimary));
                name.setPaddingRelative(dp(10), dp(6), dp(2), dp(6));
                row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                View focus = null;
                int index = movable.indexOf(key);
                if (index >= 0) {
                    Button up = moveButton(row, title, movable, index, -1);
                    Button down = moveButton(row, title, movable, index, 1);
                    if (direction != 0) {
                        focus = direction < 0 ? up : down;
                        if (!focus.isEnabled()) focus = direction < 0 ? down : up;
                    }
                }
                CompoundButton toggle = ui.material.toggle(context);
                toggle.setChecked(!hidden.contains(key));
                toggle.setContentDescription(ModuleStrings.forHost(context).getString(R.string.bottom_menu_show_item, title));
                toggle.setOnCheckedChangeListener((button, checked) -> {
                    if (checked) hidden.remove(key);
                    else hidden.add(key);
                    if (!persist()) loadState();
                    render(key, 0);
                });
                row.addView(toggle, new LinearLayout.LayoutParams(-2, dp(48)));
                if (key.equals(focusKey)) {
                    View target = focus == null ? toggle : focus;
                    target.post(() -> {
                        if (!target.isAttachedToWindow()) return;
                        if (!target.isInTouchMode()) target.requestFocus();
                        row.requestRectangleOnScreen(new android.graphics.Rect(0, 0, row.getWidth(), row.getHeight()));
                    });
                }
            }
        }

        private Button moveButton(LinearLayout row, String title, List<String> movable, int index, int step) {
            Button button = ui.material.iconButton(context);
            NativeUi.centeredIcon(button, step < 0 ? Icon.ARROW_UP : Icon.ARROW_DOWN);
            int description = step < 0 ? R.string.bottom_menu_move_up : R.string.bottom_menu_move_down;
            button.setContentDescription(ModuleStrings.forHost(context).getString(description, title));
            int next = index + step;
            button.setEnabled(next >= 0 && next < movable.size());
            button.setOnClickListener(v -> {
                String key = movable.get(index);
                // Swap visible neighbors without moving hidden or fixed entries in storage.
                java.util.Collections.swap(order, order.indexOf(key), order.indexOf(movable.get(next)));
                if (!persist()) loadState();
                render(key, step);
            });
            row.addView(button, new LinearLayout.LayoutParams(dp(48), dp(48)));
            return button;
        }

        private String labelForKey(String key) {
            String known = titles.get(key);
            if (known != null && !known.isEmpty()) return menuLabel(context, key, known);
            int res = fallbackMenuLabelRes(key);
            return res != 0 ? string(context, res) : key;
        }
    }
}
