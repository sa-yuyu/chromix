// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/** Dependencies that are checked lazily by the feature and may never throw during registration. */
final class HookDependencies {
    private HookDependencies() {}

    static final List<String> IDS = List.of("omnibox_engine_bar", "omnibox_site_search_add",
            "omnibox_site_search_flag", "menu_build", "bottom_bar_layout");

    static void check(String id, Predicate<String> has, Set<String> required, Set<String> optional) {
        switch (id) {
            case "omnibox_engine_bar" -> {
                missing(has, required, "turl_factory_get", "turl_service_native_ptr",
                        "turl_service_is_loaded", "turl_service_default", "turl_keyword");
                // Categorized lists have a functional but less selective get-all fallback.
                missing(has, has.test("turl_jni_get_all") ? optional : required,
                        "site_search_cat_create", "site_search_cat_list", "site_search_jni_ptr_get");
                missing(has, optional, "turl_service_run_loaded", "turl_short_name", "turl_prepopulated",
                        "turl_service_observer_add", "turl_service_observer_remove", "turl_builtin_icon",
                        "omnibox_dse_service_get", "omnibox_dse_icon", "omnibox_med_strip_keyword");
            }
            case "omnibox_site_search_add" -> {
                missing(has, required, "profile_manager_initialized", "profile_manager_regular",
                        "turl_factory_get", "turl_service_is_loaded", "turl_service_native_ptr", "turl_jni_add");
                missing(has, optional, "turl_jni_set_default", "turl_jni_is_managed", "turl_jni_get_all", "turl_keyword");
            }
            case "omnibox_site_search_flag" ->
                    missing(has, optional, "settings_navigation", "settings_open", "turl_jni_remove");
            case "menu_build" ->
                    missing(has, optional, "activity_root_ui", "root_ui_menu_coord", "menu_coord_delegate",
                            "app_menu_item_extras");
            case "bottom_bar_layout" -> missing(has, optional, "bottom_bar_ripple_factory");
        }
    }

    private static void missing(Predicate<String> has, Set<String> out, String... keys) {
        for (String key : keys) if (!has.test(key)) out.add(key);
    }
}
