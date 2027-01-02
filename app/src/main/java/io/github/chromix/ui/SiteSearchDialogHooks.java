// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Looper;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.HostReflection;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.script.ChromeFlag;
import io.github.chromix.script.SearchEngineBackup;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.WeakHashMap;

/** Adds "+ Add search engine" inside Chrome's native SiteSearchSettings backed by an M3 dialog. */
final class SiteSearchDialogHooks {
    static final String ADD_ID = "omnibox_site_search_add";
    private static final String ADD_PREF_KEY = "chromix_add_search_engine";
    private static final String SECTION_KEY = "custom_search_engine_section";
    private static final String LIST_KEY = "custom_search_engine_item_list";
    private static final String SITE_LIST_KEY = "custom_site_search_item_list";

    private static volatile boolean installed;
    private static final Set<Object> alignedRows = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<Object> siteSearchListPrefs = Collections.newSetFromMap(new WeakHashMap<>());
    private static final Set<ViewGroup> watchedSiteLists = Collections.newSetFromMap(new WeakHashMap<>());
    private static final WeakHashMap<View, SavedIconMetrics> savedMetrics = new WeakHashMap<>();
    private static final WeakHashMap<Object, WeakReference<Object>> siteSearchAddFragments = new WeakHashMap<>();
    private static final Set<Class<?>> hookedAddRunnableClasses = new HashSet<>();

    private record SavedIconMetrics(
            int itemMinHeight,
            int frameMinWidth, int frameMinHeight, int framePadStart, int framePadTop,
            int framePadEnd, int framePadBottom, int iconW, int iconH,
            int iconPadL, int iconPadT, int iconPadR, int iconPadB,
            int iconMaxW, int iconMaxH, ImageView.ScaleType scaleType) {}

    enum ValidationError {
        NONE, NAME_REQUIRED, KEYWORD_INVALID, KEYWORD_EXISTS, URL_INVALID
    }

    private SiteSearchDialogHooks() {}

    static boolean isInstalled() { return installed; }

    static ValidationError validateInput(String name, String keyword, String url, Set<String> existingKeywords) {
        String cleanName = name == null ? "" : name.trim();
        if (cleanName.isEmpty() || cleanName.length() > SearchEngineBackup.MAX_NAME_LENGTH
                || hasControlChars(cleanName)) {
            return ValidationError.NAME_REQUIRED;
        }
        String cleanKw = keyword == null ? "" : keyword.trim();
        if (cleanKw.isEmpty() || cleanKw.length() > SearchEngineBackup.MAX_KEYWORD_LENGTH
                || cleanKw.startsWith("@") || hasWhitespaceOrControl(cleanKw)) {
            return ValidationError.KEYWORD_INVALID;
        }
        if (existingKeywords != null && existingKeywords.contains(cleanKw)) {
            return ValidationError.KEYWORD_EXISTS;
        }
        try {
            SearchEngineBackup.normalizeUrl(url);
        } catch (IllegalArgumentException invalid) {
            return ValidationError.URL_INVALID;
        }
        return ValidationError.NONE;
    }

    private static boolean hasControlChars(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch < 0x20 || ch == 0x7f) return true;
        }
        return false;
    }

    private static boolean hasWhitespaceOrControl(String value) {
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch <= 0x20 || ch == 0x7f || Character.isWhitespace(ch)) return true;
        }
        return false;
    }

    static void install(NativeScriptUi ui) {
        if (installed) return;
        if (!ui.store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES) || !SearchEnginePolicy.isActive()) {
            HookStatus.disabled(ADD_ID);
            return;
        }
        try {
            Method settingsCreate = ChromeHostResolver.require("site_search_settings_create");
            Field siteSectionField = ChromeHostResolver.requireField("site_search_settings_site_section");
            Field sectionMediatorField = ChromeHostResolver.requireField("site_search_section_mediator");
            Field addRunnableField = ChromeHostResolver.requireField("site_search_add_runnable");
            Method prefIcon = ChromeHostResolver.require("preference_icon");
            Method prefBind = ChromeHostResolver.require("preference_bind");
            Field holderItemView = ChromeHostResolver.requireField("view_holder_item_view");
            Field prefClickField = ChromeHostResolver.requireField("preference_click_listener");
            Field orderValue = ChromeHostResolver.requireField("preference_order_value");
            for (String key : new String[]{"settings_screen", "fragment_context", "preference_find",
                    "preference_add", "preference_key", "preference_title", "preference_order"}) {
                ChromeHostResolver.require(key);
            }
            ClassLoader loader = settingsCreate.getDeclaringClass().getClassLoader();
            Class<?> preferenceClass = HostReflection.findClass(
                    "org.chromium.components.browser_ui.settings.ChromeBasePreference", loader);

            // Inject "+ Add search engine" at the bottom of Chrome's native "Search engines" category.
            HookInstaller.method(settingsCreate, new HookInstaller.Callback(ADD_ID) {
                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return;
                    if (!ui.store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES) || !SearchEnginePolicy.isActive()) return;
                    try {
                        Object fragment = call.thisObject;
                        Context context = (Context) ChromeHostResolver.call("fragment_context", fragment);
                        if (context == null) return;

                        Object siteSection = siteSectionField.get(fragment);
                        Object mediator = siteSection == null ? null : sectionMediatorField.get(siteSection);
                        Object addRunnable = mediator == null ? null : addRunnableField.get(mediator);
                        if (addRunnable != null) {
                            siteSearchAddFragments.put(addRunnable, new WeakReference<>(fragment));
                            Class<?> runClass = addRunnable.getClass();
                            if (hookedAddRunnableClasses.add(runClass)) {
                                Method runMethod = runClass.getMethod("run");
                                HookInstaller.additional(runMethod, new HookInstaller.Callback(ADD_ID) {
                                    @Override protected void beforeCall(HookInstaller.Call runCall) {
                                        if (Looper.myLooper() != Looper.getMainLooper()) return;
                                        if (!ui.store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES)
                                                || !SearchEnginePolicy.isActive()) return;
                                        WeakReference<Object> ref = siteSearchAddFragments.get(runCall.thisObject);
                                        if (ref == null) return;
                                        Activity activity = resolveActivity(ref.get(), null);
                                        if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                                            showAddSearchEngineDialog(ui, activity, false);
                                            runCall.setResult(null);
                                        }
                                    }
                                });
                            }
                        }

                        Object screen = ChromeHostResolver.call("settings_screen", fragment);
                        if (screen == null) return;
                        Object siteListPref = ChromeHostResolver.call("preference_find", screen, SITE_LIST_KEY);
                        if (siteListPref != null) siteSearchListPrefs.add(siteListPref);
                        Object section = ChromeHostResolver.call("preference_find", screen, SECTION_KEY);
                        if (section == null) return;
                        if (ChromeHostResolver.call("preference_find", section, ADD_PREF_KEY) != null) return;

                        Context themed = NativeUi.settingsContext(context);
                        Object listPref = ChromeHostResolver.call("preference_find", screen, LIST_KEY);
                        int order = listPref != null
                                ? Math.min(Integer.MAX_VALUE, (Integer) orderValue.get(listPref) + 1)
                                : Integer.MAX_VALUE - 1;

                        Object row = HostReflection.newInstance(preferenceClass,
                                new Class<?>[]{Context.class, AttributeSet.class}, context, null);
                        ChromeHostResolver.call("preference_key", row, ADD_PREF_KEY);
                        ChromeHostResolver.call("preference_title", row,
                                ModuleStrings.string(context, R.string.add_search_engine));
                        ChromeUiIcon addIcon = new ChromeUiIcon(themed, Icon.ADD);
                        addIcon.setTint(NativeUi.accent(themed));
                        prefIcon.invoke(row, addIcon);
                        ChromeHostResolver.call("preference_order", row, order);

                        Class<?> listenerType = prefClickField.getType();
                        Object listener = Proxy.newProxyInstance(listenerType.getClassLoader(),
                                new Class<?>[]{listenerType}, (proxy, method, args) -> {
                                    if (method.getDeclaringClass() == Object.class) {
                                        return switch (method.getName()) {
                                            case "hashCode" -> System.identityHashCode(proxy);
                                            case "equals" -> proxy == args[0];
                                            case "toString" -> "ChromixAddSearchEngineClick";
                                            default -> null;
                                        };
                                    }
                                    Activity activity = resolveActivity(fragment, context);
                                    if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                                        showAddSearchEngineDialog(ui, activity, true);
                                    }
                                    return true;
                                });
                        prefClickField.set(row, listener);
                        alignedRows.add(row);
                        ChromeHostResolver.call("preference_add", section, row);
                    } catch (Throwable failure) {
                        HookStatus.error(ADD_ID, failure);
                    }
                }
            });

            // Align "+ Add search engine" icon center (32dp slot) and title start (48dp frame) with engine rows above.
            HookInstaller.additional(prefBind, new HookInstaller.Callback(ADD_ID) {
                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return;
                    boolean ours = alignedRows.contains(call.thisObject);
                    boolean siteList = siteSearchListPrefs.contains(call.thisObject);
                    if (!ours && !siteList && savedMetrics.isEmpty() && watchedSiteLists.isEmpty()) return;
                    try {
                        Object holder = call.args.length > 0 ? call.args[0] : null;
                        Object rawItem = holder == null ? null : holderItemView.get(holder);
                        if (!(rawItem instanceof View itemView)) return;
                        if (siteList) {
                            if (rawItem instanceof ViewGroup recycler) {
                                attachSiteSearchAddRelabeler(recycler);
                            }
                            return;
                        }
                        if (rawItem instanceof ViewGroup group && watchedSiteLists.remove(group)) {
                            group.setOnHierarchyChangeListener(null);
                        }
                        if (!ours && !savedMetrics.containsKey(itemView)) return;
                        String pkg = itemView.getContext().getPackageName();
                        int frameId = itemView.getResources().getIdentifier("icon_frame", "id", pkg);
                        View iconFrame = frameId != 0 ? itemView.findViewById(frameId) : null;
                        if (iconFrame == null) iconFrame = itemView.findViewById(android.R.id.icon_frame);
                        View rawIcon = itemView.findViewById(android.R.id.icon);
                        if (rawIcon == null) {
                            int iconId = itemView.getResources().getIdentifier("icon", "id", pkg);
                            if (iconId != 0) rawIcon = itemView.findViewById(iconId);
                        }
                        if (iconFrame == null || !(rawIcon instanceof ImageView iconView)) return;
                        ViewGroup.LayoutParams lp = iconView.getLayoutParams();
                        if (ours) {
                            if (!savedMetrics.containsKey(itemView)) {
                                savedMetrics.put(itemView, new SavedIconMetrics(
                                        itemView.getMinimumHeight(),
                                        iconFrame.getMinimumWidth(), iconFrame.getMinimumHeight(),
                                        iconFrame.getPaddingStart(), iconFrame.getPaddingTop(),
                                        iconFrame.getPaddingEnd(), iconFrame.getPaddingBottom(),
                                        lp == null ? ViewGroup.LayoutParams.WRAP_CONTENT : lp.width,
                                        lp == null ? ViewGroup.LayoutParams.WRAP_CONTENT : lp.height,
                                        iconView.getPaddingLeft(), iconView.getPaddingTop(),
                                        iconView.getPaddingRight(), iconView.getPaddingBottom(),
                                        iconView.getMaxWidth(), iconView.getMaxHeight(),
                                        iconView.getScaleType()));
                            }
                            Context ctx = itemView.getContext();
                            int slotW = dp(ctx, 32);
                            int slotH = dp(ctx, 24);
                            itemView.setMinimumHeight(dp(ctx, 56));
                            iconFrame.setMinimumWidth(dp(ctx, 48));
                            iconFrame.setMinimumHeight(0);
                            iconFrame.setPaddingRelative(0, 0, dp(ctx, 16), 0);
                            iconView.setPadding(0, 0, 0, 0);
                            iconView.setScaleType(ImageView.ScaleType.CENTER);
                            iconView.setMaxWidth(slotW);
                            iconView.setMaxHeight(slotH);
                            if (lp != null && (lp.width != slotW || lp.height != slotH)) {
                                lp.width = slotW;
                                lp.height = slotH;
                                iconView.setLayoutParams(lp);
                            }
                        } else {
                            SavedIconMetrics orig = savedMetrics.remove(itemView);
                            if (orig != null) {
                                itemView.setMinimumHeight(orig.itemMinHeight());
                                iconFrame.setMinimumWidth(orig.frameMinWidth());
                                iconFrame.setMinimumHeight(orig.frameMinHeight());
                                iconFrame.setPaddingRelative(orig.framePadStart(), orig.framePadTop(),
                                        orig.framePadEnd(), orig.framePadBottom());
                                iconView.setPadding(orig.iconPadL(), orig.iconPadT(),
                                        orig.iconPadR(), orig.iconPadB());
                                iconView.setScaleType(orig.scaleType());
                                iconView.setMaxWidth(orig.iconMaxW());
                                iconView.setMaxHeight(orig.iconMaxH());
                                if (lp != null) {
                                    lp.width = orig.iconW();
                                    lp.height = orig.iconH();
                                    iconView.setLayoutParams(lp);
                                }
                            }
                        }
                    } catch (Throwable failure) {
                        HookStatus.error(ADD_ID, failure);
                    }
                }
            });

            installed = true;
        } catch (Throwable failure) {
            HookStatus.failed(ADD_ID, failure);
        }
    }

    private static void attachSiteSearchAddRelabeler(ViewGroup recycler) {
        if (watchedSiteLists.add(recycler)) {
            recycler.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override public void onChildViewAdded(View parent, View child) {
                    try {
                        relabelSiteSearchAddRow(child);
                    } catch (Throwable failure) {
                        HookStatus.error(ADD_ID, failure);
                    }
                }

                @Override public void onChildViewRemoved(View parent, View child) {}
            });
        }
        for (int i = 0; i < recycler.getChildCount(); i++) {
            relabelSiteSearchAddRow(recycler.getChildAt(i));
        }
    }

    static boolean matchesAddSiteRowShape(int childCount, boolean firstIsImage, int firstId,
            boolean secondIsText, boolean hasActionIcon, boolean hasName, boolean hasFavicon) {
        return childCount == 2 && firstIsImage && firstId == View.NO_ID && secondIsText
                && !hasActionIcon && !hasName && !hasFavicon;
    }

    private static void relabelSiteSearchAddRow(View child) {
        if (!(child instanceof ViewGroup row)) return;
        Context ctx = child.getContext();
        if (ctx == null) return;
        String pkg = ctx.getPackageName();
        var res = ctx.getResources();
        int textId = res.getIdentifier("text", "id", pkg);
        if (textId == 0) return;
        int actionIconId = res.getIdentifier("action_icon", "id", pkg);
        int nameId = res.getIdentifier("name", "id", pkg);
        int faviconId = res.getIdentifier("favicon", "id", pkg);
        int count = row.getChildCount();
        View first = count >= 1 ? row.getChildAt(0) : null;
        View second = count >= 2 ? row.getChildAt(1) : null;
        View textView = row.findViewById(textId);
        boolean matches = matchesAddSiteRowShape(
                count,
                first instanceof ImageView,
                first == null ? 0 : first.getId(),
                second instanceof TextView && second == textView,
                actionIconId != 0 && row.findViewById(actionIconId) != null,
                nameId != 0 && row.findViewById(nameId) != null,
                faviconId != 0 && row.findViewById(faviconId) != null);
        if (!matches) return;
        TextView tv = (TextView) textView;
        String label = ModuleStrings.string(ctx, R.string.add_site_search);
        CharSequence current = tv.getText();
        if (!label.equals(current == null ? null : current.toString())) {
            tv.setText(label);
        }
    }

    private static Activity resolveActivity(Object fragment, Context fallbackContext) {
        if (fragment != null && ChromeHostResolver.has("fragment_activity")) {
            try {
                Object value = ChromeHostResolver.call("fragment_activity", fragment);
                if (value instanceof Activity a) return a;
            } catch (RuntimeException ignored) {}
        }
        Context current = fallbackContext;
        for (int i = 0; i < 16 && current != null; i++) {
            if (current instanceof Activity a) return a;
            if (!(current instanceof ContextWrapper w)) break;
            Context base = w.getBaseContext();
            if (base == current) break;
            current = base;
        }
        return ChromeUiHooks.lastResumedActivity();
    }

    static void showAddSearchEngineDialog(NativeScriptUi ui, Activity activity, boolean forSearchEngine) {
        var strings = ModuleStrings.forHost(activity);
        Object service = SearchEnginePolicy.regularTemplateUrlService();
        boolean canSetDefault = forSearchEngine && service != null
                && !SearchEnginePolicy.isDefaultSearchManaged(service);
        String title = strings.getString(forSearchEngine ? R.string.add_search_engine : R.string.add_site_search);

        Dialog dialog = ui.dialog(activity, title, false);
        Context ctx = dialog.getContext();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx, title, false),
                new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = NativeUi.boundedScroll(ctx, 0.58f);
        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(body, new ViewGroup.LayoutParams(-1, -2));

        NativeUi.OutlinedField nameField = ui.material.outlinedField(
                ctx,
                strings.getString(R.string.search_engine_name),
                strings.getString(R.string.search_engine_name_hint),
                "",
                true,
                null,
                null);
        nameField.input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        nameField.input.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        body.addView(nameField.root, new LinearLayout.LayoutParams(-1, -2));

        NativeUi.OutlinedField keywordField = ui.material.outlinedField(
                ctx,
                strings.getString(R.string.search_engine_keyword),
                strings.getString(R.string.search_engine_keyword_hint),
                "",
                true,
                null,
                null);
        keywordField.input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        keywordField.input.setImeOptions(EditorInfo.IME_ACTION_NEXT);
        LinearLayout.LayoutParams kwLp = new LinearLayout.LayoutParams(-1, -2);
        kwLp.topMargin = dp(ctx, 14);
        body.addView(keywordField.root, kwLp);

        NativeUi.OutlinedField[] urlHolder = new NativeUi.OutlinedField[1];
        NativeUi.OutlinedField urlField = ui.material.outlinedField(
                ctx,
                strings.getString(R.string.search_engine_url),
                strings.getString(R.string.search_engine_url_hint),
                strings.getString(R.string.search_engine_url_helper),
                true,
                strings.getString(R.string.paste),
                () -> NativeUi.pasteToField(activity, urlHolder[0], false));
        urlHolder[0] = urlField;
        urlField.input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlField.input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        LinearLayout.LayoutParams urlLp = new LinearLayout.LayoutParams(-1, -2);
        urlLp.topMargin = dp(ctx, 14);
        body.addView(urlField.root, urlLp);

        CompoundButton defaultSwitch = canSetDefault ? ui.material.toggle(ctx) : null;
        if (defaultSwitch != null) {
            defaultSwitch.setChecked(false);
            LinearLayout switchRow = new LinearLayout(ctx);
            switchRow.setOrientation(LinearLayout.HORIZONTAL);
            switchRow.setGravity(Gravity.CENTER_VERTICAL);
            switchRow.setMinimumHeight(dp(ctx, UiMetrics.CONTROL_HEIGHT));
            switchRow.setPaddingRelative(dp(ctx, 4), dp(ctx, 6), dp(ctx, 4), dp(ctx, 6));
            NativeUi.selectable(switchRow, 12);

            TextView label = new TextView(ctx);
            label.setText(strings.getString(R.string.search_engine_set_default_on_add));
            label.setTextSize(UiMetrics.BODY);
            label.setTextColor(NativeUi.color(ctx, android.R.attr.textColorPrimary));
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(0, -2, 1f);
            labelLp.setMarginEnd(dp(ctx, 12));
            switchRow.addView(label, labelLp);
            switchRow.addView(defaultSwitch, new LinearLayout.LayoutParams(-2, -2));

            NativeUi.makeCheckable(switchRow, defaultSwitch);
            switchRow.setOnClickListener(v -> defaultSwitch.setChecked(!defaultSwitch.isChecked()));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            rowLp.topMargin = dp(ctx, 14);
            body.addView(switchRow, rowLp);
        }

        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(-1, -2, 1);
        scrollLp.topMargin = dp(ctx, 18);
        box.addView(scroll, scrollLp);

        LinearLayout actions = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = dp(ctx, 20);

        Button cancel = ui.material.tonalButton(ctx);
        cancel.setText(strings.getString(R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());

        Button confirm = ui.material.button(ctx, true);
        confirm.setText(strings.getString(R.string.add));

        Runnable submit = () -> {
            nameField.setError(null);
            keywordField.setError(null);
            urlField.setError(null);
            String rawName = nameField.input.getText().toString();
            String rawKw = keywordField.input.getText().toString();
            String rawUrl = urlField.input.getText().toString();
            Object liveService = SearchEnginePolicy.regularTemplateUrlService();
            Set<String> existing = liveService == null ? Set.of() : SearchEnginePolicy.existingKeywords(liveService);
            ValidationError err = validateInput(rawName, rawKw, rawUrl, existing);
            switch (err) {
                case NAME_REQUIRED -> {
                    nameField.setError(strings.getString(R.string.search_engine_name_required));
                    nameField.input.requestFocus();
                    return;
                }
                case KEYWORD_INVALID -> {
                    keywordField.setError(strings.getString(R.string.search_engine_keyword_invalid));
                    keywordField.input.requestFocus();
                    return;
                }
                case KEYWORD_EXISTS -> {
                    keywordField.setError(strings.getString(R.string.search_engine_keyword_exists));
                    keywordField.input.requestFocus();
                    return;
                }
                case URL_INVALID -> {
                    urlField.setError(strings.getString(R.string.search_engine_url_invalid));
                    urlField.input.requestFocus();
                    return;
                }
                case NONE -> {}
            }
            if (liveService == null || !SearchEnginePolicy.addCustomEngine(liveService, rawName, rawKw, rawUrl)) {
                urlField.setError(strings.getString(R.string.could_not_save));
                return;
            }
            if (defaultSwitch != null && defaultSwitch.isChecked()) {
                SearchEnginePolicy.setDefaultSearchEngine(liveService, rawKw.trim());
            }
            dialog.dismiss();
            ChromeSearchEngineHooks.refreshActiveStatusIcons();
        };

        confirm.setOnClickListener(v -> submit.run());
        urlField.input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit.run();
                return true;
            }
            return false;
        });

        actions.addView(cancel);
        actions.addView(confirm);
        box.addView(actions, actionsLp);
        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_WIDE);
    }

    private static int dp(Context ctx, int value) {
        return NativeUi.dp(ctx, value);
    }
}
