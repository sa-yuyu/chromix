// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import static io.github.chromix.ui.ModuleStrings.string;

import android.app.Activity;
import android.content.Context;
import android.text.TextUtils;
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
            case "share_menu_id" -> Icon.SHARE;
            case "request_desktop_site_id" -> Icon.DESKTOP;
            case "preferences_id" -> Icon.SETTINGS;
            default -> Icon.MORE;
        };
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
            case "share_menu_id" -> R.string.bottom_bar_action_share;
            case "request_desktop_site_id" -> R.string.bottom_menu_label_desktop_site;
            case "preferences_id" -> R.string.settings;
            case "offline_page_id" -> R.string.bottom_menu_label_offline_download;
            case "new_tab_menu_id" -> R.string.bottom_bar_action_new_tab;
            case "new_incognito_tab_menu_id" -> R.string.bottom_menu_label_new_incognito_tab;
            case "add_to_group_menu_id" -> R.string.bottom_menu_label_add_to_group;
            case "quick_delete_menu_id" -> R.string.bottom_menu_label_quick_delete;
            case "info_menu_id" -> R.string.bottom_menu_label_site_controls;
            case "recent_tabs_menu_id" -> R.string.bottom_menu_label_recent_tabs;
            case "reload_menu_id" -> R.string.bottom_bar_action_reload;
            case "find_in_page_id" -> R.string.bottom_bar_action_find_in_page;
            case "reader_mode_menu_id" -> R.string.bottom_menu_label_reader_mode;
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

        private void render() {
            listContainer.removeAllViews();
            int total = order.size();
            for (int i = 0; i < total; i++) {
                final int index = i;
                String key = order.get(i);
                boolean shown = !hidden.contains(key);
                String title = labelForKey(key);

                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(NativeUi.dp(context, 56));
                row.setPaddingRelative(NativeUi.dp(context, 12), NativeUi.dp(context, 6),
                        NativeUi.dp(context, 12), NativeUi.dp(context, 6));
                row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), i, total));
                row.setClipToOutline(true);

                TextView titleView = new TextView(context);
                titleView.setText(title);
                titleView.setTextSize(15);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                titleView.setTextColor(NativeUi.color(context, android.R.attr.textColorPrimary));
                row.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

                int btnSize = NativeUi.dp(context, 48);
                Button up = ui.material.iconButton(context);
                NativeUi.centeredIcon(up, Icon.ARROW_UP);
                up.setContentDescription(String.format(string(context, R.string.bottom_menu_move_up), title));
                up.setEnabled(i > 0);
                up.setOnClickListener(v -> move(index, index - 1));
                row.addView(up, new LinearLayout.LayoutParams(btnSize, btnSize));

                Button down = ui.material.iconButton(context);
                NativeUi.centeredIcon(down, Icon.ARROW_DOWN);
                down.setContentDescription(String.format(string(context, R.string.bottom_menu_move_down), title));
                down.setEnabled(i < total - 1);
                down.setOnClickListener(v -> move(index, index + 1));
                row.addView(down, new LinearLayout.LayoutParams(btnSize, btnSize));

                CompoundButton toggle = ui.material.toggle(context);
                toggle.setChecked(shown);
                toggle.setContentDescription(String.format(string(context, R.string.bottom_menu_show_item), title));
                toggle.setOnCheckedChangeListener((button, checked) -> {
                    if (checked) hidden.remove(key);
                    else hidden.add(key);
                    if (!persist()) {
                        loadState();
                        render();
                    }
                });
                LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(-2, -2);
                toggleLp.setMarginStart(NativeUi.dp(context, 4));
                row.addView(toggle, toggleLp);

                LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) rowLp.topMargin = NativeUi.dp(context, 2);
                listContainer.addView(row, rowLp);
            }
        }

        private void move(int from, int to) {
            if (from < 0 || to < 0 || from >= order.size() || to >= order.size() || from == to) return;
            String moved = order.remove(from);
            order.add(to, moved);
            if (!persist()) loadState();
            render();
        }

        private String labelForKey(String key) {
            String known = titles.get(key);
            if (known != null && !known.isEmpty()) return known;
            int res = fallbackMenuLabelRes(key);
            return res != 0 ? string(context, res) : key;
        }
    }
}
