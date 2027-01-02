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

    @Test public void defaultPageOneShowsExactTenPriorityItemsWithoutToolbarDuplicates() {
        List<String> merged = BottomToolbarConfig.mergeMenuItems(
                REGULAR_PAGE_LIVE, s -> s, List.of(), BottomToolbarConfig.defaults().menuHidden());
        assertEquals(List.of("bookmark_this_page_id", "all_bookmarks_menu_id"), merged.subList(0, 2));
        assertEquals(BottomToolbarConfig.DEFAULT_MENU_ORDER, merged.subList(0, 10));
        assertFalse(merged.contains("back_menu_id"));
        assertFalse(merged.contains("forward_menu_id"));
        assertFalse(merged.contains("homepage_menu_id"));
        assertTrue(merged.subList(10, merged.size()).contains("offline_page_id"));
        assertTrue(merged.subList(10, merged.size()).contains("reload_menu_id"));
        assertTrue(merged.subList(10, merged.size()).contains("new_tab_menu_id"));
        assertTrue(merged.subList(10, merged.size()).contains("find_in_page_id"));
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
        assertEquals(List.of("bookmark_this_page_id", "request_desktop_site_id", "auto_dark_web_contents_id"),
                merged.stream().map(BottomToolbarConfig::canonicalKey).toList());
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
        assertEquals(List.of("all_bookmarks_menu_id", "open_history_menu_id", "preferences_id",
                "new_tab_menu_id", "recent_tabs_menu_id"), merged);
    }

    @Test public void placeholdersKeepExactPageOneOrderWithoutOverridingHiddenItems() {
        List<String> ntpLive = List.of(
                "all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id",
                BottomToolbarConfig.SYNTHETIC_USERSCRIPTS, BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                "preferences_id", "new_tab_menu_id", "recent_tabs_menu_id");
        List<String> merged = BottomToolbarConfig.mergeMenuItemsWithPlaceholders(
                ntpLive, s -> s, List.of(), Set.of(),
                key -> BottomToolbarConfig.DEFAULT_MENU_KEY_SET.contains(key) ? "placeholder:" + key : null);
        assertEquals(List.of(
                "placeholder:bookmark_this_page_id",
                "all_bookmarks_menu_id",
                "open_history_menu_id",
                "downloads_menu_id",
                "placeholder:translate_id",
                BottomToolbarConfig.SYNTHETIC_USERSCRIPTS,
                BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                "placeholder:share_menu_id",
                "placeholder:request_desktop_site_id",
                "preferences_id",
                "new_tab_menu_id",
                "recent_tabs_menu_id"), merged);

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

    @Test public void gridColumnsAndPaginationAdaptForNarrowAndLargeFont() {
        assertEquals(5, BottomToolbarConfig.gridColumns(360f, 1.0f));
        assertEquals(5, BottomToolbarConfig.gridColumns(411f, 1.29f));
        assertEquals(4, BottomToolbarConfig.gridColumns(339f, 1.0f));
        assertEquals(4, BottomToolbarConfig.gridColumns(411f, 1.3f));
        List<List<String>> pages = BottomToolbarConfig.paginate(REGULAR_PAGE_LIVE, 5);
        assertEquals(3, pages.size());
        assertEquals(10, pages.get(0).size());
        assertEquals(10, pages.get(1).size());
        assertEquals(1, pages.get(2).size());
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
