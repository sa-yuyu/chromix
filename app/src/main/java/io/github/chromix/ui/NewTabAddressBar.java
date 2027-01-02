// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import io.github.chromix.R;
import io.github.chromix.host.ChromeHost;
import io.github.chromix.host.ChromeHostResolver;
import io.github.chromix.host.HookInstaller;
import io.github.chromix.host.HookStatus;
import io.github.chromix.host.SearchEnginePolicy.Engine;
import io.github.chromix.script.ChromeFlag;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;

/** Use Chrome's webpage toolbar presentation without changing what the tab navigated to. */
final class NewTabAddressBar {
    static final String ID = "bottom_address_content";
    static final String INSET = "bottom_address_inset";
    private static final int LAYOUT_BROWSING = 1;
    private static final WeakHashMap<TextView, NewTabAddressBar> active = new WeakHashMap<>();

    private static volatile Policy installedPolicy;

    static void disable() {
        installedPolicy = null;
        HookInstaller.disable(INSET);
        HookInstaller.disable(ID);
    }

    static boolean installed() { return installedPolicy != null; }

    private final WeakReference<TextView> url;
    private String hint;
    private static final WeakHashMap<Activity, Selection> selections = new WeakHashMap<>();

    // The native input session does not exist until the user taps the text field.
    // Hold only the keyword, never a TemplateURL or a browser profile across sessions.
    record Selection(WeakReference<Object> tab, WeakReference<Object> model, String keyword) {
        Engine resolve(NativeScriptUi ui, Activity owner, List<Engine> engines) throws Exception {
            if (owner == null || !ChromeSearchEngineHooks.switcherEnabled(ui)) return null;
            if (!regularModel(model.get()) || (!isTablet(owner)
                    && (installedPolicy == null || !installedPolicy.enabled()))) return null;
            return match(ChromeHost.activeTab(owner), engines);
        }

        Engine match(Object currentTab, List<Engine> engines) {
            if (currentTab == null || tab.get() != currentTab || keyword == null || keyword.isEmpty()) return null;
            for (Engine engine : engines) {
                if (!engine.isDefault() && keyword.equals(engine.keyword())) return engine;
            }
            return null;
        }
    }

    static Selection takeSelection(Activity owner) {
        Selection selection = selections.remove(owner);
        if (selection != null) {
            // Restore the native hint before the input session snapshots it.
            for (NewTabAddressBar state : active.values()) {
                NewTabEngineIcon binding = state.icon.get();
                if (binding != null && binding.tablet && binding.owner == owner) state.restoreHint();
            }
        }
        return selection;
    }

    static void pause(Activity owner) {
        for (NewTabAddressBar state : active.values()) {
            NewTabEngineIcon icon = state.icon.get();
            if (icon != null && icon.owner == owner) icon.dismiss();
        }
    }

    static void resume(Activity owner) {
        for (NewTabAddressBar state : active.values()) {
            NewTabEngineIcon icon = state.icon.get();
            if (icon != null && icon.owner == owner && icon.idle()) {
                icon.checkSelection(true);
            }
        }
    }

    static void openSwitcher(NativeScriptUi ui, View anchor) {
        if (!ChromeSearchEngineHooks.switcherEnabled(ui)) return;
        for (NewTabAddressBar state : active.values()) {
            NewTabEngineIcon icon = state.icon.get();
            if (icon != null && icon.attached() && icon.slot == anchor) {
                icon.open();
                return;
            }
        }
        // Tablets already draw the native DSE. Allocate the picker only on first tap.
        if (!(anchor instanceof ViewGroup slot) || !(slot.getParent() instanceof View bar)) return;
        Activity owner = ChromeBottomBarHooks.unwrapActivity(slot.getContext());
        if (owner == null || !isTablet(owner)) return;
        try {
            if (!ChromeHostResolver.has("address_location_provider") || !ChromeHostResolver.has("address_url_view")) return;
            Object model = ChromeHostResolver.get("address_location_provider", bar);
            if (!regularModel(model) || !(ChromeHostResolver.get("address_url_view", bar) instanceof TextView field)
                    || field.hasFocus() || field.length() != 0) return;
            NewTabAddressBar state = new NewTabAddressBar(field, null);
            NewTabEngineIcon icon = state.attachIcon(ui, owner, field, slot, model, true,
                    () -> ChromeHostResolver.get("address_location_provider", bar) == model
                            && regularModel(model));
            if (icon == null) return;
            active.put(field, state);
            icon.open();
        } catch (RuntimeException | LinkageError failure) {
            HookStatus.error(ID, failure);
        }
    }

    private static boolean isTablet(Context context) {
        return context != null && ChromeHostResolver.has("bottom_bar_tablet")
                && Boolean.TRUE.equals(ChromeHostResolver.call("bottom_bar_tablet", null, context));
    }

    private static boolean regularModel(Object model) {
        return model != null && ChromeHostResolver.has("address_model_url")
                && ChromeHostResolver.has("address_model_private") && ChromeHostResolver.has("address_is_ntp")
                && ChromeHostResolver.require("address_model_url").getDeclaringClass().isInstance(model)
                && Boolean.FALSE.equals(ChromeHostResolver.call("address_model_private", model))
                && Boolean.TRUE.equals(ChromeHostResolver.call("address_is_ntp", null,
                        ChromeHostResolver.call("address_model_url", model)));
    }

    static void checkTabletSelection(Activity owner) {
        if (owner == null || !selections.containsKey(owner)) return;
        for (NewTabAddressBar state : active.values()) {
            NewTabEngineIcon binding = state.icon.get();
            if (binding != null && binding.tablet && binding.owner == owner && binding.attached()) {
                binding.checkSelection(false);
            }
        }
    }

    static boolean tabletEngine(Context context, Object status) {
        return isTablet(context) && ChromeHostResolver.has("address_status_provider")
                && ChromeHostResolver.has("address_show_engine")
                && regularModel(ChromeHostResolver.get("address_status_provider", status))
                && Boolean.TRUE.equals(ChromeHostResolver.call("address_show_engine", status));
    }

    private CharSequence previousHint;
    private boolean hintChanged;
    private WeakReference<NewTabEngineIcon> icon = new WeakReference<>(null);

    static void install(NativeScriptUi ui, Method topPreference) {
        try {
            Policy policy = new Policy(ui, topPreference);
            var hooks = new LinkedHashMap<>(Map.of(
                    ChromeHostResolver.require("address_regular_ntp"), new HookInstaller.Callback(ID) {
                        @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                            // NORMAL/BRAND_COLOR also lets SigninButtonCoordinator hide its own view.
                            if (!call.hasThrowable() && Boolean.TRUE.equals(call.getResult()) && policy.enabled()) {
                                call.setResult(false);
                            }
                        }
                    },
                    // Let Chrome evaluate its regular NTP search icon, including the
                    // profile, pending navigation and default engine checks. Only skip
                    // the higher priority idle plus button during this status update.
                    ChromeHostResolver.require("status_med_update"), new HookInstaller.Callback(ID) {
                        @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                            policy.beginStatusUpdate(call);
                        }
                    },
                    ChromeHostResolver.require("status_fusebox_enabled"), new HookInstaller.Callback(ID) {
                        @Override protected void beforeCall(HookInstaller.Call call) {
                            if (Boolean.TRUE.equals(policy.hideIdlePlus.get())) call.setResult(false);
                        }
                    },
                    ChromeHostResolver.require("address_center"), new HookInstaller.Callback(ID) {
                        @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                            if (!call.hasThrowable() && policy.urlView.get(call.thisObject) instanceof TextView field) {
                                policy.updateLocation(call, field);
                                if (field.hasFocus() && BottomSuggestions.enabled(ui) && policy.enabled()) {
                                    BottomInputAnimation.watch(field);
                                }
                            }
                        }
                    }));
            // Newer ToolbarPhone implementations no longer use ButtonData for the avatar.
            if (ChromeHostResolver.has("address_identity_disc") && ChromeHostResolver.has("address_button_spec")) {
                Field button = ChromeHostResolver.requireField("address_button_spec");
                Field avatar = ChromeHostResolver.requireField("address_identity_disc");
                hooks.put(ChromeHostResolver.require("address_optional"), new HookInstaller.Callback(ID) {
                    @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                        Object spec = call.args[0] == null ? null : button.get(call.args[0]);
                        if (spec != null && avatar.getBoolean(spec)
                                && policy.applies(policy.toolbarProvider.get(call.thisObject))) call.args[0] = null;
                    }
                });
            }
            HookInstaller.optionalGroup(hooks, ChromeHostResolver.require("status_med_update"),
                    ChromeHostResolver.require("status_fusebox_enabled"));
            installedPolicy = policy;
        } catch (Throwable failure) {
            HookStatus.failed(ID, failure);
        }
    }

    // Chrome assumes a customized NTP always has a top toolbar. Keep its cached
    // inset and ToolbarPhone's measured height in sync through the controller.
    static void installInsets() {
        Policy policy = installedPolicy;
        if (policy == null || HookStatus.isInstalled(INSET)) return;
        try {
            Method inset = ChromeHostResolver.require("address_top_inset");
            Field toolbar = ChromeHostResolver.requireField("address_controller_toolbar");
            boolean direct = inset.getParameterCount() == 1;
            var suppressed = new WeakHashMap<View, Integer>();
            HookInstaller.optionalGroup(Map.of(
                    inset, new HookInstaller.Callback(INSET) {
                        @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                            Object receiver = direct ? call.thisObject : toolbar.get(call.thisObject);
                            if (!(receiver instanceof View view)) return;
                            boolean consume = direct ? (int) call.args[0] > 0 : Boolean.TRUE.equals(call.args[2]);
                            if (consume && atBottom(view)
                                    && policy.enabled() && policy.regularNewTab(view)) {
                                suppressed.put(view, (int) call.args[0]);
                                if (direct) call.args[0] = 0;
                                else call.args[2] = false;
                            } else {
                                suppressed.remove(view);
                            }
                        }
                    },
                    ChromeHostResolver.require("address_reposition"), new HookInstaller.Callback(INSET) {
                        @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                            if (call.hasThrowable() || !(toolbar.get(call.thisObject) instanceof View view)
                                    || (direct && !inset.getDeclaringClass().isInstance(view))) return;
                            // A preference change moves the existing toolbar without changing
                            // tabs. Chrome otherwise keeps its previous NTP bounds and avatar.
                            if (Boolean.TRUE.equals(call.args[0]) && policy.ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)
                                    && view.isAttachedToWindow() && policy.regularNewTab(view)) {
                                refreshVisuals(view);
                            }
                            int padding = view.getPaddingTop();
                            if (atBottom(view)) {
                                // Chrome may have applied the inset before it moved the toolbar.
                                if (padding > 0 && policy.enabled() && policy.regularNewTab(view)) {
                                    if (direct) inset.invoke(view, 0);
                                    else inset.invoke(call.thisObject, 0, LAYOUT_BROWSING, false);
                                    suppressed.put(view, padding);
                                }
                            } else if (atTop(view)) {
                                // Moving back up need not fire a new system inset event.
                                Integer previous = suppressed.remove(view);
                                if (previous != null && previous > 0 && padding == 0 && policy.regularNewTab(view)) {
                                    if (direct) inset.invoke(view, previous);
                                    else inset.invoke(call.thisObject, previous, LAYOUT_BROWSING, true);
                                }
                            }
                        }
                    }));
        } catch (Throwable failure) {
            HookStatus.failed(INSET, failure);
        }
    }

    static boolean atBottom(View toolbar) {
        // Chrome reserves the hairline above a bottom toolbar and below a top
        // toolbar. This stays valid while the keyboard translates the container.
        return toolbar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins
                && margins.topMargin > 0 && margins.bottomMargin == 0;
    }

    static boolean atTop(View toolbar) {
        return toolbar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams margins
                && margins.topMargin == 0 && margins.bottomMargin > 0;
    }

    static void refreshAfterScan(Activity owner) throws ReflectiveOperationException {
        Policy policy = installedPolicy;
        if (policy == null || !policy.enabled()) return;
        View toolbar = owner.findViewById(ChromeBottomBarHooks.hostId(owner, "toolbar"));
        View bar = owner.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar"));
        if (!policy.toolbarProvider.getDeclaringClass().isInstance(toolbar)
                || !policy.locationProvider.getDeclaringClass().isInstance(bar) || bar.hasFocus()
                || !toolbar.isAttachedToWindow() || !toolbar.isShown()) return;
        Object model = policy.toolbarProvider.get(toolbar);
        if (model == null || policy.locationProvider.get(bar) != model || !policy.applies(model)) return;
        // A late scan can find the toolbar at the correct edge with stale NTP
        // visuals. Avoid moving it again when only the button layout needs updating.
        if (bar.isLaidOut() && atBottom(toolbar) && toolbar.getPaddingTop() == 0) {
            refreshVisuals(toolbar);
            return;
        }
        Method managerGetter = ChromeHostResolver.require("address_toolbar_manager");
        if (!managerGetter.getDeclaringClass().isInstance(owner)) return;
        Object manager = managerGetter.invoke(owner);
        if (manager == null) return;
        Object controller = ChromeHostResolver.get("address_controller", manager);
        if (controller == null) return;
        // false means a state update, not a long-press preference change.
        ChromeHostResolver.call("address_reposition", controller, false);
        refreshVisuals(toolbar);
    }

    private static void refreshVisuals(View toolbar) throws ReflectiveOperationException {
        Method refresh = ChromeHostResolver.require("address_refresh_visuals");
        if (!refresh.getDeclaringClass().isInstance(toolbar)) return;
        refresh.invoke(toolbar);
        toolbar.requestLayout();
    }

    static boolean idleEngine(Object status) throws ReflectiveOperationException {
        Policy policy = installedPolicy;
        return policy != null && policy.idle(status);
    }

    private NewTabEngineIcon attachIcon(NativeScriptUi ui, Activity owner, TextView field, ViewGroup group,
            Object model, boolean tablet, BooleanSupplier applies) {
        View container = group.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar_status_icon_view"));
        View icon = group.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar_status_icon"));
        if (container == null || !(icon instanceof ImageView image)) return null;
        NewTabEngineIcon binding = new NewTabEngineIcon(ui, owner, field, group, container, image,
                tablet, applies, engine -> {
                    if (tablet) restoreHint();
                    if (engine == null) {
                        selections.remove(owner);
                    } else {
                        try {
                            Object tab = ChromeHost.activeTab(owner);
                            if (tab == null) return;
                            selections.put(owner, new Selection(new WeakReference<>(tab),
                                    new WeakReference<>(model), engine.keyword()));
                            if (tablet) applyHint(field, ModuleStrings.string(owner, R.string.omnibox_search_hint));
                        } catch (Exception failure) {
                            HookStatus.error(ID, failure);
                        }
                    }
                });
        this.icon = new WeakReference<>(binding);
        binding.attach();
        return binding;
    }

    private static final class Policy {
        final NativeScriptUi ui;
        final Method topPreference;
        final Method refactor = ChromeHostResolver.require("bottom_bar_enabled");
        final Method classification = ChromeHostResolver.require("address_classification");
        final Method regularContext = ChromeHostResolver.require("address_regular_context");
        final Field toolbarProvider = ChromeHostResolver.requireField("address_toolbar_provider");
        final ThreadLocal<Boolean> hideIdlePlus = new ThreadLocal<>();
        final Method showEngine = ChromeHostResolver.require("address_show_engine");
        final Method refreshEngine = ChromeHostResolver.require("status_med_update");
        final Field statusProvider = ChromeHostResolver.requireField("address_status_provider");
        final boolean explicitContext = showEngine.getParameterCount() == 2;
        final Method pendingNavigation = explicitContext ? ChromeHostResolver.require("address_pending_navigation") : null;
        final Field input = ChromeHostResolver.requireField(explicitContext ? "status_med_session" : "status_med_url_focus");
        final Field locationProvider = ChromeHostResolver.requireField("address_location_provider");
        final Field urlView = ChromeHostResolver.requireField("address_url_view");

        Policy(NativeScriptUi ui, Method topPreference) {
            this.ui = ui;
            this.topPreference = topPreference;
        }

        boolean enabled() throws ReflectiveOperationException {
            return ui.store.chrome(ChromeFlag.BOTTOM_ADDRESS_CUSTOM)
                    && Boolean.FALSE.equals(topPreference.invoke(null));
        }

        boolean applies(Object model) throws ReflectiveOperationException {
            return regularModel(model) && enabled();
        }

        boolean regularNewTab(View toolbar) throws ReflectiveOperationException {
            return toolbarProvider.getDeclaringClass().isInstance(toolbar) && regularModel(toolbarProvider.get(toolbar));
        }

        private boolean editing(Object status) throws IllegalAccessException {
            return explicitContext ? input.get(status) != null : input.getBoolean(status);
        }

        boolean idle(Object status) throws ReflectiveOperationException {
            if (status == null || editing(status)) return false;
            Object provider = statusProvider.get(status);
            return applies(provider)
                    && Boolean.TRUE.equals(regularContext.invoke(null, classification.invoke(provider, false)))
                    && Boolean.TRUE.equals(explicitContext
                            ? showEngine.invoke(status, false, pendingNavigation.invoke(status))
                            : showEngine.invoke(status));
        }

        void beginStatusUpdate(HookInstaller.Call call) throws ReflectiveOperationException {
            Boolean previous = hideIdlePlus.get();
            Object provider = statusProvider.get(call.thisObject);
            boolean hide = !editing(call.thisObject) && applies(provider);
            if (hide == Boolean.TRUE.equals(previous)) return;
            // A nested update for another omnibox must use its own focus and tab.
            call.cleanup = () -> {
                if (previous == null) hideIdlePlus.remove();
                else hideIdlePlus.set(previous);
            };
            hideIdlePlus.set(hide);
        }

        private void bindEngine(NewTabAddressBar state, TextView field, View bar, Object model) {
            Activity owner = ChromeBottomBarHooks.unwrapActivity(field.getContext());
            if (owner == null) return;
            View slot = bar.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar_status"));
            if (!(slot instanceof ViewGroup group)) return;
            NewTabEngineIcon binding = state.attachIcon(ui, owner, field, group, model, false,
                    () -> {
                        try {
                            return applies(model) && locationProvider.get(bar) == model && urlView.get(bar) == field;
                        } catch (ReflectiveOperationException | RuntimeException ignored) {
                            return false;
                        }
                    });
            if (binding == null) return;
            field.postOnAnimation(() -> {
                if (state.icon.get() != binding || !binding.idle()) return;
                try {
                    // Resolve against the currently attached bar. A recreated view
                    // can share the same model with a stale status mediator.
                    if (ChromeHostResolver.has("address_status_coordinator")
                            && ChromeHostResolver.has("address_status_mediator")) {
                        Object coordinator = ChromeHostResolver.get("address_status_coordinator", bar);
                        Object status = coordinator == null ? null
                                : ChromeHostResolver.get("address_status_mediator", coordinator);
                        if (status != null && statusProvider.get(status) == model && idle(status)) {
                            refreshEngine.invoke(status, 0);
                        }
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    HookStatus.error(ID, failure);
                }
                binding.load();
            });
        }

        void updateLocation(HookInstaller.Call call, TextView field) throws ReflectiveOperationException {
            NewTabAddressBar state = active.get(field);
            try {
                Object model = locationProvider.get(call.thisObject);
                if (field.hasFocus() || field.length() != 0 || !applies(model)
                        || !Boolean.TRUE.equals(regularContext.invoke(null, classification.invoke(model, false)))) {
                    if (state != null) {
                        active.remove(field);
                        NewTabEngineIcon binding = state.icon.get();
                        if (binding != null && !field.hasFocus()) selections.remove(binding.owner);
                        state.restore();
                    }
                    return;
                }
                if (state == null) {
                    state = new NewTabAddressBar(field, ModuleStrings.string(field.getContext(), R.string.omnibox_search_hint));
                    active.put(field, state);
                }
                NewTabEngineIcon icon = state.icon.get();
                if (icon == null || !icon.attached()) {
                    bindEngine(state, field, (View) call.thisObject, model);
                } else {
                    icon.checkSelection(false);
                }
                state.update();
                // Called on both focus changes and measurement. Keep Chrome's native
                // width, gravity, scroll and constraints policy, including its legacy layout.
                if (Boolean.TRUE.equals(refactor.invoke(null, field.getContext()))) call.setResult(true);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                active.remove(field);
                if (state != null) state.restore();
                throw failure;
            }
        }
    }

    NewTabAddressBar(TextView url, String hint) {
        this.url = new WeakReference<>(url);
        this.hint = hint;
    }

    void update() {
        TextView field = url.get();
        if (field == null || field.hasFocus() || field.length() != 0) {
            restore();
            return;
        }
        // Centering skips Chrome's NTP translation cleanup on the last blur frame.
        if (field.getTranslationX() != 0f) field.setTranslationX(0f);
        if (field.getScrollX() != 0) field.scrollTo(0, field.getScrollY());
        applyHint(field, hint);
    }

    private void applyHint(TextView field, String value) {
        hint = value;
        if (!TextUtils.equals(field.getHint(), hint)) {
            previousHint = field.getHint();
            hintChanged = true;
            field.setHint(hint);
        }
    }

    void restore() {
        NewTabEngineIcon binding = icon.get();
        icon.clear();
        if (binding != null) binding.detach();
        restoreHint();
    }

    private void restoreHint() {
        TextView field = url.get();
        if (hintChanged && field != null && TextUtils.equals(field.getHint(), hint)) {
            field.setHint(previousHint);
        }
        hintChanged = false;
        previousHint = null;
    }

    static void remove(Activity owner) {
        selections.remove(owner);
        active.entrySet().removeIf(entry -> {
            if (ChromeBottomBarHooks.unwrapActivity(entry.getKey().getContext()) != owner) return false;
            entry.getValue().restore();
            return true;
        });
    }

    static void clear() {
        for (NewTabAddressBar state : active.values()) state.restore();
        active.clear();
        selections.clear();
    }
}
