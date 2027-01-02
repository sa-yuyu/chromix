// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.io.File;
import java.util.List;
import java.util.Set;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.*;

public final class ChromeDexBottomBarTest {
    private static final List<String> BOTTOM_BAR_KEYS = List.of(
            "address_regular_ntp", "address_toolbar_provider", "address_model_private", "address_model_url",
            "address_is_ntp", "address_optional", "address_button_spec", "address_identity_disc",
            "address_center", "address_url_view", "address_location_provider", "address_classification",
            "address_regular_context", "address_status_provider", "address_show_engine",
            "address_top_preference", "address_transition", "address_ntp_inline",
            "address_toolbar_manager", "address_controller", "address_reposition", "address_refresh_visuals",
            "address_top_inset", "address_controller_toolbar",
            "address_status_coordinator", "address_status_mediator",
            "address_suggestions_measure", "address_suggestions_touch", "address_suggestions_list",
            "address_suggestions_manager", "address_suggestions_reverse",
            "address_suggestions_divider", "address_suggestions_divider_height",
            "address_menu_show", "tabs_button_init", "tabs_animation_rects", "tabs_toolbar_swipe", "tabs_show_layout", "tabs_layout_manager",
            "tabs_pending", "tabs_reauth", "tabs_lock_enabled", "tabs_select", "tabs_group",
            "tabs_color_order", "tabs_color_item", "tabs_merge", "tabs_ungrouper", "tabs_ungroup", "tabs_remover",
            "tabs_close", "tabs_single", "tabs_multiple", "tabs_build", "tabs_close_group", "tabs_hide_groups",
            "bottom_bar_eligible", "bottom_bar_user_enabled", "bottom_bar_tablet", "bottom_bar_automotive",
            "bottom_bar_show_toggle", "app_menu_delegate_model_list", "bottom_bar_enabled", "bottom_bar_inflate",
            "bottom_bar_slot_container", "bottom_bar_set_slot_visible",
            "bottom_bar_apply_theme", "bottom_bar_ripple_factory",
            "bottom_bar_btn_tint", "bottom_bar_btn_child",
            "bottom_bar_host_attach", "bottom_bar_host_notify",
            "bottom_bar_host_coordinator", "bottom_bar_coord_view",
            "bottom_bar_iph_show",
            "toolbar_phone_show_back", "toolbar_phone_menu_ctrl",
            "toolbar_phone_update_menu", "menu_btn_set_visible",
            "location_bar_set_back_visible",
            "activity_tab_set",
            "tab_can_go_back", "tab_go_back", "tab_can_go_forward", "tab_go_forward",
            "menu_list_add_observer", "menu_list_remove_observer",
            "app_menu_item_extras",
            "menu_key_title_condensed", "menu_key_enabled", "menu_key_checkable",
            "menu_key_checked", "menu_key_icon_show_badge", "menu_key_icon_no_tint",
            "menu_key_additional_icons",
            "activity_root_ui", "root_ui_menu_coord", "menu_coord_delegate",
            "app_menu_delegate_dismiss", "app_menu_delegate_readaloud_pos", "app_menu_delegate_readaloud_added");

    @Test public void obsoleteBindingsAreNotPartOfTheHostCache() {
        var keys = java.util.Arrays.asList(ChromeDexIndex.KEYS);
        for (String key : java.util.List.of("bottom_bar_layout", "bottom_bar_btn_inflate",
                "app_menu_delegate_ctor", "download_home", "settings_save", "site_search_dialog_add_save",
                "status_icon_res_field", "omnibox_match_url")) assertFalse(key, keys.contains(key));
        assertTrue(keys.contains("app_menu_item_extras"));
        assertTrue(keys.contains("bottom_bar_apply_theme"));
    }

    @Test public void archivedChrome159ResolvesAllBottomBarEntriesWithoutFailure() throws Exception {
        File dir = new File("../chrome-apks/com.android.chrome/159.0.8154.112/815411204-arm64-v8a");
        if (!dir.isDirectory()) {
            dir = new File("chrome-apks/com.android.chrome/159.0.8154.112/815411204-arm64-v8a");
        }
        File base = new File(dir, "base.apk");
        File split = new File(dir, "split_chrome.apk");
        Assume.assumeTrue("Chrome 159 archive APKs not present", base.isFile() && split.isFile());

        ChromeDexIndex.Result result = ChromeDexIndex.scan(List.of(base, split));
        List<String> missing = new java.util.ArrayList<>();
        for (String key : BOTTOM_BAR_KEYS) {
            if (!result.members().containsKey(key)) {
                missing.add(key + ": " + result.failures().get(key));
            }
        }
        assertTrue("Missing bottom bar keys:\n" + String.join("\n", missing), missing.isEmpty());
        assertEquals("Loc3;", result.members().get("bottom_bar_enabled").owner());
        assertEquals("c", result.members().get("bottom_bar_enabled").name());
        assertTrue(result.members().get("bottom_bar_enabled").isStatic());
        var members = result.members();
        var add = members.get("menu_list_add_observer");
        var remove = members.get("menu_list_remove_observer");
        assertEquals(add.owner(), remove.owner());
        assertEquals(add.parameters(), remove.parameters());
        assertEquals("c", add.name());
        assertEquals("s", remove.name());
        var about = members.get("page_info_about_id");
        var history = members.get("page_info_history_id");
        assertNotNull(result.failures().get("page_info_about_id"), about);
        assertNotNull(result.failures().get("page_info_history_id"), history);
        assertEquals("Ltdj;", about.owner());
        assertEquals("Lhfj;", history.owner());
        assertTrue(about.isStatic() && history.isStatic());
        var placement = members.get("page_info_in_menu");
        assertNotNull(result.failures().get("page_info_in_menu"), placement);
        assertEquals("Ljn3;", placement.owner());
        assertEquals("b", placement.name());
        assertTrue(placement.isStatic());
        assertEquals("Z", placement.result());
        assertEquals(List.of(ChromeDexIndex.CONTEXT), placement.parameters());
        assertNotEquals(members.get("bottom_bar_tablet"), placement);
        var secure = members.get("page_info_secure_icon");
        assertNotNull(result.failures().get("page_info_secure_icon"), secure);
        assertEquals("Q0", secure.name());
        assertEquals(members.get("status_med_update").owner(), secure.owner());
        assertFalse(secure.isStatic());
        assertEquals("Z", secure.result());
        assertEquals("a0", members.get("address_toolbar_provider").name());
        assertEquals("isIncognito", members.get("address_model_private").name());
        assertEquals("k", members.get("address_model_url").name());
        assertEquals("Lseu;", members.get("address_is_ntp").owner());
        assertEquals("l", members.get("address_is_ntp").name());
        assertEquals("w0", members.get("address_optional").name());
        assertEquals("d", members.get("address_button_spec").name());
        assertEquals("s", members.get("address_identity_disc").name());
        assertEquals(ChromeDexBottomBar.LOCATION_BAR_PHONE, members.get("address_center").owner());
        assertEquals("R", members.get("address_center").name());
        assertEquals("t0", members.get("address_url_view").name());
        assertEquals("y0", members.get("address_location_provider").name());
        assertEquals("q", members.get("address_classification").name());
        assertEquals("Lfxi;", members.get("address_regular_context").owner());
        assertEquals("b", members.get("address_regular_context").name());
        assertEquals(members.get("status_med_update").owner(), members.get("address_status_provider").owner());
        assertEquals(members.get("address_location_provider").result(), members.get("address_status_provider").result());
        assertEquals("Ltdb;", members.get("status_fusebox_enabled").owner());
        assertEquals("a", members.get("status_fusebox_enabled").name());
        assertTrue(members.get("status_fusebox_enabled").isStatic());
        assertEquals("g", members.get("status_med_search_icon").name());
        assertEquals("Z", members.get("address_status_provider").name());
        assertEquals(members.get("status_med_update").owner(), members.get("address_show_engine").owner());
        assertEquals("j", members.get("address_show_engine").name());
        assertEquals("Z", members.get("address_show_engine").result());
        assertFalse(members.get("address_show_engine").isStatic());
        assertEquals(ChromeDexBottomBar.TOOLBAR_PHONE, members.get("address_regular_ntp").owner());
        assertEquals("R0", members.get("address_regular_ntp").name());
        assertEquals("onMeasure", members.get("address_suggestions_measure").name());
        assertEquals("onTouchEvent", members.get("address_suggestions_touch").name());
        assertEquals(members.get("address_suggestions_measure").owner(),
                members.get("address_suggestions_list").owner());
        assertEquals(members.get("address_suggestions_list").result(),
                members.get("address_suggestions_manager").owner());
        assertEquals("K1", members.get("address_suggestions_manager").name());
        assertEquals("Landroidx/recyclerview/widget/LinearLayoutManager;",
                members.get("address_suggestions_reverse").owner());
        assertEquals("t", members.get("address_suggestions_reverse").name());
        assertEquals("Z", members.get("address_suggestions_reverse").result());
        var divider = members.get("address_suggestions_divider");
        assertEquals("Lgvq;", divider.owner());
        assertEquals("Landroid/graphics/Canvas;", divider.parameters().get(0));
        assertEquals("Landroidx/recyclerview/widget/RecyclerView;", divider.parameters().get(1));
        assertEquals(divider.owner(), members.get("address_suggestions_divider_height").owner());
        assertEquals("I", members.get("address_suggestions_divider_height").result());
        assertEquals(members.get("address_controller").owner(), members.get("tabs_button_init").owner());
        assertFalse(members.get("tabs_button_init").isStatic());
        assertEquals("J2", members.get("address_toolbar_manager").name());
        assertEquals(members.get("address_toolbar_manager").result(), members.get("address_controller").owner());
        assertEquals("L2", members.get("address_controller").name());
        assertEquals(members.get("address_controller").result(), members.get("address_transition").owner());
        assertEquals(members.get("address_controller").result(), members.get("address_reposition").owner());
        assertEquals("f", members.get("address_reposition").name());
        assertEquals(List.of("Z"), members.get("address_reposition").parameters());
        var inset = members.get("address_top_inset");
        assertEquals(members.get("address_reposition").owner(), inset.owner());
        assertEquals("d", inset.name());
        assertEquals(List.of("I", "I", "Z"), inset.parameters());
        assertEquals("Z", inset.result());
        assertFalse(inset.isStatic());
        assertEquals(inset.owner(), members.get("address_controller_toolbar").owner());
        assertEquals("d0", members.get("address_controller_toolbar").name());
        assertEquals("Lpbt;", members.get("address_controller_toolbar").result());
        assertEquals("U", members.get("address_refresh_visuals").name());
        assertEquals(ChromeDexBottomBar.TOOLBAR_PHONE, members.get("address_refresh_visuals").owner());
        assertEquals(members.get("address_status_coordinator").result(), members.get("address_status_mediator").owner());
        assertEquals(members.get("status_med_update").owner(), members.get("address_status_mediator").result());
        var transition = members.get("address_transition");
        assertEquals("Lhet;", transition.owner());
        assertEquals("a", transition.name());
        assertTrue(transition.isStatic());
        assertEquals(List.of("Z", "Z", "Z", "Z", "Z", "Z", "Z", "Z", "I"), transition.parameters());
        assertEquals(transition.owner(), members.get("address_top_preference").owner());
        assertEquals("b", members.get("address_top_preference").name());
        assertEquals("Ld7i;", members.get("address_ntp_inline").owner());
        assertEquals("c", members.get("address_ntp_inline").name());
        assertEquals("Lww0;", members.get("address_menu_show").owner());
        assertEquals("a", members.get("address_menu_show").name());
        assertEquals("l", members.get("tabs_button_init").name());
        assertEquals("Landroid/view/View$OnClickListener;", members.get("tabs_button_init").parameters().get(3));
        var rects = members.get("tabs_animation_rects");
        assertTrue(rects.isStatic());
        assertEquals("Lt6i;", rects.owner());
        assertEquals("a", rects.name());
        assertEquals(List.of("I", "Z", "Landroid/graphics/Rect;", "Landroid/graphics/Rect;"), rects.parameters());
        assertEquals("Lwse;", members.get("tabs_toolbar_swipe").owner());
        assertEquals("r", members.get("tabs_toolbar_swipe").name());
        assertEquals("Lxse;", members.get("tabs_show_layout").owner());
        assertEquals("b", members.get("tabs_show_layout").name());
        assertEquals(ChromeDexIndex.TABBED, members.get("tabs_layout_manager").owner());
        assertEquals(members.get("tabs_show_layout").owner(), members.get("tabs_layout_manager").result());
        // In this archive g is hideTabGroups, f is allowUndo. Using the wrong one can delete saved groups.
        assertEquals(members.get("tabs_build").owner(), members.get("tabs_hide_groups").owner());
        assertEquals("g", members.get("tabs_hide_groups").name());
        assertTrue(members.get("tabs_hide_groups").isField());
        assertEquals("b", members.get("bottom_bar_eligible").name());
        assertEquals("d", members.get("bottom_bar_user_enabled").name());
        assertEquals("k", members.get("bottom_bar_show_toggle").name());
        assertNotEquals(members.get("bottom_bar_enabled"), members.get("bottom_bar_show_toggle"));
        assertEquals("Lorg/chromium/ui/base/DeviceFormFactor;", members.get("bottom_bar_tablet").owner());
        assertEquals("Lorg/chromium/base/DeviceInfo;", members.get("bottom_bar_automotive").owner());
        var modelList = members.get("app_menu_delegate_model_list");
        assertEquals("Lcy0;", modelList.owner());
        assertEquals("l", modelList.name());
        assertEquals(members.get("menu_build").result(), modelList.result());
        assertEquals("onFinishInflate", result.members().get("bottom_bar_inflate").name());
        assertEquals("Landroid/os/Bundle;", result.members().get("app_menu_item_extras").result());
        assertEquals(ChromeDexIndex.TAB, result.members().get("tab_can_go_back").owner());
        assertEquals("k", result.members().get("tab_can_go_back").name());
        assertEquals("c", result.members().get("tab_go_back").name());
        assertEquals("n", result.members().get("tab_can_go_forward").name());
        assertEquals("m", result.members().get("tab_go_forward").name());
        assertEquals(Set.copyOf(BOTTOM_BAR_KEYS).size(), BOTTOM_BAR_KEYS.size());
        assertTrue(Set.of(ChromeDexIndex.KEYS).containsAll(BOTTOM_BAR_KEYS));
    }
}
