// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.script;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Immutable configuration, deduplication, canonical aliasing and section placement for the custom bottom toolbar. */
public record BottomToolbarConfig(List<String> menuOrder, Set<String> menuHidden) {
    public static final int SLOT_COUNT = 5;
    public static final int MAX_KEYS = 200;
    public static final int MAX_KEY_LENGTH = 128;
    public static final int MAX_TITLE_LENGTH = 120;
    public static final int MAX_CATALOG_ENTRIES = 120;
    public static final int MAX_JSON_BYTES = 64 * 1024;

    public static final String READ_ALOUD = "readaloud_menu_id";
    public static final String SYNTHETIC_SETTINGS = "chromix_settings";
    public static final String SYNTHETIC_EDIT = "chromix_edit_menu";
    public static final String SYNTHETIC_USERSCRIPTS = "chromix_userscripts";
    public static final String SYNTHETIC_ADBLOCK = "chromix_adblock";
    public static final int MENU_ID_USERSCRIPTS = 0x00cf0101;
    public static final int MENU_ID_ADBLOCK = 0x00cf0102;

    static final String BACKUP_ORDER = "bottomMenuOrder";
    static final String BACKUP_HIDDEN = "bottomMenuHidden";

    // Older editors never allowed these actions to be shown. Distinguish legacy
    // empty lists from an explicit choice to show everything in the new editor.
    private static final String VISIBILITY_VERSION = "bottomMenuVisibilityVersion";
    private static final Set<String> DEFAULT_HIDDEN = Set.of(
            "back_menu_id", "forward_menu_id", "homepage_menu_id", "help_id");

    public static final List<String> HEADER_ACTIONS = List.of(
            "bookmark_this_page_id", "share_menu_id", "reload_menu_id");
    public static final List<String> DEFAULT_MENU_ORDER = List.of(
            "all_bookmarks_menu_id", "open_history_menu_id", "downloads_menu_id", "find_in_page_id",
            SYNTHETIC_USERSCRIPTS, SYNTHETIC_ADBLOCK, "request_desktop_site_id", "translate_id",
            "reader_mode_menu_id", "universal_install", "quick_delete_menu_id", "recent_tabs_menu_id",
            "new_incognito_tab_menu_id", "new_tab_menu_id", "offline_page_id", "add_to_group_menu_id",
            "ntp_customization_id", READ_ALOUD, SYNTHETIC_SETTINGS, SYNTHETIC_EDIT,
            "info_menu_id", "bookmark_this_page_id", "share_menu_id", "reload_menu_id", "preferences_id");

    public static final Set<String> DEFAULT_MENU_KEY_SET = Set.copyOf(DEFAULT_MENU_ORDER);

    private static final List<String> CARDS = List.of(SYNTHETIC_USERSCRIPTS, SYNTHETIC_ADBLOCK);

    /** Header and card switches stay in place even when their actions are hidden. */
    public record EditorSections(List<String> header, List<String> cards, List<String> tools, List<String> hidden) {}

    public EditorSections editorSections() {
        List<String> header = new ArrayList<>();
        header.add("info_menu_id");
        header.addAll(HEADER_ACTIONS);
        List<String> tools = new ArrayList<>();
        List<String> hidden = new ArrayList<>();
        for (String key : menuOrder()) {
            if (fixedPosition(key)) continue;
            (menuHidden().contains(key) ? hidden : tools).add(key);
        }
        return new EditorSections(List.copyOf(header), CARDS, List.copyOf(tools), List.copyOf(hidden));
    }

    /** A saved order without the extra Settings tile keeps its original layout. */
    public boolean showSettingsTile() {
        List<String> order = menuOrder.isEmpty() ? DEFAULT_MENU_ORDER : menuOrder;
        return order.contains(SYNTHETIC_SETTINGS) && !menuHidden.contains(SYNTHETIC_SETTINGS);
    }

    private static boolean fixedPosition(String key) {
        return CARDS.contains(key) || HEADER_ACTIONS.contains(key) || "info_menu_id".equals(key) || "preferences_id".equals(key);
    }

    public record Sections<T>(Map<String, T> fixed, List<T> cards, List<T> tools) {}

    public static final int TOOLS_PER_PAGE = 8;

    public static <T> List<List<T>> toolPages(List<T> tools) {
        List<List<T>> pages = new ArrayList<>();
        for (int start = 0; start < tools.size(); start += TOOLS_PER_PAGE) {
            pages.add(List.copyOf(tools.subList(start, Math.min(start + TOOLS_PER_PAGE, tools.size()))));
        }
        return List.copyOf(pages);
    }

    /** Split after visibility and alias resolution, without changing the stored order. */
    public static <T> Sections<T> sections(List<T> merged, Function<T, String> keyExtractor) {
        Map<String, T> fixed = new LinkedHashMap<>();
        List<T> body = new ArrayList<>();
        for (T item : merged) {
            String key = canonicalKey(keyExtractor.apply(item));
            if (fixedPosition(key)) fixed.put(key, item);
            else body.add(item);
        }
        List<T> cards = new ArrayList<>(CARDS.size());
        for (String key : CARDS) {
            T card = fixed.remove(key);
            if (card != null) cards.add(card);
        }
        return new Sections<>(Map.copyOf(fixed), List.copyOf(cards), List.copyOf(body));
    }

    private static final Map<String, String> ALIASES = Map.of(
            "bookmark_this_page_menu_id", "bookmark_this_page_id",
            "request_desktop_site_check_id", "request_desktop_site_id",
            "auto_dark_web_contents_check_id", "auto_dark_web_contents_id",
            "settings_menu_id", "preferences_id");

    public record CatalogEntry(String key, String title) {}

    public BottomToolbarConfig {
        menuOrder = List.copyOf(sanitizeKeyList(menuOrder));
        menuHidden = Collections.unmodifiableSet(new LinkedHashSet<>(sanitizeKeyList(menuHidden)));
    }

    public static BottomToolbarConfig defaults() {
        return new BottomToolbarConfig(List.of(), DEFAULT_HIDDEN);
    }

    static Set<String> readHidden(JSONObject data, List<String> keys) {
        Set<String> hidden = new LinkedHashSet<>(keys);
        if (data.optInt(VISIBILITY_VERSION, 0) == 0) hidden.addAll(DEFAULT_HIDDEN);
        return hidden;
    }

    public static String canonicalKey(String rawKey) {
        if (rawKey == null) return "";
        String trimmed = rawKey.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_KEY_LENGTH) return "";
        return ALIASES.getOrDefault(trimmed, trimmed);
    }

    public static <T> List<T> mergeMenuItems(List<T> live, Function<T, String> keyExtractor,
            List<String> userOrder, Set<String> userHidden) {
        return mergeMenuItemsWithPlaceholders(live, keyExtractor, userOrder, userHidden, null);
    }

    public static <T> List<T> mergeMenuItemsWithPlaceholders(List<T> live, Function<T, String> keyExtractor,
            List<String> userOrder, Set<String> userHidden,
            Function<String, T> fallbackFactory) {
        Set<String> excluded = new LinkedHashSet<>();
        if (userHidden != null) {
            for (String raw : userHidden) {
                String canon = canonicalKey(raw);
                if (!canon.isEmpty()) excluded.add(canon);
            }
        }
        Map<String, T> byKey = new LinkedHashMap<>();
        if (live != null) {
            for (T item : live) {
                if (item == null) continue;
                String canon = canonicalKey(keyExtractor.apply(item));
                if (canon.isEmpty()) continue;
                byKey.putIfAbsent(canon, item);
            }
        }
        List<String> baseOrder = (userOrder == null || userOrder.isEmpty()) ? DEFAULT_MENU_ORDER : userOrder;
        List<T> out = new ArrayList<>(byKey.size() + baseOrder.size());
        Set<String> emitted = new LinkedHashSet<>();
        for (String raw : baseOrder) {
            String canon = canonicalKey(raw);
            if (canon.isEmpty() || excluded.contains(canon)) continue;
            T item = byKey.get(canon);
            if (item == null && fallbackFactory != null) {
                item = fallbackFactory.apply(canon);
            }
            if (item != null && emitted.add(canon)) out.add(item);
        }
        for (Map.Entry<String, T> entry : byKey.entrySet()) {
            String canon = entry.getKey();
            if (!excluded.contains(canon) && emitted.add(canon)) {
                out.add(entry.getValue());
            }
        }
        return out;
    }

    public JSONObject toJson() throws JSONException {
        return new JSONObject()
                .put(VISIBILITY_VERSION, 1)
                .put(BACKUP_ORDER, new JSONArray(menuOrder))
                .put(BACKUP_HIDDEN, new JSONArray(menuHidden));
    }

    public static BottomToolbarConfig fromStorage(String payload) {
        if (payload == null || payload.isEmpty() || payload.length() > MAX_JSON_BYTES) {
            return defaults();
        }
        try {
            JSONObject obj = new JSONObject(payload);
            List<String> order = obj.has(BACKUP_ORDER) && obj.get(BACKUP_ORDER) instanceof JSONArray arr
                    ? parseKeysLenient(arr) : List.of();
            Set<String> hidden = obj.has(BACKUP_HIDDEN) && obj.get(BACKUP_HIDDEN) instanceof JSONArray arr
                    ? readHidden(obj, parseKeysLenient(arr)) : DEFAULT_HIDDEN;
            return new BottomToolbarConfig(order, hidden);
        } catch (JSONException ignored) {
            return defaults();
        }
    }

    public static List<String> parseKeysStrict(Object raw, String field) throws JSONException {
        if (!(raw instanceof JSONArray arr) || arr.length() > MAX_KEYS) {
            throw new IllegalArgumentException("底部菜单配置无效：" + field);
        }
        List<String> out = new ArrayList<>(arr.length());
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            Object item = arr.get(i);
            if (!(item instanceof String rawKey)) {
                throw new IllegalArgumentException("底部菜单项必须是字符串：" + field);
            }
            String canon = canonicalKey(rawKey);
            if (canon.isEmpty()) {
                throw new IllegalArgumentException("底部菜单项键名无效：" + field);
            }
            if (seen.add(canon)) out.add(canon);
        }
        return List.copyOf(out);
    }

    public static List<CatalogEntry> parseCatalog(String payload) {
        if (payload == null || payload.isEmpty() || payload.length() > MAX_JSON_BYTES) return List.of();
        try {
            JSONArray arr = new JSONArray(payload);
            List<CatalogEntry> out = new ArrayList<>(Math.min(arr.length(), MAX_CATALOG_ENTRIES));
            Set<String> seen = new LinkedHashSet<>();
            for (int i = 0; i < arr.length() && out.size() < MAX_CATALOG_ENTRIES; i++) {
                if (!(arr.get(i) instanceof JSONObject obj)) continue;
                String key = canonicalKey(obj.optString("k", ""));
                String title = sanitizeTitle(obj.optString("t", ""));
                if (!key.isEmpty() && !title.isEmpty() && seen.add(key)) {
                    out.add(new CatalogEntry(key, title));
                }
            }
            return List.copyOf(out);
        } catch (JSONException ignored) {
            return List.of();
        }
    }

    public static String encodeCatalog(Map<String, String> entries) throws JSONException {
        JSONArray arr = new JSONArray();
        Set<String> seen = new LinkedHashSet<>();
        if (entries != null) {
            for (Map.Entry<String, String> entry : entries.entrySet()) {
                if (arr.length() >= MAX_CATALOG_ENTRIES) break;
                String key = canonicalKey(entry.getKey());
                String title = sanitizeTitle(entry.getValue());
                if (key.isEmpty() || title.isEmpty() || !seen.add(key)) continue;
                arr.put(new JSONObject().put("k", key).put("t", title));
            }
        }
        return arr.toString();
    }

    public static String mergeCatalogPayload(String existingPayload, Map<String, String> incoming) throws JSONException {
        Map<String, String> merged = new LinkedHashMap<>();
        for (CatalogEntry entry : parseCatalog(existingPayload)) {
            merged.put(entry.key(), entry.title());
        }
        if (incoming != null) {
            for (Map.Entry<String, String> entry : incoming.entrySet()) {
                String key = canonicalKey(entry.getKey());
                String title = sanitizeTitle(entry.getValue());
                if (!key.isEmpty() && !title.isEmpty()) merged.put(key, title);
            }
        }
        return encodeCatalog(merged);
    }

    private static String sanitizeTitle(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replace('\n', ' ').replace('\r', ' ').trim();
        if (cleaned.length() > MAX_TITLE_LENGTH) cleaned = cleaned.substring(0, MAX_TITLE_LENGTH);
        return cleaned;
    }

    private static List<String> sanitizeKeyList(Iterable<String> raw) {
        if (raw == null) return List.of();
        List<String> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String item : raw) {
            if (out.size() >= MAX_KEYS) break;
            String canon = canonicalKey(item);
            if (!canon.isEmpty() && seen.add(canon)) out.add(canon);
        }
        return out;
    }

    private static List<String> parseKeysLenient(JSONArray arr) {
        List<String> out = new ArrayList<>(Math.min(arr.length(), MAX_KEYS));
        for (int i = 0; i < arr.length() && out.size() < MAX_KEYS; i++) {
            Object item = arr.opt(i);
            if (item instanceof String key) out.add(key);
        }
        return out;
    }
}
