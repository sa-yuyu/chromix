// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.ContextWrapper;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import io.github.chromix.R;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.SearchEnginePolicy;
import io.github.chromix.host.SearchEnginePolicy.Engine;
import io.github.chromix.script.ChromeFlag;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/** Replaces Chrome's Omnibox Fusebox '+' with the active search-engine icon + compact M3 dropdown switcher. */
final class ChromeSearchEngineHooks {
    private static final String BAR_ID = "omnibox_engine_bar";
    private static final String ENTER_ID = "omnibox_engine_enter";

    private static boolean updatingStatus;
    private static final ThreadLocal<Boolean> suppressFusebox = new ThreadLocal<>();
    private static final WeakHashMap<Object, SessionHolder> sessionsByMediator = new WeakHashMap<>();
    private static final WeakHashMap<Activity, WeakReference<Object>> statusByActivity = new WeakHashMap<>();
    private static final WeakHashMap<Object, Object> mediatorCoordinator = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> a11yOverridden = new WeakHashMap<>();

    private static Method statusMedUpdateRef;

    // StatusView finishes the previous crossfade before starting a new one. Binding
    // Chrome's intermediate COMPACT plus would therefore make it the first frame.
    static final class IconUpdate {
        private final Object model;
        private HookInstaller.Call pending;

        IconUpdate(Object model) { this.model = model; }

        boolean defer(HookInstaller.Call bind, Object iconKey) {
            if (model == null || bind.args[0] != model || bind.args[2] != iconKey) return false;
            pending = bind;
            return true;
        }

        void finish(Method binder) throws ReflectiveOperationException {
            if (pending != null) binder.invoke(pending.thisObject, pending.args);
        }
    }

    // A synchronous search icon change is part of the outer update. A later
    // icon callback (or an update in another window) still needs its own bind.
    static final class StatusUpdates {
        private Object active;

        void begin(HookInstaller.Call call) {
            Object previous = active;
            active = call.thisObject;
            call.cleanup = () -> active = previous;
        }

        boolean includes(Object mediator) { return active == mediator; }
    }

    private ChromeSearchEngineHooks() {}

    private static boolean installed() {
        return HookStatus.isInstalled(BAR_ID) && HookStatus.isInstalled(ENTER_ID);
    }

    static void onActivityPaused(Activity activity) {
        if (activity == null) return;
        stopObservingSearchBox(activity);
        NewTabAddressBar.pause(activity);
        for (SessionHolder holder : new ArrayList<>(sessionsByMediator.values())) {
            if (holder.owns(activity)) holder.onActivityPaused();
        }
    }

    static void onActivityDestroyed(Activity activity) {
        if (activity == null) return;
        stopObservingSearchBox(activity);
        statusByActivity.remove(activity);
        Iterator<Map.Entry<Object, SessionHolder>> it = sessionsByMediator.entrySet().iterator();
        while (it.hasNext()) {
            SessionHolder holder = it.next().getValue();
            if (holder.owns(activity)) {
                holder.destroy();
                it.remove();
            }
        }
    }

    static void refreshActiveStatusIcons() {
        Method update = statusMedUpdateRef;
        if (update == null || Looper.myLooper() != Looper.getMainLooper()) return;
        for (SessionHolder holder : new ArrayList<>(sessionsByMediator.values())) {
            if (!switcherEnabled(holder.ui)) {
                holder.dropdown.dismiss();
                holder.tempEngine = null;
            }
            if (holder.sessionActive) holder.updateSearchHint();
        }
        for (WeakReference<Object> ref : new ArrayList<>(statusByActivity.values())) {
            Object statusMed = ref.get();
            if (statusMed == null) continue;
            try {
                update.invoke(statusMed, 0);
            } catch (Throwable ignored) {}
        }
    }

    @FunctionalInterface
    interface InputReader {
        Object get(Object input) throws ReflectiveOperationException;

        static InputReader bind(String methodKey, String supplierKey) {
            if (ChromeHostResolver.has(methodKey)) {
                Method getter = ChromeHostResolver.require(methodKey);
                return input -> getter.invoke(input);
            }
            Field supplier = ChromeHostResolver.requireField(supplierKey);
            Field value = ChromeHostResolver.requireField("omnibox_supplier_value");
            return input -> value.get(supplier.get(input));
        }
    }

    static void sync(NativeScriptUi ui) {
        if (!switcherEnabled(ui)) {
            // Restore Chrome's own click binding while the status callbacks can still see it.
            try {
                refreshActiveStatusIcons();
                for (Activity activity : new ArrayList<>(searchBoxes.keySet())) stopObservingSearchBox(activity);
                for (SessionHolder holder : new ArrayList<>(sessionsByMediator.values())) holder.destroy();
            } finally {
                sessionsByMediator.clear();
                mediatorCoordinator.clear();
                statusByActivity.clear();
                a11yOverridden.clear();
                statusMedUpdateRef = null;
                HookInstaller.disable(ENTER_ID);
                HookInstaller.disable(BAR_ID);
            }
            return;
        }
        if (installed()) {
            refreshActiveStatusIcons();
            return;
        }
        try {
            Method coordEnter = ChromeHostResolver.require("omnibox_coord_enter");
            Field coordMediator = ChromeHostResolver.requireField("omnibox_coord_mediator");
            Field medInput = ChromeHostResolver.requireField("omnibox_med_input");
            Field medController = ChromeHostResolver.requireField("omnibox_med_controller");
            Field medContext = ChromeHostResolver.requireField("omnibox_med_context");
            Field medProvider = ChromeHostResolver.requireField("omnibox_med_provider");
            Field medTextProvider = ChromeHostResolver.requireField("omnibox_med_text_provider");
            Field medResult = ChromeHostResolver.requireField("omnibox_result");
            Field medLastText = ChromeHostResolver.requireField("omnibox_last_text");
            Field providerProfile = ChromeHostResolver.requireField("omnibox_provider_profile");
            Field providerContents = ChromeHostResolver.requireField("omnibox_provider_contents");
            Field resultMatches = ChromeHostResolver.requireField("omnibox_matches");
            Field matchKeyword = ChromeHostResolver.requireField("omnibox_match_keyword");
            Field siteKeyword = ChromeHostResolver.requireField("omnibox_site_keyword");
            Field siteFullName = ChromeHostResolver.requireField("omnibox_site_full_name");
            Field siteStarterId = ChromeHostResolver.requireField("omnibox_site_starter_id");
            Field inputCurrentUrl = ChromeHostResolver.requireField("omnibox_input_current_url");
            Field inputZeroSuggest = ChromeHostResolver.requireField("omnibox_input_zero_suggest");
            Field controllerNativePtr = ChromeHostResolver.requireField("omnibox_controller_native_ptr");
            Method textGet = ChromeHostResolver.require("omnibox_text_get");
            Method medBegin = ChromeHostResolver.require("omnibox_med_begin");
            InputReader inputGetSite = InputReader.bind("omnibox_input_get_site", "omnibox_site_supplier");
            Method inputSetSite = ChromeHostResolver.require("omnibox_input_set_site");
            InputReader inputUserText = InputReader.bind("omnibox_input_user_text", "omnibox_text_supplier");
            Method inputPageClass = ChromeHostResolver.require("omnibox_input_page_class");
            Method inputSessionMode = ChromeHostResolver.require("omnibox_input_session_mode");
            Method sessionModeFn = ChromeHostResolver.require("omnibox_session_mode_fn");
            Method controllerStart = ChromeHostResolver.require("omnibox_controller_start");
            Method syncJni = ChromeHostResolver.require("omnibox_controller_sync_jni");
            Method medStripKeyword = ChromeHostResolver.has("omnibox_med_strip_keyword")
                    ? ChromeHostResolver.require("omnibox_med_strip_keyword") : null;

            Method fuseboxEnabled = ChromeHostResolver.require("status_fusebox_enabled");
            Method statusMedUpdate = ChromeHostResolver.require("status_med_update");
            Method statusMedSearchIcon = ChromeHostResolver.require("status_med_search_icon");
            Method statusMedSetClick = ChromeHostResolver.require("status_med_set_click");
            Method statusMedVisibility = ChromeHostResolver.require("status_med_visibility");
            Field statusMedModel = ChromeHostResolver.requireField("status_med_model");
            Field statusMedContext = ChromeHostResolver.requireField("status_med_context");
            Field statusMedUrlFocus = statusMedSetClick.getParameterCount() == 2
                    ? null : ChromeHostResolver.requireField("status_med_url_focus");
            Field statusMedDefaultIcon = ChromeHostResolver.requireField("status_med_default_icon");
            Field statusMedSiteIcon = ChromeHostResolver.requireField("status_med_site_icon");
            Field statusMedFuseboxClick = ChromeHostResolver.requireField("status_med_fusebox_click");
            Field statusViewIconImage = ChromeHostResolver.requireField("status_view_icon_image");
            Field statusMedSession = ChromeHostResolver.requireField("status_med_session");
            Field statusSessionInput = ChromeHostResolver.requireField("status_session_input");
            Constructor<?> iconDrawableCtor = ChromeHostResolver.requireConstructor("status_icon_drawable_ctor");
            Constructor<?> iconBitmapCtor = ChromeHostResolver.has("status_icon_bitmap_ctor")
                    ? ChromeHostResolver.requireConstructor("status_icon_bitmap_ctor") : null;
            Field iconBitmapField = ChromeHostResolver.requireField("status_icon_bitmap_field");
            Field iconDrawableField = ChromeHostResolver.requireField("status_icon_drawable_field");
            Field iconTintField = ChromeHostResolver.requireField("status_icon_tint_field");
            Object clickKey = ChromeHostResolver.requireField("status_prop_click_key").get(null);
            Object iconKey = ChromeHostResolver.requireField("status_prop_icon_key").get(null);
            Method modelGet = ChromeHostResolver.require("status_model_get");
            Method modelSet = ChromeHostResolver.require("menu_set");
            Method binderBind = ChromeHostResolver.require("status_binder_bind");

            var methods = new LinkedHashMap<Method, HookInstaller.Callback>();
            Handler main = new Handler(Looper.getMainLooper());
            StatusBridge bridge = new StatusBridge(
                    ui, statusMedUpdate, statusMedSetClick, statusMedVisibility,
                    statusMedModel, statusMedContext, statusMedUrlFocus,
                    statusMedDefaultIcon, statusMedSiteIcon, statusMedFuseboxClick,
                    statusMedSession, statusSessionInput,
                    inputGetSite, siteKeyword, siteFullName, siteStarterId,
                    iconDrawableCtor, iconBitmapCtor, iconBitmapField, iconDrawableField, iconTintField,
                    clickKey, iconKey, modelGet, modelSet);

            // Hook A: Suppress Chrome 159 Fusebox '+' gate only inside focused StatusMediator.l(I), keeping NTP '+'.
            methods.put(fuseboxEnabled, new HookInstaller.Callback(BAR_ID) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    if (Boolean.TRUE.equals(suppressFusebox.get()) && switcherEnabled(ui)) {
                        call.setResult(false);
                    }
                }
            });

            StatusUpdates updates = new StatusUpdates();
            // Confine each batch to a single synchronous tablet status update on the UI thread.
            methods.put(statusMedUpdate, new HookInstaller.Callback(BAR_ID) {
                @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                    if (Looper.myLooper() != Looper.getMainLooper() || updatingStatus) return;
                    updates.begin(call);
                    if (!switcherEnabled(ui)) return;
                    boolean focused = bridge.editing(call.thisObject);
                    boolean tablet = NewTabAddressBar.tabletEngine(safeContext(statusMedContext, call.thisObject),
                            call.thisObject);
                    IconUpdate previous = bridge.iconUpdate;
                    if (!focused && !tablet && previous == null) return;
                    Boolean prev = suppressFusebox.get();
                    IconUpdate update = tablet ? new IconUpdate(statusMedModel.get(call.thisObject)) : null;
                    bridge.iconUpdate = update;
                    suppressFusebox.set(focused);
                    HookInstaller.Call.Cleanup restore = call.cleanup;
                    call.cleanup = () -> {
                        restore.run();
                        if (prev == null) suppressFusebox.remove();
                        else suppressFusebox.set(prev);
                        bridge.iconUpdate = previous;
                        if (update != null) update.finish(binderBind);
                    };
                }

                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || updatingStatus
                            || Looper.myLooper() != Looper.getMainLooper()) return;
                    bridge.onStatusUpdated(call.thisObject);
                }
            });
            methods.put(statusMedSearchIcon, new HookInstaller.Callback(BAR_ID) {
                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || updatingStatus
                            || Looper.myLooper() != Looper.getMainLooper() || updates.includes(call.thisObject)) return;
                    bridge.onStatusUpdated(call.thisObject);
                }
            });

            // Hook C: Ensure StatusView accessibility & clickable=true, focusable=false for SwitcherClickListener.
            methods.put(binderBind, new HookInstaller.Callback(BAR_ID) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    if (bridge.iconUpdate != null && Looper.myLooper() == Looper.getMainLooper()
                            && bridge.iconUpdate.defer(call, iconKey)) call.setResult(null);
                }

                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || call.args.length < 3
                            || (call.args[2] != clickKey && call.args[2] != iconKey)) return;
                    if (!(call.args[1] instanceof View statusView)) return;
                    try {
                        Object listener = modelGet.invoke(call.args[0], clickKey);
                        if (listener instanceof EngineClick) {
                            a11yOverridden.put(statusView, Boolean.TRUE);
                            statusView.setContentDescription(
                                    ModuleStrings.string(statusView.getContext(), R.string.switch_search_engine));
                            statusView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
                            statusView.setClickable(true);
                            statusView.setFocusable(false);
                            statusView.setLongClickable(false);
                            Object iconView = statusViewIconImage.get(statusView);
                            if (iconView instanceof View v) {
                                v.setContentDescription(null);
                                v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                            }
                        } else if (Boolean.TRUE.equals(a11yOverridden.remove(statusView))) {
                            statusView.setContentDescription(null);
                            statusView.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                            Object iconView = statusViewIconImage.get(statusView);
                            if (iconView instanceof View v) {
                                v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            });

            // Hook D: Track Omnibox focus sessions and trigger immediate StatusView icon refresh.
            methods.put(medBegin, new HookInstaller.Callback(BAR_ID) {
                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return;
                    Object med = call.thisObject;
                    Object input = call.args[0];
                    if (input != null) {
                        SessionHolder holder = sessionsByMediator.get(med);
                        if (holder == null) {
                            Activity activity = findActivity(safeContext(medContext, med));
                            if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                                holder = new SessionHolder(ui, activity,
                                        coordEnter, medController, medProvider, medTextProvider,
                                        medResult, medLastText, resultMatches, matchKeyword,
                                        providerProfile, providerContents, textGet, inputGetSite,
                                        inputSetSite, inputUserText, inputPageClass, inputSessionMode,
                                        inputCurrentUrl, inputZeroSuggest, sessionModeFn,
                                        controllerNativePtr, controllerStart, syncJni, main, statusMedUpdate, bridge);
                                sessionsByMediator.put(med, holder);
                            }
                        }
                        if (holder != null) {
                            Object coord = mediatorCoordinator.get(med);
                            if (coord != null) holder.bindCoordinator(coord, med);
                            holder.onSessionChanged(med, input);
                        }
                    } else {
                        SessionHolder holder = sessionsByMediator.get(med);
                        if (holder != null) holder.onSessionChanged(med, null);
                    }
                }
            });

            // Clear any temporary default-search engine once Chrome enters native site-search mode.
            methods.put(inputSetSite, new HookInstaller.Callback(BAR_ID) {
                @Override protected void afterCall(HookInstaller.Call call) {
                    if (call.hasThrowable() || Looper.myLooper() != Looper.getMainLooper()) return;
                    SessionHolder holder = findHolderByInput(call.thisObject);
                    if (holder == null) return;
                    if (call.args[0] != null) holder.onSiteSearchEntered();
                    main.post(holder::updateSearchHint);
                }
            });

            // Hook E: Fast-Enter race fallback for native site-search keyword or temporary engine.
            HookInstaller.Callback enter = new HookInstaller.Callback(ENTER_ID) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    if (Looper.myLooper() != Looper.getMainLooper()) return;
                    if (!switcherEnabled(ui)) return;
                    try {
                        Object coord = call.thisObject;
                        Object mediator = coordMediator.get(coord);
                        SessionHolder holder = null;
                        if (mediator != null) {
                            mediatorCoordinator.put(mediator, coord);
                            holder = sessionsByMediator.get(mediator);
                            if (holder != null) holder.bindCoordinator(coord, mediator);
                        }
                        if (mediator == null) return;
                        Object input = medInput.get(mediator);
                        if (input == null) return;
                        Object siteData = inputGetSite.get(input);
                        String kw;
                        boolean fromTemp;
                        if (siteData != null) {
                            kw = (String) siteKeyword.get(siteData);
                            fromTemp = false;
                        } else if (holder != null && !holder.tempKeyword().isEmpty()) {
                            kw = holder.tempKeyword();
                            fromTemp = true;
                        } else {
                            return;
                        }
                        if (kw == null || kw.isEmpty()) return;
                        Object textProv = medTextProvider.get(mediator);
                        String userText = textProv == null ? "" : (String) textGet.invoke(textProv);
                        if (userText == null) userText = "";
                        if (fromTemp && !shouldInterceptTempQuery(userText, kw)) return;

                        if (matchZeroReady(mediator, medResult, medLastText, resultMatches, matchKeyword, kw, userText)) {
                            return;
                        }
                        Object controller = medController.get(mediator);
                        Object provider = medProvider.get(mediator);
                        if (controller == null || provider == null) return;
                        Object webContents = providerContents.get(provider);
                        long nativePtr = controllerNativePtr.getLong(controller);
                        if (nativePtr == 0) return;
                        runKeywordQuery(syncJni, sessionModeFn, inputPageClass, inputSessionMode,
                                inputCurrentUrl, inputZeroSuggest, nativePtr, webContents, input,
                                kw, userText, userText.length(), true, false);
                        syncLastTextIfMatched(mediator, medResult, medLastText, resultMatches, matchKeyword,
                                kw, userText);
                    } catch (Throwable failure) {
                        HookStatus.error(ENTER_ID, failure);
                    }
                }
            };

            // Hook F: Route non-empty non-URL queries through temporary engine asynchronously.
            methods.put(controllerStart, new HookInstaller.Callback(BAR_ID) {
                @Override protected void beforeCall(HookInstaller.Call call) {
                    if (Looper.myLooper() != Looper.getMainLooper() || !switcherEnabled(ui)) return;
                    if (call.args.length < 4 || call.args[1] == null) return;
                    try {
                        Object input = call.args[1];
                        SessionHolder holder = findHolderByInput(input);
                        if (holder == null) return;
                        String kw = holder.tempKeyword();
                        if (kw.isEmpty()) return;
                        if (inputGetSite.get(input) != null) return;
                        String userText = safeInputUserText(inputUserText, input);
                        if (!shouldInterceptTempQuery(userText, kw)) return;
                        long nativePtr = controllerNativePtr.getLong(call.thisObject);
                        if (nativePtr == 0) return;
                        int cursorArg = call.args[2] instanceof Integer i ? i : userText.length();
                        boolean preventInline = call.args[3] instanceof Boolean b && b;
                        runKeywordQuery(syncJni, sessionModeFn, inputPageClass, inputSessionMode,
                                inputCurrentUrl, inputZeroSuggest, nativePtr, call.args[0], input,
                                kw, userText, cursorArg, preventInline, true);
                        call.setResult(null);
                    } catch (Throwable failure) {
                        HookStatus.error(BAR_ID, failure);
                    }
                }
            });

            // Hook G: Strip temporary engine keyword prefix from refine arrow / fillIntoEdit results.
            if (medStripKeyword != null) {
                methods.put(medStripKeyword, new HookInstaller.Callback(BAR_ID) {
                    @Override protected void afterCall(HookInstaller.Call call) {
                        if (call.hasThrowable() || !switcherEnabled(ui)) return;
                        SessionHolder holder = sessionsByMediator.get(call.thisObject);
                        if (holder == null) return;
                        String kw = holder.tempKeyword();
                        if (kw.isEmpty()) return;
                        if (call.getResult() instanceof String text) {
                            String stripped = stripKeywordPrefix(text, kw);
                            if (!stripped.equals(text)) call.setResult(stripped);
                        }
                    }
                });
            }

            if (methods.size() != (medStripKeyword == null ? 7 : 8))
                throw new IllegalStateException("Overlapping omnibox methods");
            HookInstaller.optionalGroup(methods, fuseboxEnabled, statusMedUpdate);
            HookInstaller.optionalMethod(coordEnter, enter);
            statusMedUpdateRef = statusMedUpdate;
        } catch (Throwable failure) {
            if (HookInstaller.disable(ENTER_ID)) HookStatus.failed(ENTER_ID, failure);
            if (HookInstaller.disable(BAR_ID)) HookStatus.failed(BAR_ID, failure);
            return;
        }
        onActivityResumed(ChromeUiHooks.lastResumedActivity(), ui);
    }

    static boolean switcherEnabled(NativeScriptUi ui) {
        return ui.store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES)
                && ui.store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR)
                && SearchEnginePolicy.switcherReady();
    }

    private static Context safeContext(Field field, Object owner) {
        try {
            Object value = field.get(owner);
            return value instanceof Context c ? c : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean matchZeroReady(Object mediator, Field medResult, Field medLastText,
            Field resultMatches, Field matchKeyword, String keyword, String userText)
            throws IllegalAccessException {
        Object last = medLastText.get(mediator);
        if (!(last instanceof String lastStr) || !lastStr.trim().equals(userText.trim())) return false;
        Object result = medResult.get(mediator);
        if (result == null) return false;
        Object listObj = resultMatches.get(result);
        if (!(listObj instanceof List<?> list) || list.isEmpty()) return false;
        Object first = list.get(0);
        if (first == null) return false;
        return keyword.equals(matchKeyword.get(first));
    }

    static boolean shouldInterceptTempQuery(String userText, String keyword) {
        if (keyword == null || keyword.isEmpty() || userText == null) return false;
        if (userText.trim().isEmpty()) return false;
        if (OmniboxEngineDropdown.looksLikeUrl(userText)) return false;
        return !userText.startsWith(keyword + " ");
    }

    static String stripKeywordPrefix(String text, String keyword) {
        if (text == null || keyword == null || keyword.isEmpty()) return text;
        String prefix = keyword + " ";
        return text.startsWith(prefix) ? text.substring(prefix.length()) : text;
    }

    private static SessionHolder findHolderByInput(Object input) {
        if (input == null) return null;
        for (SessionHolder holder : sessionsByMediator.values()) {
            if (holder.input == input) return holder;
        }
        return null;
    }

    private static String safeInputUserText(InputReader inputUserText, Object input) {
        if (input == null) return "";
        try {
            Object val = inputUserText.get(input);
            return val instanceof String s ? s : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static void syncLastTextIfMatched(Object mediator, Field medResult, Field medLastText,
            Field resultMatches, Field matchKeyword, String keyword, String userText) {
        try {
            Object result = medResult.get(mediator);
            if (result == null) return;
            Object listObj = resultMatches.get(result);
            if (!(listObj instanceof List<?> list) || list.isEmpty()) return;
            Object first = list.get(0);
            if (first != null && keyword.equals(matchKeyword.get(first))) {
                medLastText.set(mediator, userText);
            }
        } catch (IllegalAccessException ignored) {}
    }

    private static void runKeywordQuery(Method syncJni, Method sessionModeFn,
            Method inputPageClass, Method inputSessionMode, Field inputCurrentUrl,
            Field inputZeroSuggest, long nativePtr, Object webContents, Object input,
            String keyword, String userText, int cursorArg, boolean preventInline,
            boolean wantAsync) throws Exception {
        String fullText = keyword + " " + userText;
        int cursor = cursorArg >= 0
                ? Math.min(cursorArg, userText.length()) + keyword.length() + 1
                : -1;
        int pageClass = (Integer) inputPageClass.invoke(input);
        int rawMode = (Integer) inputSessionMode.invoke(input);
        boolean zeroSuggest = inputZeroSuggest.getBoolean(input);
        int sessionMode = (Integer) sessionModeFn.invoke(null, rawMode, zeroSuggest);
        Object currentUrl = inputCurrentUrl.get(input);
        syncJni.invoke(null, cursor, pageClass, sessionMode, nativePtr, webContents, fullText,
                null, currentUrl, preventInline, true, true, wantAsync);
    }

    private static Activity findActivity(Context context) {
        Context current = context;
        for (int i = 0; i < 16 && current != null; i++) {
            if (current instanceof Activity a) return a;
            if (!(current instanceof ContextWrapper w)) break;
            Context base = w.getBaseContext();
            if (base == current) break;
            current = base;
        }
        return ChromeUiHooks.lastResumedActivity();
    }

    static boolean hasEngineClick(View slot) {
        return a11yOverridden.containsKey(slot);
    }

    private interface EngineClick extends View.OnClickListener {}

    private static final class SwitcherClickListener implements EngineClick {
        private final WeakReference<SessionHolder> holderRef;

        SwitcherClickListener(SessionHolder holder) {
            this.holderRef = new WeakReference<>(holder);
        }

        @Override public void onClick(View anchor) {
            SessionHolder holder = holderRef.get();
            if (holder != null) holder.onIconClicked(anchor);
        }
    }

    record SiteSearchInfo(String keyword, String fullName, int starterPackId) {
        boolean isStarterPack() {
            return starterPackId != 0 || (keyword != null && keyword.startsWith("@"));
        }

        String displayName() {
            if (fullName != null && !fullName.trim().isEmpty()) return fullName.trim();
            return keyword == null ? "" : keyword.trim();
        }
    }

    enum StatusIconChoice {
        USE_NATIVE_SITE_ICON,
        KEEP_HOST_ICON,
        RESOLVE_ENGINE,
        SITE_MONOGRAM
    }

    record IconPlan(StatusIconChoice choice, Engine engine, String monogramLabel, String cacheKeyword) {}

    static Engine findEngineByKeyword(List<Engine> engines, String keyword) {
        if (engines == null || keyword == null || keyword.isEmpty()) return null;
        for (Engine engine : engines) {
            if (engine != null && keyword.equals(engine.keyword())) return engine;
        }
        for (Engine engine : engines) {
            if (engine != null && keyword.equalsIgnoreCase(engine.keyword())) return engine;
        }
        return null;
    }

    static IconPlan planStatusIcon(SiteSearchInfo site, boolean hasNativeSiteIcon,
            Engine tempEngine, Engine defaultEngine, List<Engine> engines) {
        if (site != null) {
            if (hasNativeSiteIcon) {
                return new IconPlan(StatusIconChoice.USE_NATIVE_SITE_ICON, null, "", site.keyword());
            }
            if (site.isStarterPack()) {
                return new IconPlan(StatusIconChoice.KEEP_HOST_ICON, null, "", site.keyword());
            }
            Engine matched = findEngineByKeyword(engines, site.keyword());
            if (matched != null) {
                return new IconPlan(StatusIconChoice.RESOLVE_ENGINE, matched,
                        matched.displayName(), matched.keyword());
            }
            return new IconPlan(StatusIconChoice.SITE_MONOGRAM, null,
                    site.displayName(), site.keyword());
        }
        Engine target = tempEngine != null ? tempEngine : defaultEngine;
        if (target == null) {
            return new IconPlan(StatusIconChoice.KEEP_HOST_ICON, null, "", "");
        }
        return new IconPlan(StatusIconChoice.RESOLVE_ENGINE, target,
                target.displayName(), target.keyword());
    }

    // The new-tab search box is separate from the editable address bar. Only
    // shorten a named Chrome hint. Never edit the field text or a generic hint.
    static void shortenNamedHint(TextView box) {
        if (box.length() != 0 || box.getHint() == null) return;
        String text = box.getHint().toString();
        String suffix;
        if (text.startsWith("在 ") && text.endsWith(" 中搜索或输入网址")) {
            suffix = "或输入网址";
        } else if (text.startsWith("Search ") && text.endsWith(" or type URL")) {
            suffix = " or type URL";
        } else if (text.startsWith("Search ") && text.endsWith(" or enter URL")) {
            suffix = " or enter URL";
        } else {
            return;
        }
        int end = text.length() - suffix.length();
        int prefix = text.startsWith("Search ") ? "Search ".length() : "在  中搜索".length();
        if (end > prefix) box.setHint(text.substring(0, end));
    }

    // Chrome creates the NTP search box after the first toolbar update and
    // can replace it when changing tabs. Observe only the resumed window.
    private static final WeakHashMap<Activity, SearchBoxObserver> searchBoxes = new WeakHashMap<>();

    static void onActivityResumed(Activity activity, NativeScriptUi ui) {
        if (activity == null || !installed() || !switcherEnabled(ui)
                || !"org.chromium.chrome.browser.ChromeTabbedActivity".equals(activity.getClass().getName())
                || searchBoxes.containsKey(activity)) return;
        int id = ChromeBottomBarHooks.hostId(activity, "search_box_text");
        if (id == 0) return;
        View root = activity.getWindow().getDecorView();
        SearchBoxObserver observer = new SearchBoxObserver(root, id);
        searchBoxes.put(activity, observer);
        root.getViewTreeObserver().addOnGlobalLayoutListener(observer);
        observer.onGlobalLayout();
    }

    private static void stopObservingSearchBox(Activity activity) {
        SearchBoxObserver observer = searchBoxes.remove(activity);
        if (observer == null) return;
        var tree = activity.getWindow().getDecorView().getViewTreeObserver();
        if (tree.isAlive()) tree.removeOnGlobalLayoutListener(observer);
    }

    private static final class SearchBoxObserver implements android.view.ViewTreeObserver.OnGlobalLayoutListener {
        private final WeakReference<View> root;
        private final int id;
        private WeakReference<TextView> field = new WeakReference<>(null);

        SearchBoxObserver(View root, int id) {
            this.root = new WeakReference<>(root);
            this.id = id;
        }

        @Override public void onGlobalLayout() {
            View view = root.get();
            if (view == null) return;
            TextView box = field.get();
            if (box == null || !box.isAttachedToWindow()) {
                if (!(view.findViewById(id) instanceof TextView current)) return;
                box = current;
                field = new WeakReference<>(current);
            }
            shortenNamedHint(box);
        }
    }

    private static final class StatusBridge {
        private IconUpdate iconUpdate;
        private final NativeScriptUi ui;
        private final Method statusMedUpdate, statusMedSetClick, statusMedVisibility;
        private final Field statusMedModel, statusMedContext, statusMedUrlFocus;
        private final Field statusMedDefaultIcon, statusMedSiteIcon, statusMedFuseboxClick;
        private final Field statusMedSession, statusSessionInput;
        private final InputReader inputGetSite;
        private final Field siteKeyword, siteFullName, siteStarterId;
        private final Constructor<?> iconDrawableCtor, iconBitmapCtor;
        private final Field iconBitmapField, iconDrawableField, iconTintField;
        private final Object clickKey, iconKey;
        private final Method modelGet, modelSet;

        StatusBridge(NativeScriptUi ui, Method statusMedUpdate, Method statusMedSetClick,
                Method statusMedVisibility, Field statusMedModel, Field statusMedContext,
                Field statusMedUrlFocus, Field statusMedDefaultIcon, Field statusMedSiteIcon,
                Field statusMedFuseboxClick, Field statusMedSession, Field statusSessionInput,
                InputReader inputGetSite, Field siteKeyword, Field siteFullName, Field siteStarterId,
                Constructor<?> iconDrawableCtor, Constructor<?> iconBitmapCtor,
                Field iconBitmapField, Field iconDrawableField, Field iconTintField,
                Object clickKey, Object iconKey, Method modelGet, Method modelSet) {
            this.ui = ui;
            this.statusMedUpdate = statusMedUpdate;
            this.statusMedSetClick = statusMedSetClick;
            this.statusMedVisibility = statusMedVisibility;
            this.statusMedModel = statusMedModel;
            this.statusMedContext = statusMedContext;
            this.statusMedUrlFocus = statusMedUrlFocus;
            this.statusMedDefaultIcon = statusMedDefaultIcon;
            this.statusMedSiteIcon = statusMedSiteIcon;
            this.statusMedFuseboxClick = statusMedFuseboxClick;
            this.statusMedSession = statusMedSession;
            this.statusSessionInput = statusSessionInput;
            this.inputGetSite = inputGetSite;
            this.siteKeyword = siteKeyword;
            this.siteFullName = siteFullName;
            this.siteStarterId = siteStarterId;
            this.iconDrawableCtor = iconDrawableCtor;
            this.iconBitmapCtor = iconBitmapCtor;
            this.iconBitmapField = iconBitmapField;
            this.iconDrawableField = iconDrawableField;
            this.iconTintField = iconTintField;
            this.clickKey = clickKey;
            this.iconKey = iconKey;
            this.modelGet = modelGet;
            this.modelSet = modelSet;
        }

        void onStatusUpdated(Object statusMed) {
            try {
                Context ctx = safeContext(statusMedContext, statusMed);
                Activity activity = findActivity(ctx);
                if (activity != null) {
                    statusByActivity.put(activity, new WeakReference<>(statusMed));
                }
                boolean urlHasFocus = editing(statusMed);
                if (!urlHasFocus) NewTabAddressBar.checkTabletSelection(activity);
                boolean enabled = switcherEnabled(ui);
                if (!enabled && a11yOverridden.isEmpty()) return;
                Object model = statusMedModel.get(statusMed);
                if (model == null) return;
                Object currentClick = modelGet.invoke(model, clickKey);
                if (!enabled) {
                    // Chrome can retain the previous click property across focus changes.
                    // Clear only our listener so the binder also resets its accessibility label.
                    if (currentClick instanceof EngineClick) setEngineClick(statusMed, null);
                    return;
                }
                Object fuseboxClick = statusMedFuseboxClick.get(statusMed);
                boolean replaceable = currentClick == null || currentClick instanceof EngineClick
                        || (fuseboxClick != null && currentClick == fuseboxClick);
                if (!replaceable) return;
                if (!urlHasFocus) {
                    if (NewTabAddressBar.tabletEngine(ctx, statusMed) || NewTabAddressBar.idleEngine(statusMed)) {
                        bindIdleEngine(statusMed, currentClick);
                    }
                    return;
                }
                SessionHolder holder = findHolderForStatus(statusMed, activity);
                if (holder == null) return;
                holder.syncProfileIfNeeded();
                if (!holder.canSwitch()) return;

                SiteSearchInfo site = readSiteInfo(holder.input);
                if (site != null) holder.onSiteSearchEntered();
                Object nativeSiteIcon = site != null ? statusMedSiteIcon.get(statusMed) : null;
                IconPlan plan = planStatusIcon(site, nativeSiteIcon != null,
                        holder.tempEngine, holder.defaultEngine(), holder.engines);
                Object resolved = switch (plan.choice()) {
                    case USE_NATIVE_SITE_ICON -> nativeSiteIcon;
                    case KEEP_HOST_ICON -> null;
                    case RESOLVE_ENGINE -> resolveEngineIcon(holder, statusMed, ctx, plan.engine(),
                            site == null && holder.tempEngine == null && plan.engine().isDefault());
                    case SITE_MONOGRAM -> resolveSiteMonogram(holder, ctx,
                            plan.cacheKeyword(), plan.monogramLabel());
                };
                updatingStatus = true;
                try {
                    if (resolved != null) modelSet.invoke(model, iconKey, resolved);
                    setEngineClick(statusMed, holder.clickListener);
                    if (statusMedVisibility.getParameterCount() == 0) statusMedVisibility.invoke(statusMed);
                    else statusMedVisibility.invoke(statusMed, false);
                } finally {
                    updatingStatus = false;
                }
            } catch (Throwable failure) {
                HookStatus.error(BAR_ID, failure);
            }
        }

        private boolean editing(Object status) throws IllegalAccessException {
            return statusMedUrlFocus == null ? statusMedSession.get(status) != null
                    : statusMedUrlFocus.getBoolean(status);
        }

        private void setEngineClick(Object status, View.OnClickListener listener) throws ReflectiveOperationException {
            // Only the regular omnibox and NTP replace the search engine icon, never Hub or tab search.
            if (statusMedSetClick.getParameterCount() == 1) statusMedSetClick.invoke(status, listener);
            else statusMedSetClick.invoke(status, listener, false);
        }

        private void bindIdleEngine(Object status, Object currentClick) throws Exception {
            if (currentClick instanceof IdleEngineClick) return;
            updatingStatus = true;
            try {
                setEngineClick(status, new IdleEngineClick());
            } finally {
                updatingStatus = false;
            }
        }

        private final class IdleEngineClick implements EngineClick {
            @Override public void onClick(View anchor) {
                NewTabAddressBar.openSwitcher(ui, anchor);
            }
        }

        private SiteSearchInfo readSiteInfo(Object input) {
            if (input == null) return null;
            try {
                return siteInfo(inputGetSite.get(input));
            } catch (Throwable ignored) {
                return null;
            }
        }

        private SiteSearchInfo siteInfo(Object siteData) throws IllegalAccessException {
            if (siteData == null) return null;
            String kw = siteKeyword.get(siteData) instanceof String s ? s : "";
            if (kw.isEmpty()) return null;
            String fullName = siteFullName.get(siteData) instanceof String s ? s : "";
            return new SiteSearchInfo(kw, fullName, siteStarterId.getInt(siteData));
        }

        private SessionHolder findHolderForStatus(Object statusMed, Activity activity) {
            try {
                Object session = statusMedSession.get(statusMed);
                Object statusInput = session == null ? null : statusSessionInput.get(session);
                if (statusInput != null) {
                    for (SessionHolder holder : sessionsByMediator.values()) {
                        if (holder.input == statusInput) return holder;
                    }
                }
            } catch (Throwable ignored) {}
            if (activity != null) {
                for (SessionHolder holder : sessionsByMediator.values()) {
                    if (holder.owns(activity) && holder.sessionActive) return holder;
                }
            }
            return null;
        }

        private Object resolveEngineIcon(SessionHolder holder, Object statusMed, Context ctx,
                Engine engine, boolean allowDefaultHostIcon) throws Exception {
            if (allowDefaultHostIcon) {
                Object candidate = statusMedDefaultIcon.get(statusMed);
                if (!isMonochromeFallback(candidate)) {
                    return candidate;
                }
            }
            Bitmap builtIn = SearchEnginePolicy.builtInIcon(engine.templateUrl());
            if (builtIn != null && !builtIn.isRecycled()) {
                return bitmapIcon(ctx, builtIn);
            }
            Bitmap cached = holder.dropdown.cachedIcon(engine.keyword());
            if (cached != null) {
                return bitmapIcon(ctx, cached);
            }
            holder.ensureIconFetched(engine, statusMed);
            return buildMonogramIcon(holder, ctx, engine.displayName());
        }

        private Object resolveSiteMonogram(SessionHolder holder, Context ctx,
                String cacheKeyword, String label) throws Exception {
            Bitmap cached = holder.dropdown.cachedIcon(cacheKeyword);
            if (cached != null) {
                return bitmapIcon(ctx, cached);
            }
            return buildMonogramIcon(holder, ctx, label);
        }

        private Object bitmapIcon(Context context, Bitmap bitmap) throws ReflectiveOperationException {
            if (iconBitmapCtor != null) return iconBitmapCtor.newInstance(bitmap);
            return iconDrawableCtor.newInstance(new BitmapDrawable(context.getResources(), bitmap));
        }

        private Object buildMonogramIcon(SessionHolder holder, Context ctx, String label)
                throws Exception {
            Context drawCtx = ctx != null ? ctx : holder.activityRef.get();
            int sizePx = drawCtx != null ? NativeUi.dp(drawCtx, 20) : 60;
            Drawable mono = OmniboxEngineDropdown.MonogramDrawable.tonal(
                    drawCtx, SearchEnginePolicy.isOffTheRecord(holder.profile), label, sizePx);
            return iconDrawableCtor.newInstance(mono);
        }

        private boolean isMonochromeFallback(Object iconRes) {
            if (iconRes == null) return true;
            try {
                if (iconBitmapField.get(iconRes) != null) return false;
                if (iconDrawableField.get(iconRes) != null) return false;
                return iconTintField.getInt(iconRes) != 0;
            } catch (IllegalAccessException ignored) {
                return true;
            }
        }
    }

    static void confirmDefault(NativeScriptUi ui, Activity activity, Object service, Engine engine, Runnable onChanged) {
        if (service == null || engine.isDefault()) return;
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (SearchEnginePolicy.isDefaultSearchManaged(service)) {
            Toast.makeText(activity, ModuleStrings.string(activity, R.string.search_engine_managed_hint),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        Dialog dialog = ui.dialog(activity, ModuleStrings.string(activity, R.string.set_default_engine_title), false);
        Context ctx = dialog.getContext();
        LinearLayout box = NativeUi.dialogContainer(ctx);
        box.addView(NativeUi.dialogTitle(ctx,
                ModuleStrings.forHost(activity).getString(R.string.set_default_engine_prompt, engine.displayName()), false),
                new LinearLayout.LayoutParams(-1, -2));
        LinearLayout actions = NativeUi.dialogActions(ctx, false);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(-1, -2);
        actionsLp.topMargin = NativeUi.dp(ctx, 20);
        Button cancel = ui.material.tonalButton(ctx);
        cancel.setText(ModuleStrings.string(activity, R.string.cancel));
        cancel.setOnClickListener(v -> dialog.dismiss());
        Button confirm = ui.material.button(ctx, true);
        confirm.setText(ModuleStrings.string(activity, R.string.set_as_default));
        confirm.setOnClickListener(v -> {
            dialog.dismiss();
            if (SearchEnginePolicy.setDefaultSearchEngine(service, engine.keyword())) {
                onChanged.run();
            }
        });
        actions.addView(cancel);
        actions.addView(confirm);
        box.addView(actions, actionsLp);
        NativeUi.presentDialog(activity, dialog, box, NativeUi.DIALOG_COMPACT);
    }

    // Restore only a hint we still own. Chrome may already have switched to site search.
    static final class SearchHint {
        private CharSequence previous;
        private String applied;

        void apply(TextView bar, SiteSearchInfo site) {
            if (bar.length() != 0) return;
            if (site != null && (site.isStarterPack() || site.displayName().isEmpty())) {
                restore(bar);
                return;
            }
            var strings = ModuleStrings.forHost(bar.getContext());
            String hint = site == null ? strings.getString(R.string.omnibox_search_hint)
                    : strings.getString(R.string.omnibox_site_search_hint, site.displayName());
            if (android.text.TextUtils.equals(bar.getHint(), hint)) return;
            if (applied == null || !android.text.TextUtils.equals(bar.getHint(), applied)) previous = bar.getHint();
            applied = hint;
            bar.setHint(hint);
        }

        void restore(TextView bar) {
            if (applied != null && android.text.TextUtils.equals(bar.getHint(), applied)) {
                bar.setHint(previous);
            }
            previous = null;
            applied = null;
        }
    }

    private static final class SessionHolder {
        private final NativeScriptUi ui;
        private final WeakReference<Activity> activityRef;
        private final Method coordEnter;
        private final Field medController, medProvider, medTextProvider;
        private final Field medResult, medLastText, resultMatches, matchKeyword;
        private final Field providerProfile, providerContents;
        private final Method textGet, inputSetSite;
        private final InputReader inputGetSite, inputUserText;
        private final Method inputPageClass, inputSessionMode;
        private final Field inputCurrentUrl, inputZeroSuggest, controllerNativePtr;
        private final Method sessionModeFn, controllerStart, syncJni, statusMedUpdate;
        private final Handler main;
        private final StatusBridge bridge;
        private final OmniboxEngineDropdown dropdown;
        private final SwitcherClickListener clickListener;
        private final Set<String> pendingIconKeys = new HashSet<>();

        private Object coordinator;
        private Object mediator;
        private Object input;
        private Object service;
        private Object observer;
        private Object profile;
        private List<Engine> engines = List.of();
        private boolean sessionActive;
        private Engine tempEngine;
        private NewTabAddressBar.Selection selection;
        private final SearchHint searchHint = new SearchHint();
        private WeakReference<TextView> watchedUrlBar = new WeakReference<>(null);
        private TextWatcher hintWatcher;

        SessionHolder(NativeScriptUi ui, Activity activity,
                Method coordEnter, Field medController, Field medProvider, Field medTextProvider,
                Field medResult, Field medLastText, Field resultMatches, Field matchKeyword,
                Field providerProfile, Field providerContents, Method textGet, InputReader inputGetSite,
                Method inputSetSite, InputReader inputUserText, Method inputPageClass,
                Method inputSessionMode, Field inputCurrentUrl, Field inputZeroSuggest,
                Method sessionModeFn, Field controllerNativePtr, Method controllerStart,
                Method syncJni, Handler main, Method statusMedUpdate, StatusBridge bridge) {
            this.ui = ui;
            this.activityRef = new WeakReference<>(activity);
            this.coordEnter = coordEnter;
            this.medController = medController;
            this.medProvider = medProvider;
            this.medTextProvider = medTextProvider;
            this.medResult = medResult;
            this.medLastText = medLastText;
            this.resultMatches = resultMatches;
            this.matchKeyword = matchKeyword;
            this.providerProfile = providerProfile;
            this.providerContents = providerContents;
            this.textGet = textGet;
            this.inputGetSite = inputGetSite;
            this.inputSetSite = inputSetSite;
            this.inputUserText = inputUserText;
            this.inputPageClass = inputPageClass;
            this.inputSessionMode = inputSessionMode;
            this.inputCurrentUrl = inputCurrentUrl;
            this.inputZeroSuggest = inputZeroSuggest;
            this.sessionModeFn = sessionModeFn;
            this.controllerNativePtr = controllerNativePtr;
            this.controllerStart = controllerStart;
            this.syncJni = syncJni;
            this.main = main;
            this.bridge = bridge;
            this.statusMedUpdate = statusMedUpdate;
            this.clickListener = new SwitcherClickListener(this);
            this.dropdown = new OmniboxEngineDropdown(activity,
                    new OmniboxEngineDropdown.IconLoader() {
                        @Override public Bitmap builtIn(Engine engine) {
                            return SearchEnginePolicy.builtInIcon(engine.templateUrl());
                        }
                        @Override public void fetch(Engine engine, Consumer<Bitmap> callback) {
                            SearchEnginePolicy.fetchIcon(profile, engine.templateUrl(), main, callback);
                        }
                    },
                    this::handleSelect,
                    this::handleLongPress,
                    this::handleManage);
        }

        boolean owns(Activity activity) {
            return activityRef.get() == activity;
        }

        void bindCoordinator(Object coord, Object med) {
            this.coordinator = coord;
            this.mediator = med;
        }

        void onSessionChanged(Object med, Object newInput) {
            boolean inputChanged = newInput != this.input;
            this.mediator = med;
            this.input = newInput;
            this.sessionActive = newInput != null;
            if (!sessionActive) {
                selection = null;
                tempEngine = null;
                detachHintWatcher();
                dropdown.dismiss();
                detachObserver();
                return;
            }
            if (inputChanged) {
                selection = NewTabAddressBar.takeSelection(activityRef.get());
                tempEngine = null;
                detachHintWatcher();
            }
            refreshProfileAndEngines();
            updateSearchHint();
            refreshStatusIcon();
            Runnable refresh = () -> {
                if (!sessionActive || input != newInput) return;
                syncProfileIfNeeded();
                updateSearchHint();
                refreshStatusIcon();
            };
            main.post(refresh);
            main.postDelayed(refresh, 60);
        }

        void onActivityPaused() {
            dropdown.dismiss();
        }

        void destroy() {
            sessionActive = false;
            tempEngine = null;
            detachHintWatcher();
            dropdown.dismiss();
            detachObserver();
            pendingIconKeys.clear();
        }

        boolean canSwitch() {
            int pageClass = 0;
            if (input != null) {
                try { pageClass = (Integer) inputPageClass.invoke(input); }
                catch (Throwable ignored) {}
            }
            return OmniboxEngineDropdown.shouldShow(
                    ui.store.chrome(ChromeFlag.CUSTOM_SEARCH_ENGINES)
                            && ui.store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR),
                    SearchEnginePolicy.switcherReady(),
                    pageClass,
                    engines.size(),
                    sessionActive);
        }

        Engine defaultEngine() {
            for (Engine engine : engines) {
                if (engine.isDefault()) return engine;
            }
            return null;
        }

        void onSiteSearchEntered() {
            tempEngine = null;
            updateSearchHint();
        }

        String tempKeyword() {
            return tempEngine != null && tempEngine.keyword() != null ? tempEngine.keyword() : "";
        }

        String activeKeyword() {
            if (input != null) {
                try {
                    String siteKw = readSiteKeyword(inputGetSite.get(input));
                    if (!siteKw.isEmpty()) return siteKw;
                } catch (Throwable ignored) {}
            }
            return tempKeyword();
        }

        void onIconClicked(View anchor) {
            if (!sessionActive || !switcherEnabled(ui)) return;
            syncProfileIfNeeded();
            if (!canSwitch()) return;
            dropdown.toggle(anchor, engines, activeKeyword(), SearchEnginePolicy.isOffTheRecord(profile));
        }

        void ensureIconFetched(Engine engine, Object statusMed) {
            String kw = engine.keyword();
            if (kw == null || kw.isEmpty() || profile == null || !pendingIconKeys.add(kw)) return;
            WeakReference<Object> statusRef = new WeakReference<>(statusMed);
            SearchEnginePolicy.fetchIcon(profile, engine.templateUrl(), main, bmp -> {
                pendingIconKeys.remove(kw);
                if (bmp == null || bmp.isRecycled()) return;
                dropdown.cacheIcon(kw, bmp);
                Object live = statusRef.get();
                if (live != null && sessionActive) {
                    try { statusMedUpdate.invoke(live, 0); }
                    catch (Throwable ignored) {}
                }
            });
        }

        private void refreshStatusIcon() {
            Activity activity = activityRef.get();
            if (activity == null) return;
            WeakReference<Object> ref = statusByActivity.get(activity);
            Object statusMed = ref == null ? null : ref.get();
            if (statusMed == null) return;
            try {
                statusMedUpdate.invoke(statusMed, 0);
            } catch (Throwable ignored) {}
        }

        private void syncProfileIfNeeded() {
            if (!sessionActive || mediator == null) return;
            try {
                Object provider = medProvider.get(mediator);
                if (provider == null) return;
                Object liveProfile = providerProfile.get(provider);
                if (liveProfile == null) return;
                if (liveProfile != this.profile || this.service == null) {
                    refreshProfileAndEngines();
                }
            } catch (Throwable ignored) {}
        }

        private void refreshProfileAndEngines() {
            if (mediator == null || !ui.store.chrome(ChromeFlag.OMNIBOX_ENGINE_BAR)) return;
            try {
                Object provider = medProvider.get(mediator);
                if (provider == null) return;
                Object nextProfile = providerProfile.get(provider);
                if (nextProfile == null) return;
                boolean profileChanged = nextProfile != this.profile;
                this.profile = nextProfile;
                Object nextService = SearchEnginePolicy.templateUrlService(nextProfile);
                if (nextService == null) return;
                if (profileChanged || nextService != this.service) {
                    detachObserver();
                    dropdown.clearIconCache();
                    pendingIconKeys.clear();
                    this.service = nextService;
                    this.observer = SearchEnginePolicy.addObserver(nextService, () -> main.post(this::reloadEngines));
                }
                SearchEnginePolicy.runWhenLoaded(nextService, this::reloadEngines);
            } catch (Throwable failure) {
                HookStatus.error(BAR_ID, failure);
            }
        }

        private void reloadEngines() {
            if (service == null) return;
            engines = SearchEnginePolicy.loadEngines(service);
            if (selection != null && !engines.isEmpty()) {
                NewTabAddressBar.Selection pending = selection;
                selection = null;
                try {
                    if (sessionActive && canSwitch() && !SearchEnginePolicy.isOffTheRecord(profile)
                            && inputGetSite.get(input) == null) {
                        Engine selected = pending.resolve(ui, activityRef.get(), engines);
                        if (selected != null) tempEngine = selected;
                    }
                } catch (Exception | LinkageError failure) {
                    HookStatus.error(BAR_ID, failure);
                }
            }
            if (tempEngine != null) {
                String kw = tempKeyword();
                Engine matched = null;
                for (Engine engine : engines) {
                    if (kw.equals(engine.keyword())) {
                        matched = engine;
                        break;
                    }
                }
                if (matched == null || matched.isDefault()) {
                    tempEngine = null;
                } else {
                    tempEngine = matched;
                }
            }
            prewarmIcons();
            updateSearchHint();
            refreshStatusIcon();
        }

        private void prewarmIcons() {
            if (profile == null || engines.isEmpty()) return;
            for (Engine engine : engines) {
                String kw = engine.keyword();
                if (kw == null || kw.isEmpty()) continue;
                Bitmap builtIn = SearchEnginePolicy.builtInIcon(engine.templateUrl());
                if (builtIn != null && !builtIn.isRecycled()) continue;
                if (dropdown.cachedIcon(kw) != null) continue;
                if (!pendingIconKeys.add(kw)) continue;
                SearchEnginePolicy.fetchIcon(profile, engine.templateUrl(), main, bmp -> {
                    pendingIconKeys.remove(kw);
                    if (bmp == null || bmp.isRecycled()) return;
                    dropdown.cacheIcon(kw, bmp);
                });
            }
        }

        private void detachObserver() {
            if (service != null && observer != null) {
                SearchEnginePolicy.removeObserver(service, observer);
            }
            observer = null;
            service = null;
        }

        private void handleSelect(Engine engine, boolean wasActive) {
            if (mediator == null || input == null) return;
            try {
                String userText = currentUserText();
                boolean direct = ui.store.chrome(ChromeFlag.OMNIBOX_ENGINE_DIRECT_SEARCH);
                boolean targetDefault = engine.isDefault() || wasActive;
                if (inputGetSite.get(input) != null) {
                    inputSetSite.invoke(input, (Object) null);
                }

                if (direct && !targetDefault && shouldInterceptTempQuery(userText, engine.keyword())) {
                    tempEngine = engine;
                    refreshStatusIcon();
                    Object controller = medController.get(mediator);
                    Object provider = medProvider.get(mediator);
                    Object coord = coordinator != null ? coordinator : mediatorCoordinator.get(mediator);
                    if (controller != null && provider != null) {
                        Object webContents = providerContents.get(provider);
                        long nativePtr = controllerNativePtr.getLong(controller);
                        if (nativePtr != 0) {
                            runKeywordQuery(syncJni, sessionModeFn, inputPageClass, inputSessionMode,
                                    inputCurrentUrl, inputZeroSuggest, nativePtr, webContents, input,
                                    engine.keyword(), userText, userText.length(), true, false);
                            syncLastTextIfMatched(mediator, medResult, medLastText, resultMatches,
                                    matchKeyword, engine.keyword(), userText);
                        }
                        if (coord != null) {
                            coordEnter.invoke(coord, 0, SystemClock.uptimeMillis());
                        } else {
                            submitViaUrlBar();
                        }
                    }
                    return;
                }

                tempEngine = targetDefault ? null : engine;
                refreshStatusIcon();
                if (!userText.trim().isEmpty() && !OmniboxEngineDropdown.looksLikeUrl(userText)) {
                    Object controller = medController.get(mediator);
                    Object provider = medProvider.get(mediator);
                    if (controller != null && provider != null) {
                        Object webContents = providerContents.get(provider);
                        controllerStart.invoke(controller, webContents, input, userText.length(), false);
                    }
                }
            } catch (Throwable failure) {
                HookStatus.error(BAR_ID, failure);
            }
        }

        private void updateSearchHint() {
            if (!sessionActive || !switcherEnabled(ui)) {
                detachHintWatcher();
                return;
            }
            TextView bar = findUrlBar();
            if (bar == null) return;
            attachHintWatcher(bar);
            if (bar.length() != 0) return;
            try {
                Object data = inputGetSite.get(input);
                SiteSearchInfo site = data == null ? null : bridge.siteInfo(data);
                if (data != null && site == null) searchHint.restore(bar);
                else searchHint.apply(bar, site);
            } catch (ReflectiveOperationException | RuntimeException failure) {
                searchHint.restore(bar);
            }
        }

        private void attachHintWatcher(TextView urlBar) {
            TextView prev = watchedUrlBar.get();
            if (prev == urlBar && hintWatcher != null) return;
            detachHintWatcher();
            hintWatcher = new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    if (s != null && s.length() == 0) main.post(SessionHolder.this::updateSearchHint);
                }
            };
            urlBar.addTextChangedListener(hintWatcher);
            watchedUrlBar = new WeakReference<>(urlBar);
        }

        private void detachHintWatcher() {
            TextView prev = watchedUrlBar.get();
            if (prev != null && hintWatcher != null) {
                searchHint.restore(prev);
                try { prev.removeTextChangedListener(hintWatcher); }
                catch (Throwable ignored) {}
            }
            watchedUrlBar = new WeakReference<>(null);
            hintWatcher = null;
        }

        private TextView findUrlBar() {
            Activity activity = activityRef.get();
            if (activity == null) return null;
            View root = activity.findViewById(android.R.id.content);
            if (root == null) return null;
            int id = root.getResources().getIdentifier("url_bar", "id", root.getContext().getPackageName());
            View urlBar = id == 0 ? null : root.findViewById(id);
            return urlBar instanceof TextView tv ? tv : null;
        }

        private void handleLongPress(Engine engine) {
            confirmDefault(ui, activityRef.get(), service, engine, () -> {
                tempEngine = null;
                try {
                    if (input != null && inputGetSite.get(input) != null) {
                        inputSetSite.invoke(input, (Object) null);
                    }
                } catch (Throwable ignored) {}
                reloadEngines();
            });
        }

        private void handleManage() {
            Activity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                activity = ChromeUiHooks.lastResumedActivity();
            }
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
            onActivityPaused();
            SearchEnginePolicy.openSettings(activity);
        }

        private void submitViaUrlBar() {
            Activity activity = activityRef.get();
            if (activity == null) return;
            View root = activity.findViewById(android.R.id.content);
            if (root == null) return;
            int id = root.getResources().getIdentifier("url_bar", "id", root.getContext().getPackageName());
            View urlBar = id == 0 ? null : root.findViewById(id);
            if (urlBar instanceof TextView tv) {
                tv.onEditorAction(EditorInfo.IME_ACTION_GO);
            }
        }

        private String currentUserText() {
            try {
                if (mediator != null) {
                    Object tp = medTextProvider.get(mediator);
                    if (tp != null) {
                        Object t = textGet.invoke(tp);
                        if (t instanceof String s) return s;
                    }
                }
                if (input != null) {
                    Object t = inputUserText.get(input);
                    if (t instanceof String s) return s;
                }
            } catch (Throwable ignored) {}
            return "";
        }

        private static String readSiteKeyword(Object siteData) {
            if (siteData == null) return "";
            try {
                Object val = ChromeHostResolver.requireField("omnibox_site_keyword").get(siteData);
                return val instanceof String s ? s : "";
            } catch (Throwable ignored) {
                return "";
            }
        }
    }
}
