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
            "help_id");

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

    static String summary(Context context, boolean enabled) {
        if (BottomBarStartup.awaitingCache()) return string(context, R.string.bottom_toolbar_restart);
        return string(context, enabled ? R.string.enabled : R.string.off);
    }

    static void buildSettings(NativeScriptUi ui, ChromeSettingsPages.Page page, NativePreferences prefs) {
        Activity activity = page.activity;
        var strings = ModuleStrings.forHost(activity);
        ScriptStore store = ui.store;

        Object master = prefs.toggle(prefs.screen,
                strings.getString(R.string.bottom_toolbar_custom),
                strings.getString(R.string.bottom_toolbar_custom_summary),
                () -> store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM),
                value -> {
                    store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM, value);
                    if (value) ChromeBottomBarHooks.installIfNeeded(ui);
                    ChromeBottomBarHooks.refreshAll(ui);
                    page.refresh.run();
                });

        Object nativeHint = prefs.row(prefs.screen,
                strings.getString(BottomBarStartup.awaitingCache()
                        ? R.string.bottom_toolbar_restart : R.string.bottom_toolbar_enable_native_hint),
                "", null);

        Object topGroup = prefs.category(strings.getString(R.string.bottom_toolbar_top_group));
        Object hideBack = prefs.toggle(topGroup,
                strings.getString(R.string.bottom_toolbar_hide_top_back),
                strings.getString(R.string.bottom_toolbar_hide_top_back_summary),
                () -> store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK),
                value -> {
                    store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK, value);
                    ChromeBottomBarHooks.refreshAll(ui);
                    page.refresh.run();
                });
        Object hideMenu = prefs.toggle(topGroup,
                strings.getString(R.string.bottom_toolbar_hide_top_menu),
                strings.getString(R.string.bottom_toolbar_hide_top_menu_summary),
                () -> store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU),
                value -> {
                    store.setChrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU, value);
                    ChromeBottomBarHooks.refreshAll(ui);
                    page.refresh.run();
                });

        Object menuGroup = prefs.category(strings.getString(R.string.bottom_toolbar_menu_group));
        Object orderLink = prefs.link(menuGroup,
                strings.getString(R.string.bottom_menu_order),
                strings.getString(R.string.bottom_menu_order_summary),
                MENU_ORDER_ROUTE);
        page.refresh = () -> {
            boolean customOn = store.chrome(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM);

            prefs.checked(master, customOn);
            prefs.choiceVisible(nativeHint, BottomBarStartup.awaitingCache()
                    || !ChromeBottomBarHooks.isNativeBottomBarEnabled(activity));

            boolean hideBackOn = store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK);
            boolean hideMenuOn = store.chrome(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU);
            prefs.checked(hideBack, hideBackOn);
            prefs.enabled(hideBack, customOn);
            prefs.checked(hideMenu, hideMenuOn);
            prefs.enabled(hideMenu, customOn);
            prefs.enabled(orderLink, customOn);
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

            LinearLayout header = new LinearLayout(context);
            header.setOrientation(LinearLayout.HORIZONTAL);
            header.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(-1, -2);
            headerLp.bottomMargin = NativeUi.dp(context, 12);

            TextView hint = new TextView(context);
            hint.setText(string(context, R.string.bottom_menu_order_summary));
            hint.setTextSize(13);
            hint.setTextColor(NativeUi.color(context, android.R.attr.textColorSecondary));
            header.addView(hint, new LinearLayout.LayoutParams(0, -2, 1f));

            Button reset = ui.material.compactOutlinedButton(context);
            reset.setText(string(context, R.string.bottom_menu_reset_order));
            reset.setOnClickListener(v -> {
                try {
                    ui.store.saveBottomToolbarConfig(BottomToolbarConfig.defaults());
                    loadState();
                    render();
                } catch (Exception failure) {
                    ui.toast(activity, string(context, R.string.could_not_save_settings));
                }
            });
            LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(-2, -2);
            resetLp.setMarginStart(NativeUi.dp(context, 8));
            header.addView(reset, resetLp);
            contents.addView(header, headerLp);

            listContainer = new LinearLayout(context);
            listContainer.setOrientation(LinearLayout.VERTICAL);
            contents.addView(listContainer, new LinearLayout.LayoutParams(-1, -2));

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

        private void persist() {
            try {
                ui.store.saveBottomToolbarConfig(new BottomToolbarConfig(order, hidden));
            } catch (Exception failure) {
                ui.toast(activity, string(context, R.string.could_not_save_settings));
            }
        }

        private void render() {
            listContainer.removeAllViews();
            int visibleRank = 0;
            int total = order.size();
            for (int i = 0; i < total; i++) {
                final int index = i;
                String key = order.get(i);
                boolean inBar = BottomToolbarConfig.TOOLBAR_MENU_KEYS.contains(key);
                boolean shown = !inBar && !hidden.contains(key);
                String title = labelForKey(key);

                String subtitle = "";
                if (inBar) {
                    subtitle = string(context, R.string.bottom_menu_already_in_bar);
                } else if (shown && visibleRank < 10) {
                    subtitle = string(context, R.string.bottom_menu_page_one_badge);
                }
                if (shown) visibleRank++;

                LinearLayout row = new LinearLayout(context);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(NativeUi.dp(context, 56));
                row.setPaddingRelative(NativeUi.dp(context, 12), NativeUi.dp(context, 6),
                        NativeUi.dp(context, 12), NativeUi.dp(context, 6));
                row.setBackground(NativeUi.groupedItemShape(context, NativeUi.groupSurface(context), i, total));
                row.setClipToOutline(true);

                LinearLayout copy = new LinearLayout(context);
                copy.setOrientation(LinearLayout.VERTICAL);
                TextView titleView = new TextView(context);
                titleView.setText(title);
                titleView.setTextSize(15);
                titleView.setSingleLine(true);
                titleView.setEllipsize(TextUtils.TruncateAt.END);
                titleView.setTextColor(inBar
                        ? NativeUi.color(context, android.R.attr.textColorSecondary)
                        : NativeUi.color(context, android.R.attr.textColorPrimary));
                copy.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

                if (!subtitle.isEmpty()) {
                    TextView subView = new TextView(context);
                    subView.setText(subtitle);
                    subView.setTextSize(12);
                    subView.setTextColor(inBar ? NativeUi.warning(context) : NativeUi.accent(context));
                    copy.addView(subView, new LinearLayout.LayoutParams(-1, -2));
                }
                row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1f));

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
                toggle.setEnabled(!inBar);
                toggle.setContentDescription(String.format(string(context, R.string.bottom_menu_show_item), title));
                if (!inBar) {
                    toggle.setOnCheckedChangeListener((button, checked) -> {
                        if (checked) hidden.remove(key);
                        else hidden.add(key);
                        persist();
                        render();
                    });
                }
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
            persist();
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
