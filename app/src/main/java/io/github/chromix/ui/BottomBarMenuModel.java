// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import io.github.chromix.R;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.script.BottomToolbarConfig;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** Mirrors AppMenuPropertiesDelegateImpl.getMenuItems(), inlined in Chrome's presenter. */
final class BottomBarMenuModel {
    private static final String ICON_ROW_KEY = "icon_row_menu_id";

    record MenuEntry(
            int itemId,
            String stableKey,
            String title,
            Drawable icon,
            boolean enabled,
            boolean checkable,
            boolean checked,
            boolean showBadge,
            boolean iconNoTint,
            Object model) {}

    private BottomBarMenuModel() {}

    static Object build(Object delegate, Field position, Field inserted, Field currentList,
            Supplier<Object> builder) throws IllegalAccessException {
        position.setInt(delegate, -1);
        inserted.setBoolean(delegate, false);
        boolean published = false;
        try {
            Object list = Objects.requireNonNull(builder.get(), "Missing app menu model");
            currentList.set(delegate, list);
            published = true;
            return list;
        } finally {
            // A failing build can already have registered a readability listener.
            if (!published) position.setInt(delegate, -1);
        }
    }

    static void dismissDelegate(Object delegate) {
        if (delegate == null || !ChromeHostResolver.has("app_menu_delegate_dismiss")) return;
        try { ChromeHostResolver.call("app_menu_delegate_dismiss", delegate); }
        catch (Throwable ignored) {}
    }

    static <T> T extractOrDismiss(Object delegate, Supplier<T> extractor, java.util.function.Consumer<Object> dismiss) {
        try {
            return extractor.get();
        } catch (Throwable failure) {
            dismiss.accept(delegate);
            throw failure;
        }
    }

    record LiveMenu(Object model, List<MenuEntry> entries) {}

    static LiveMenu readLiveEntries(Activity activity, Object delegate) throws IllegalAccessException {
        // Chrome inlines getMenuItems() into its menu presenter. Reproduce its state
        // transition before any asynchronous readability update can use the list.
        Object modelList = BottomBarMenuModel.build(delegate,
                ChromeHostResolver.requireField("app_menu_delegate_readaloud_pos"),
                ChromeHostResolver.requireField("app_menu_delegate_readaloud_added"),
                ChromeHostResolver.requireField("app_menu_delegate_model_list"),
                () -> ChromeHostResolver.call("menu_build", delegate));
        return extractOrDismiss(delegate, () -> new LiveMenu(modelList, extractEntries(activity, modelList)),
                BottomBarMenuModel::dismissDelegate);
    }

    static Runnable observe(Object model, Runnable changed) {
        if (!ChromeHostResolver.has("menu_list_add_observer")
                || !ChromeHostResolver.has("menu_list_remove_observer")) return null;
        return observe(model, ChromeHostResolver.require("menu_list_add_observer"),
                ChromeHostResolver.require("menu_list_remove_observer"), changed);
    }

    static Runnable observe(Object model, Method add, Method remove, Runnable changed) {
        if (add.getParameterCount() != 1 || remove.getParameterCount() != 1
                || !add.getDeclaringClass().isInstance(model) || !remove.getDeclaringClass().isInstance(model)) return null;
        Class<?> type = add.getParameterTypes()[0];
        if (!type.isInterface() || remove.getParameterTypes()[0] != type) return null;
        try {
            for (Method method : type.getMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(method.getModifiers()) && method.getReturnType() != void.class)
                    return null;
            }
            Object observer = Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                    return switch (method.getName()) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> "ChromixMenuObserver";
                    };
                }
                changed.run();
                return null;
            });
            add.invoke(model, observer);
            return () -> {
                try { remove.invoke(model, observer); }
                catch (ReflectiveOperationException | RuntimeException ignored) {}
            };
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    static List<MenuEntry> extractEntries(Activity activity, Object modelList) {
        @SuppressWarnings("unchecked")
        List<Object> rows = (List<Object>) ChromeHostResolver.get("menu_items", modelList);
        if (rows == null || rows.isEmpty()) return ensureSyntheticEntries(activity, new ArrayList<>());

        Object kId = ChromeHostResolver.get("menu_key_id", null);
        Object kTitle = ChromeHostResolver.get("menu_key_title", null);
        Object kCondensed = ChromeHostResolver.get("menu_key_title_condensed", null);
        Object kIcon = ChromeHostResolver.get("menu_key_icon", null);
        Object kEnabled = ChromeHostResolver.get("menu_key_enabled", null);
        Object kCheckable = ChromeHostResolver.get("menu_key_checkable", null);
        Object kChecked = ChromeHostResolver.get("menu_key_checked", null);
        Object kBadge = ChromeHostResolver.get("menu_key_icon_show_badge", null);
        Object kNoTint = ChromeHostResolver.get("menu_key_icon_no_tint", null);
        Object kAdditional = ChromeHostResolver.get("menu_key_additional_icons", null);

        Class<?> modelListClass = ChromeHostResolver.requireField("menu_items").getDeclaringClass();
        Resources res = activity.getResources();
        List<MenuEntry> out = new ArrayList<>();
        for (Object row : rows) {
            Object model = ChromeHostResolver.get("menu_row_model", row);
            Map<Object, Object> values = valuesMap(model);
            if (values == null) continue;
            int itemId = readInt(values, kId, 0);
            String stableKey = stableKey(res, itemId);
            if (ICON_ROW_KEY.equals(stableKey)) {
                Object subList = values.get(kAdditional);
                @SuppressWarnings("unchecked")
                List<Object> subRows = modelListClass.isInstance(subList)
                        ? (List<Object>) ChromeHostResolver.get("menu_items", subList) : null;
                if (subRows != null) {
                    for (Object subRow : subRows) {
                        Object subModel = ChromeHostResolver.get("menu_row_model", subRow);
                        Map<Object, Object> subValues = valuesMap(subModel);
                        if (subValues == null) continue;
                        int subId = readInt(subValues, kId, 0);
                        String subKey = stableKey(res, subId);
                        String subTitle = firstNonEmpty(readString(subValues, kCondensed), readString(subValues, kTitle));
                        if (subId == 0 || subKey.isEmpty() || subTitle.isEmpty()) continue;
                        out.add(new MenuEntry(
                                subId,
                                subKey,
                                subTitle,
                                readDrawable(subValues, kIcon),
                                readBool(subValues, kEnabled, true),
                                readBool(subValues, kCheckable, false),
                                readBool(subValues, kChecked, false),
                                readBool(subValues, kBadge, false),
                                readBool(subValues, kNoTint, false),
                                subModel));
                    }
                }
                continue;
            }
            String title = readString(values, kTitle);
            if (itemId == 0 || stableKey.isEmpty() || title.isEmpty()) continue;
            boolean enabled = readBool(values, kEnabled, true);
            boolean checkable = readBool(values, kCheckable, false);
            boolean checked = readBool(values, kChecked, false);
            Object subList = values.get(kAdditional);
            if (modelListClass.isInstance(subList)) {
                @SuppressWarnings("unchecked")
                List<Object> subRows = (List<Object>) ChromeHostResolver.get("menu_items", subList);
                if (subRows != null && !subRows.isEmpty()) {
                    Object subModel = ChromeHostResolver.get("menu_row_model", subRows.get(0));
                    Map<Object, Object> subValues = valuesMap(subModel);
                    if (subValues != null) {
                        if (readBool(subValues, kCheckable, false)) {
                            checkable = true;
                            checked = readBool(subValues, kChecked, false);
                        }
                        if (!hasBool(values, kEnabled)) {
                            enabled = readBool(subValues, kEnabled, enabled);
                        }
                    }
                }
            }
            out.add(new MenuEntry(
                    itemId,
                    stableKey,
                    title,
                    readDrawable(values, kIcon),
                    enabled,
                    checkable,
                    checked,
                    readBool(values, kBadge, false),
                    readBool(values, kNoTint, false),
                    model));
        }
        return ensureSyntheticEntries(activity, out);
    }

    private static List<MenuEntry> ensureSyntheticEntries(Activity activity, List<MenuEntry> out) {
        boolean hasHome = false;
        boolean hasUserscripts = false;
        boolean hasAdblock = false;
        for (MenuEntry entry : out) {
            if ("homepage_menu_id".equals(entry.stableKey())) hasHome = true;
            if (BottomToolbarConfig.SYNTHETIC_USERSCRIPTS.equals(entry.stableKey())) hasUserscripts = true;
            if (BottomToolbarConfig.SYNTHETIC_ADBLOCK.equals(entry.stableKey())) hasAdblock = true;
        }
        Resources strings = ModuleStrings.forHost(activity);
        // Chrome can omit Home from the menu while the toolbar still offers it.
        if (!hasHome) {
            int home = ChromeBottomBarHooks.hostId(activity, "homepage_menu_id");
            if (home != 0) {
                out.add(new MenuEntry(home, "homepage_menu_id", strings.getString(R.string.bottom_bar_action_home),
                        new ChromeUiIcon(activity, Icon.HOME, 24), true, false, false, false, false, null));
            }
        }
        if (!hasUserscripts) {
            out.add(new MenuEntry(
                    BottomToolbarConfig.MENU_ID_USERSCRIPTS,
                    BottomToolbarConfig.SYNTHETIC_USERSCRIPTS,
                    strings.getString(R.string.userscripts),
                    ChromeUiIcon.menu(activity, false),
                    true, false, false, false, false, null));
        }
        if (!hasAdblock) {
            out.add(new MenuEntry(
                    BottomToolbarConfig.MENU_ID_ADBLOCK,
                    BottomToolbarConfig.SYNTHETIC_ADBLOCK,
                    strings.getString(R.string.adblock),
                    ChromeUiIcon.menu(activity, true),
                    true, false, false, false, false, null));
        }
        return out;
    }

    static String stableKey(Resources res, int itemId) {
        if (itemId == BottomToolbarConfig.MENU_ID_USERSCRIPTS) return BottomToolbarConfig.SYNTHETIC_USERSCRIPTS;
        if (itemId == BottomToolbarConfig.MENU_ID_ADBLOCK) return BottomToolbarConfig.SYNTHETIC_ADBLOCK;
        if (itemId == 0) return "";
        try {
            return res.getResourceEntryName(itemId);
        } catch (Resources.NotFoundException ignored) {
            return "";
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<Object, Object> valuesMap(Object model) {
        if (model == null) return null;
        Object raw = ChromeHostResolver.get("menu_model_values", model);
        return raw instanceof Map<?, ?> map ? (Map<Object, Object>) map : null;
    }

    private static int readInt(Map<Object, Object> values, Object key, int fallback) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Integer i ? i : fallback;
    }

    private static boolean hasBool(Map<Object, Object> values, Object key) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Boolean;
    }

    private static boolean readBool(Map<Object, Object> values, Object key, boolean fallback) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Boolean b ? b : fallback;
    }

    private static String readString(Map<Object, Object> values, Object key) {
        Object val = key == null ? null : values.get(key);
        return val instanceof CharSequence cs ? cs.toString().trim() : "";
    }

    private static Drawable readDrawable(Map<Object, Object> values, Object key) {
        Object val = key == null ? null : values.get(key);
        return val instanceof Drawable d ? d : null;
    }

    private static String firstNonEmpty(String first, String second) {
        return first != null && !first.isEmpty() ? first : (second == null ? "" : second);
    }
}
