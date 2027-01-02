// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Dependencies that are checked lazily by the feature and may never throw during registration. */
final class HookDependencies {
    private HookDependencies() {}

    private interface Rule {
        void check(Predicate<String> has, Set<String> required, Set<String> optional);
    }

    private static final Map<String, Rule> RULES = Map.of(
            "omnibox_engine_bar", (has, required, optional) -> {
                missing(has, required, "turl_factory_get", "turl_service_native_ptr",
                        "turl_service_is_loaded", "turl_service_default", "turl_keyword");
                // The get-all fallback is necessary only when the categorized API is incomplete.
                boolean fallback = has.test("turl_jni_get_all");
                boolean incomplete = missing(has, fallback ? optional : required,
                        "site_search_cat_create", "site_search_cat_list", "site_search_jni_ptr_get");
                if (incomplete && !fallback) required.add("turl_jni_get_all");
                missing(has, optional, "turl_service_run_loaded", "turl_short_name", "turl_prepopulated",
                        "turl_service_observer_add", "turl_service_observer_remove", "turl_builtin_icon",
                        "omnibox_dse_service_get", "omnibox_dse_icon", "omnibox_med_strip_keyword");
            },
            "omnibox_site_search_add", (has, required, optional) -> {
                missing(has, required, "profile_manager_initialized", "profile_manager_regular",
                        "turl_factory_get", "turl_service_is_loaded", "turl_service_native_ptr", "turl_jni_add");
                missing(has, optional, "turl_jni_set_default", "turl_jni_is_managed", "turl_jni_get_all", "turl_keyword");
            },
            "omnibox_site_search_flag", (has, required, optional) ->
                    missing(has, optional, "settings_navigation", "settings_open", "turl_jni_remove"),
            "menu_build", (has, required, optional) ->
                    missing(has, optional, "activity_root_ui", "root_ui_menu_coord", "menu_coord_delegate",
                            "app_menu_item_extras"),
            "bottom_bar_layout", (has, required, optional) -> missing(has, optional, "bottom_bar_ripple_factory"));

    static final List<String> IDS = List.copyOf(RULES.keySet());

    static void check(String id, Predicate<String> has, Set<String> required, Set<String> optional) {
        Rule rule = RULES.get(id);
        if (rule != null) rule.check(has, required, optional);
    }

    private static boolean missing(Predicate<String> has, Set<String> out, String... keys) {
        boolean missing = false;
        for (String key : keys) {
            if (has.test(key)) continue;
            out.add(key);
            missing = true;
        }
        return missing;
    }
}
