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
            "bottom_bar_eligible", "bottom_bar_user_enabled", "bottom_bar_tablet", "bottom_bar_automotive",
            "bottom_bar_show_toggle", "app_menu_delegate_model_list", "bottom_bar_enabled", "bottom_bar_inflate", "bottom_bar_layout", "hub_toolbar_inflate",
            "bottom_bar_slot_container", "bottom_bar_set_slot_visible",
            "bottom_bar_apply_theme", "bottom_bar_ripple_factory",
            "bottom_bar_btn_tint", "bottom_bar_btn_inflate", "bottom_bar_btn_child",
            "bottom_bar_host_attach", "bottom_bar_host_notify",
            "bottom_bar_host_coordinator", "bottom_bar_coord_view",
            "bottom_bar_iph_show",
            "toolbar_phone_show_back", "toolbar_phone_menu_ctrl",
            "toolbar_phone_update_menu", "menu_btn_set_visible",
            "location_bar_set_back_visible",
            "activity_tab_set",
            "tab_can_go_back", "tab_go_back", "tab_can_go_forward", "tab_go_forward",
            "app_menu_delegate_ctor", "app_menu_item_extras",
            "menu_key_title_condensed", "menu_key_enabled", "menu_key_checkable",
            "menu_key_checked", "menu_key_icon_show_badge", "menu_key_icon_no_tint",
            "menu_key_additional_icons",
            "activity_root_ui", "root_ui_menu_coord", "menu_coord_delegate",
            "app_menu_delegate_dismiss", "app_menu_delegate_readaloud_pos", "app_menu_delegate_readaloud_added");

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
        assertEquals("onFinishInflate", members.get("hub_toolbar_inflate").name());
        assertEquals("Lorg/chromium/chrome/browser/hub/HubToolbarView;", members.get("hub_toolbar_inflate").owner());
        assertEquals("onFinishInflate", result.members().get("bottom_bar_inflate").name());
        assertEquals("<init>", result.members().get("app_menu_delegate_ctor").name());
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
