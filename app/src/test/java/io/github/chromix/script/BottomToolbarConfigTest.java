// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public final class BottomToolbarConfigTest {
    private static final List<String> REGULAR_PAGE_LIVE = List.of(
            "back_menu_id", "forward_menu_id", "bookmark_this_page_id", "offline_page_id",
            "info_menu_id", "reload_menu_id", "new_tab_menu_id", "new_incognito_tab_menu_id",
            "homepage_menu_id", "open_history_menu_id", "quick_delete_menu_id",
            "downloads_menu_id", "all_bookmarks_menu_id", "recent_tabs_menu_id",
            "share_menu_id", "find_in_page_id", "translate_id",
            "request_desktop_site_id", "preferences_id",
            BottomToolbarConfig.SYNTHETIC_USERSCRIPTS,
            BottomToolbarConfig.SYNTHETIC_ADBLOCK);

    @Test public void bottomBarMastersDefaultOffAndAllChildrenDefaultOn() {
        assertFalse(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM.defaultValue);
        assertFalse(ChromeFlag.BOTTOM_ADDRESS_CUSTOM.defaultValue);
        for (ChromeFlag flag : new ChromeFlag[]{
                ChromeFlag.BOTTOM_TOOLBAR_TABS, ChromeFlag.BOTTOM_TOOLBAR_MENU,
                ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK, ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU,
                ChromeFlag.BOTTOM_ADDRESS_INPUT, ChromeFlag.BOTTOM_ADDRESS_TABS, ChromeFlag.BOTTOM_ADDRESS_MENU}) {
            assertTrue(flag.name(), flag.defaultValue);
        }
    }

    @Test public void cardsNeverConsumeToolSlotsOrAppearAmongHiddenTools() {
        var order = List.of("one", BottomToolbarConfig.SYNTHETIC_ADBLOCK, "two",
                BottomToolbarConfig.SYNTHETIC_USERSCRIPTS, "three");
        for (var hidden : List.of(Set.<String>of(), Set.of(BottomToolbarConfig.SYNTHETIC_USERSCRIPTS),
                Set.of(BottomToolbarConfig.SYNTHETIC_ADBLOCK), Set.of(BottomToolbarConfig.SYNTHETIC_USERSCRIPTS,
                        BottomToolbarConfig.SYNTHETIC_ADBLOCK))) {
            var editor = new BottomToolbarConfig(order, hidden).editorSections();
            assertEquals(List.of("one", "two", "three"), editor.tools());
            assertTrue(editor.hidden().isEmpty());
            assertEquals(List.of("chromix_userscripts", "chromix_adblock"), editor.cards());
            var live = BottomToolbarConfig.sections(BottomToolbarConfig.mergeMenuItems(
                    order, key -> key, order, hidden), key -> key);
            assertEquals(editor.tools(), live.tools());
            assertEquals(editor.cards().stream().filter(key -> !hidden.contains(key)).toList(), live.cards());
        }
    }

    @Test public void editorUsesMenuBoundariesWithoutCountingHiddenOrFixedActions() throws Exception {
        var order = new java.util.ArrayList<>(BottomToolbarConfig.DEFAULT_MENU_ORDER);
        order.add("help_id");
        var hidden = Set.of("downloads_menu_id", "share_menu_id", "preferences_id", "help_id");
        var config = new BottomToolbarConfig(order, hidden);
        var parts = config.editorSections();
        assertEquals(List.of("info_menu_id", "bookmark_this_page_id", "share_menu_id", "reload_menu_id"), parts.header());
        assertFalse(parts.tools().contains("preferences_id"));
        assertFalse(parts.hidden().contains("preferences_id"));
        assertEquals(List.of("downloads_menu_id", "help_id"), parts.hidden());
        var pages = BottomToolbarConfig.toolPages(parts.tools());
        assertEquals(List.of(8, 8, 1), pages.stream().map(List::size).toList());
        assertEquals("quick_delete_menu_id", pages.get(0).get(7));
        assertEquals("recent_tabs_menu_id", pages.get(1).get(0));
        java.util.Collections.swap(order, order.indexOf(parts.tools().get(7)), order.indexOf(parts.tools().get(8)));
        var restored = BottomToolbarConfig.fromStorage(new BottomToolbarConfig(order, hidden).toJson().toString());
        var moved = restored.editorSections();
        assertEquals("recent_tabs_menu_id", moved.tools().get(7));
        assertEquals("quick_delete_menu_id", moved.tools().get(8));
        assertEquals(parts.hidden(), moved.hidden());
        assertEquals(moved.tools(), BottomToolbarConfig.sections(BottomToolbarConfig.mergeMenuItems(
                order, key -> key, restored.menuOrder(), restored.menuHidden()), key -> key).tools());
        var empty = new BottomToolbarConfig(order, Set.copyOf(order)).editorSections();
        assertTrue(empty.tools().isEmpty());
        assertEquals(order.size() - 7, empty.hidden().size());
    }

    @Test public void builtInLayoutKeepsCardsSeparateOnResetAndRestore() throws Exception {
        var defaults = BottomToolbarConfig.defaults();
        var restored = BottomToolbarConfig.fromStorage(defaults.toJson().toString());
        for (var config : List.of(defaults, BottomToolbarConfig.fromStorage(""), restored)) {
            var merged = BottomToolbarConfig.mergeMenuItemsWithPlaceholders(
                    List.of("future_menu_id", "offline_page_id", "readaloud_menu_id"), key -> key,
                    config.menuOrder(), config.menuHidden(), key -> key);
            var sections = BottomToolbarConfig.sections(merged, key -> key);
            assertEquals(List.of("chromix_userscripts", "chromix_adblock"), sections.cards());
            var pages = BottomToolbarConfig.toolPages(sections.tools());
            assertEquals(List.of("all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id",
                    "find_in_page_id", "request_desktop_site_id", "translate_id", "reader_mode_menu_id",
                    "universal_install"), pages.get(0));
            assertEquals(List.of("quick_delete_menu_id", "recent_tabs_menu_id", "new_incognito_tab_menu_id",
                    "new_tab_menu_id", "offline_page_id", "add_to_group_menu_id", "ntp_customization_id",
                    "readaloud_menu_id"), pages.get(1));
            assertEquals(List.of("chromix_settings", "chromix_edit_menu", "future_menu_id"), pages.get(2));
            assertEquals(5, sections.fixed().size());
        }
    }

    @Test public void visibleSectionsKeepHostActionsSeparateAndNeverRepeatItems() {
        List<String> merged = BottomToolbarConfig.mergeMenuItems(
                REGULAR_PAGE_LIVE, s -> s, List.of(), BottomToolbarConfig.defaults().menuHidden());
        var parts = BottomToolbarConfig.sections(merged, key -> key);
        assertEquals(Set.of("info_menu_id", "bookmark_this_page_id", "share_menu_id", "reload_menu_id",
                "preferences_id"), parts.fixed().keySet());
        assertEquals(List.of("chromix_userscripts", "chromix_adblock"), parts.cards());
        var pages = BottomToolbarConfig.toolPages(parts.tools());
        assertEquals(List.of("all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id",
                "find_in_page_id", "request_desktop_site_id", "translate_id", "quick_delete_menu_id",
                "recent_tabs_menu_id"), pages.get(0));
        assertEquals(List.of("new_incognito_tab_menu_id", "new_tab_menu_id", "offline_page_id"), pages.get(1));
        assertFalse(merged.contains("back_menu_id"));
        assertFalse(merged.contains("forward_menu_id"));
        assertFalse(merged.contains("homepage_menu_id"));
    }

    @Test public void toolPagesKeepEightItemsInOrderUntilTheLastPage() {
        for (int n = 0; n <= BottomToolbarConfig.MAX_KEYS; n++) {
            var items = java.util.stream.IntStream.range(0, n).boxed().toList();
            var pages = BottomToolbarConfig.toolPages(items);
            assertEquals((n + 7) / 8, pages.size());
            assertEquals(items, pages.stream().flatMap(List::stream).toList());
            for (int i = 0; i < pages.size(); i++) assertEquals(Math.min(8, n - 8 * i), pages.get(i).size());
            if (n == 13) assertEquals(List.of(8, 5), pages.stream().map(List::size).toList());
        }
    }

    @Test public void settingsTileDefaultAndLegacyFooterVisibilityAreIndependent() throws Exception {
        String tile = BottomToolbarConfig.SYNTHETIC_SETTINGS;
        assertTrue(BottomToolbarConfig.defaults().showSettingsTile());
        var legacy = new BottomToolbarConfig(List.of("settings_menu_id"), Set.of("preferences_id"));
        assertFalse(legacy.showSettingsTile());
        assertTrue(legacy.editorSections().hidden().isEmpty());
        for (boolean visible : new boolean[]{false, true}) {
            var config = new BottomToolbarConfig(List.of("preferences_id", tile),
                    visible ? Set.of("preferences_id") : Set.of(tile));
            var restored = BottomToolbarConfig.fromStorage(config.toJson().toString());
            assertEquals(visible, restored.showSettingsTile());
            assertEquals(visible ? List.of(tile) : List.of(), restored.editorSections().tools());
            assertEquals(visible ? List.of() : List.of(tile), restored.editorSections().hidden());
        }
    }

    @Test public void editPositionAndVisibilitySurviveRestore() throws Exception {
        String edit = BottomToolbarConfig.SYNTHETIC_EDIT;
        for (boolean hide : new boolean[]{true, false}) {
            var config = new BottomToolbarConfig(List.of(edit, "new_tab_menu_id"), hide ? Set.of(edit) : Set.of());
            var restored = BottomToolbarConfig.fromStorage(config.toJson().toString());
            assertEquals(config, restored);
            assertEquals(hide ? List.of("new_tab_menu_id") : config.menuOrder(), restored.editorSections().tools());
        }
    }

    @Test public void legacySlotsAreIgnoredAndDroppedWithoutLosingMenuPreferences() throws Exception {
        JSONObject legacy = new JSONObject()
                .put("bottomToolbarSlots", new JSONArray(List.of("share", "settings", "none", "new_tab", "none")))
                .put("bottomMenuOrder", new JSONArray(List.of("share_menu_id", "preferences_id", "back_menu_id")))
                .put("bottomMenuHidden", new JSONArray(List.of("translate_id")));
        BottomToolbarConfig config = BottomToolbarConfig.fromStorage(legacy.toString());
        assertFalse(config.toJson().has("bottomToolbarSlots"));
        assertEquals(config, BottomToolbarConfig.fromStorage(config.toJson().toString()));
        List<String> merged = BottomToolbarConfig.mergeMenuItems(
                REGULAR_PAGE_LIVE, s -> s, config.menuOrder(), config.menuHidden());
        assertEquals(List.of("share_menu_id", "preferences_id"), merged.subList(0, 2));
        assertFalse(merged.contains("translate_id"));
        assertFalse(merged.contains("back_menu_id"));
        assertTrue(merged.contains("new_tab_menu_id"));
    }

    @Test public void defaultHiddenActionsCanBeEnabledAndStayEnabledAfterRestore() throws Exception {
        List<String> actions = List.of("back_menu_id", "forward_menu_id", "homepage_menu_id", "help_id");
        assertEquals(Set.copyOf(actions), BottomToolbarConfig.defaults().menuHidden());
        BottomToolbarConfig legacy = BottomToolbarConfig.fromStorage(
                new JSONObject().put("bottomMenuHidden", new JSONArray()).toString());
        assertEquals(BottomToolbarConfig.defaults(), legacy);
        for (int mask = 0; mask < 16; mask++) {
            var hidden = new java.util.LinkedHashSet<String>();
            for (int i = 0; i < actions.size(); i++) if ((mask & (1 << i)) != 0) hidden.add(actions.get(i));
            BottomToolbarConfig config = new BottomToolbarConfig(actions, hidden);
            JSONObject data = config.toJson().put("disableWebRtc", false);
            assertEquals(config, BottomToolbarConfig.fromStorage(data.toString()));
            assertEquals(hidden, ChromeBackup.parse(data).bottomMenuHidden());
            assertEquals(actions.stream().filter(key -> !hidden.contains(key)).toList(),
                    BottomToolbarConfig.mergeMenuItems(actions, key -> key, config.menuOrder(), config.menuHidden()));
        }
    }

    @Test public void duplicateAliasesCanonicalizeToSingleEntry() {
        List<String> live = List.of(
                "bookmark_this_page_id", "bookmark_this_page_menu_id",
                "request_desktop_site_check_id", "request_desktop_site_id",
                "auto_dark_web_contents_id", "auto_dark_web_contents_check_id");
        List<String> merged = BottomToolbarConfig.mergeMenuItems(
                live, s -> s, List.of(), Set.of());
        var sections = BottomToolbarConfig.sections(merged, s -> s);
        assertEquals(3, merged.size());
        assertEquals(Set.of("bookmark_this_page_id"), sections.fixed().keySet());
        assertEquals(List.of("request_desktop_site_id", "auto_dark_web_contents_id"),
                sections.tools().stream().map(BottomToolbarConfig::canonicalKey).toList());
        assertEquals("bookmark_this_page_id", BottomToolbarConfig.canonicalKey("bookmark_this_page_menu_id"));
        assertEquals("request_desktop_site_id", BottomToolbarConfig.canonicalKey("request_desktop_site_check_id"));
        assertEquals("auto_dark_web_contents_id", BottomToolbarConfig.canonicalKey("auto_dark_web_contents_check_id"));
        assertEquals("preferences_id", BottomToolbarConfig.canonicalKey("settings_menu_id"));
    }

    @Test public void missingItemsSkipWithoutHolesAndHiddenItemsStayExcluded() {
        List<String> ntpLive = List.of("all_bookmarks_menu_id", "open_history_menu_id",
                "downloads_menu_id", "preferences_id", "new_tab_menu_id", "recent_tabs_menu_id");
        List<String> merged = BottomToolbarConfig.mergeMenuItems(
                ntpLive, s -> s, List.of(), Set.of("downloads_menu_id"));
        assertEquals(List.of("all_bookmarks_menu_id", "open_history_menu_id",
                "recent_tabs_menu_id", "new_tab_menu_id", "preferences_id"), merged);
    }

    @Test public void placeholdersKeepExactPageOneOrderWithoutOverridingHiddenItems() {
        List<String> ntpLive = List.of(
                "all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id",
                BottomToolbarConfig.SYNTHETIC_USERSCRIPTS, BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                "preferences_id", "new_tab_menu_id", "recent_tabs_menu_id");
        List<String> merged = BottomToolbarConfig.mergeMenuItemsWithPlaceholders(
                ntpLive, s -> s, List.of(), Set.of(),
                key -> BottomToolbarConfig.DEFAULT_MENU_KEY_SET.contains(key) ? "placeholder:" + key : null);
        int defaults = BottomToolbarConfig.DEFAULT_MENU_ORDER.size();
        assertTrue(merged.contains("placeholder:readaloud_menu_id"));
        assertEquals(BottomToolbarConfig.DEFAULT_MENU_ORDER, merged.subList(0, defaults).stream()
                .map(item -> item.replace("placeholder:", "")).toList());
        assertEquals(defaults, merged.size());
        assertTrue(merged.containsAll(ntpLive));

        List<String> filtered = BottomToolbarConfig.mergeMenuItemsWithPlaceholders(
                ntpLive, s -> s, List.of(), Set.of("translate_id", "share_menu_id"),
                key -> BottomToolbarConfig.DEFAULT_MENU_KEY_SET.contains(key) ? "placeholder:" + key : null);
        assertFalse(filtered.contains("share_menu_id"));
        assertFalse(filtered.contains("placeholder:share_menu_id"));
        assertFalse(filtered.contains("translate_id"));
        assertFalse(filtered.contains("placeholder:translate_id"));
        assertTrue(filtered.contains("placeholder:bookmark_this_page_id"));
        assertTrue(filtered.contains("placeholder:request_desktop_site_id"));
    }

    @Test public void sectionsHonorHiddenHeaderAliasesAndUserOrderEvenWhenEmpty() {
        var merged = BottomToolbarConfig.mergeMenuItems(List.of("settings_menu_id", "info_menu_id",
                "bookmark_this_page_menu_id", "open_history_menu_id", "downloads_menu_id"), s -> s,
                List.of("downloads_menu_id", "preferences_id"), Set.of("bookmark_this_page_id", "info_menu_id"));
        var parts = BottomToolbarConfig.sections(merged, s -> s);
        assertEquals(Map.of("preferences_id", "settings_menu_id"), parts.fixed());
        assertEquals(List.of("downloads_menu_id", "open_history_menu_id"), parts.tools());
        assertTrue(parts.cards().isEmpty());
        assertEquals(List.of(parts.tools()), BottomToolbarConfig.toolPages(parts.tools()));
        assertTrue(BottomToolbarConfig.sections(List.<String>of(), key -> key).tools().isEmpty());
    }

    @Test public void bottomBarFeaturesAreOptInAndBackedUpSeparately() throws Exception {
        ChromeFlag[] flags = { ChromeFlag.BOTTOM_TOOLBAR_TABS, ChromeFlag.BOTTOM_TOOLBAR_MENU,
                ChromeFlag.BOTTOM_ADDRESS_TABS, ChromeFlag.BOTTOM_ADDRESS_MENU, ChromeFlag.BOTTOM_ADDRESS_INPUT };
        JSONObject data = new JSONObject().put("disableWebRtc", false)
                .put("bottomToolbarCustom", true).put("bottomAddressCustom", true);
        for (ChromeFlag flag : flags) {
            assertTrue(flag.defaultValue);
            assertFalse(ChromeBackup.parse(data).flags().containsKey(flag));
        }
        for (int mask = 0; mask < (1 << flags.length); mask++) {
            for (int i = 0; i < flags.length; i++) data.put(flags[i].field, (mask & (1 << i)) != 0);
            ChromeBackup backup = ChromeBackup.parse(data);
            for (int i = 0; i < flags.length; i++) {
                assertEquals(Boolean.valueOf((mask & (1 << i)) != 0), backup.flags().get(flags[i]));
            }
        }
    }

    @Test public void backupPreservesOldBackupsAndRejectsMalformedBottomToolbarData() throws Exception {
        JSONObject old = new JSONObject().put("disableWebRtc", false);
        ChromeBackup parsedOld = ChromeBackup.parse(old);
        assertNull(parsedOld.bottomMenuOrder());
        assertNull(parsedOld.bottomMenuHidden());
        assertFalse(parsedOld.flags().containsKey(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM));
        assertFalse(parsedOld.flags().containsKey(ChromeFlag.BOTTOM_ADDRESS_CUSTOM));
        assertFalse(parsedOld.flags().containsKey(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK));
        assertFalse(parsedOld.flags().containsKey(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU));

        JSONObject valid = new JSONObject()
                .put("disableWebRtc", false)
                .put("bottomToolbarCustom", true)
                .put("bottomAddressCustom", false)
                .put("bottomToolbarHideTopBack", true)
                .put("bottomToolbarHideTopMenu", false)
                .put("bottomToolbarSlots", new JSONArray(List.of("back", "forward", "home", "tab_switcher", "menu")))
                .put("bottomMenuOrder", new JSONArray(List.of("preferences_id", "share_menu_id")))
                .put("bottomMenuHidden", new JSONArray(List.of("bookmark_this_page_menu_id")));
        ChromeBackup parsed = ChromeBackup.parse(valid);
        assertEquals(Boolean.TRUE, parsed.flags().get(ChromeFlag.BOTTOM_TOOLBAR_CUSTOM));
        assertEquals(Boolean.FALSE, parsed.flags().get(ChromeFlag.BOTTOM_ADDRESS_CUSTOM));
        assertEquals(Boolean.TRUE, parsed.flags().get(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_BACK));
        assertEquals(Boolean.FALSE, parsed.flags().get(ChromeFlag.BOTTOM_TOOLBAR_HIDE_TOP_MENU));
        assertEquals(List.of("preferences_id", "share_menu_id"), parsed.bottomMenuOrder());
        assertEquals(Set.of("bookmark_this_page_id", "back_menu_id", "forward_menu_id",
                "homepage_menu_id", "help_id"), parsed.bottomMenuHidden());

        assertEquals(parsed, ChromeBackup.parse(valid.put("bottomToolbarSlots", "obsolete")));
        valid.remove("bottomToolbarSlots");
        assertEquals(parsed, ChromeBackup.parse(valid));
        assertThrows(IllegalArgumentException.class, () -> ChromeBackup.parse(
                new JSONObject().put("disableWebRtc", false)
                        .put("bottomMenuOrder", "not-array")));
        assertThrows(IllegalArgumentException.class, () -> ChromeBackup.parse(
                new JSONObject().put("disableWebRtc", false)
                        .put("bottomMenuHidden", new JSONArray().put(42))));
    }

    @Test public void storageAndCatalogHelpersSanitizeAndRoundTrip() throws Exception {
        BottomToolbarConfig config = new BottomToolbarConfig(
                List.of("settings_menu_id", "bookmark_this_page_menu_id"), Set.of("translate_id"));
        BottomToolbarConfig restored = BottomToolbarConfig.fromStorage(config.toJson().toString());
        assertEquals(List.of("preferences_id", "bookmark_this_page_id"), restored.menuOrder());
        assertEquals(Set.of("translate_id"), restored.menuHidden());
        assertEquals(BottomToolbarConfig.defaults(), BottomToolbarConfig.fromStorage("{broken"));

        String encoded = BottomToolbarConfig.encodeCatalog(Map.of(
                "bookmark_this_page_menu_id", "  Add\nBookmark  ",
                "bad", ""));
        List<BottomToolbarConfig.CatalogEntry> parsed = BottomToolbarConfig.parseCatalog(encoded);
        assertEquals(1, parsed.size());
        assertEquals("bookmark_this_page_id", parsed.get(0).key());
        assertEquals("Add Bookmark", parsed.get(0).title());
    }
}
