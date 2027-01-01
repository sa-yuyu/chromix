// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.ui;

import android.app.Activity;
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
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

/** Use Chrome's webpage toolbar presentation without changing what the tab navigated to. */
final class NewTabAddressBar {
    static final String ID = "bottom_address_content";
    private static final WeakHashMap<TextView, NewTabAddressBar> active = new WeakHashMap<>();

    private static volatile Policy installedPolicy;

    static boolean installed() { return installedPolicy != null; }

    private final WeakReference<TextView> url;
    private final String hint;
    private static final WeakHashMap<Activity, Selection> selections = new WeakHashMap<>();

    // The native input session does not exist until the user taps the text field.
    // Hold only the keyword, never a TemplateURL or a browser profile across sessions.
    record Selection(WeakReference<Object> tab, WeakReference<Object> model, String keyword) {
        Engine resolve(Activity owner, List<Engine> engines) throws Exception {
            if (owner == null || installedPolicy == null || !installedPolicy.applies(model.get())
                    || !ChromeSearchEngineHooks.switcherEnabled(installedPolicy.ui)) return null;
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
        return selections.remove(owner);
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

    static void openSwitcher(View anchor) {
        for (NewTabAddressBar state : active.values()) {
            NewTabEngineIcon icon = state.icon.get();
            if (icon != null && icon.slot == anchor) {
                icon.open();
                return;
            }
        }
    }
    private CharSequence previousHint;
    private boolean hintChanged;
    private WeakReference<NewTabEngineIcon> icon = new WeakReference<>(null);

    static void install(NativeScriptUi ui, Method topPreference) {
        try {
            Policy policy = new Policy(ui, topPreference);
            HookInstaller.group(Map.of(
                    ChromeHostResolver.require("address_regular_ntp"), new HookInstaller.Callback(ID) {
                        @Override protected void afterCall(HookInstaller.Call call) throws Exception {
                            // NORMAL/BRAND_COLOR also lets SigninButtonCoordinator hide its own view.
                            if (!call.hasThrowable() && Boolean.TRUE.equals(call.getResult()) && policy.enabled()) {
                                call.setResult(false);
                            }
                        }
                    },
                    ChromeHostResolver.require("address_optional"), new HookInstaller.Callback(ID) {
                        @Override protected void beforeCall(HookInstaller.Call call) throws Exception {
                            // Older sign-in UI uses an optional action, which can move inside the URL bar.
                            Object spec = call.args[0] == null ? null : policy.buttonSpec.get(call.args[0]);
                            if (spec != null && policy.identityDisc.getBoolean(spec)
                                    && policy.applies(policy.toolbarProvider.get(call.thisObject))) {
                                call.args[0] = null;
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
            installedPolicy = policy;
        } catch (Throwable failure) {
            HookStatus.failed(ID, failure);
        }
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
        // A deferred tab restore will run Chrome's own update. Repair only an
        // already positioned toolbar that missed the position hook.
        if (bar.isLaidOut()) {
            int[] position = new int[2];
            bar.getLocationInWindow(position);
            if (position[1] >= bar.getRootView().getHeight() / 2) return;
        }
        Method managerGetter = ChromeHostResolver.require("address_toolbar_manager");
        if (!managerGetter.getDeclaringClass().isInstance(owner)) return;
        Object manager = managerGetter.invoke(owner);
        if (manager == null) return;
        Object controller = ChromeHostResolver.get("address_controller", manager);
        Method refresh = ChromeHostResolver.require("address_refresh_visuals");
        if (controller == null || !refresh.getDeclaringClass().isInstance(toolbar)) return;
        // false means a state update, not a long-press preference change.
        ChromeHostResolver.call("address_reposition", controller, false);
        refresh.invoke(toolbar);
        bar.requestLayout();
        // bindEngine refreshes the native status once after the layout pass.
    }

    static boolean idleEngine(Object status) throws ReflectiveOperationException {
        Policy policy = installedPolicy;
        return policy != null && policy.idle(status);
    }

    private static final class Policy {
        final NativeScriptUi ui;
        final Method topPreference;
        final Method currentUrl = ChromeHostResolver.require("address_model_url");
        final Method isPrivate = ChromeHostResolver.require("address_model_private");
        final Method isNtp = ChromeHostResolver.require("address_is_ntp");
        final Method refactor = ChromeHostResolver.require("bottom_bar_enabled");
        final Method classification = ChromeHostResolver.require("address_classification");
        final Method regularContext = ChromeHostResolver.require("address_regular_context");
        final Field toolbarProvider = ChromeHostResolver.requireField("address_toolbar_provider");
        final Field buttonSpec = ChromeHostResolver.requireField("address_button_spec");
        final Field identityDisc = ChromeHostResolver.requireField("address_identity_disc");
        final ThreadLocal<Boolean> hideIdlePlus = new ThreadLocal<>();
        final Method showEngine = ChromeHostResolver.require("address_show_engine");
        final Method refreshEngine = ChromeHostResolver.require("status_med_update");
        final Field statusProvider = ChromeHostResolver.requireField("address_status_provider");
        final Field focused = ChromeHostResolver.requireField("status_med_url_focus");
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
            return currentUrl.getDeclaringClass().isInstance(model)
                    && Boolean.FALSE.equals(isPrivate.invoke(model))
                    && Boolean.TRUE.equals(isNtp.invoke(null, currentUrl.invoke(model))) && enabled();
        }

        boolean idle(Object status) throws ReflectiveOperationException {
            if (status == null || focused.getBoolean(status)) return false;
            Object provider = statusProvider.get(status);
            return applies(provider)
                    && Boolean.TRUE.equals(regularContext.invoke(null, classification.invoke(provider, false)))
                    && Boolean.TRUE.equals(showEngine.invoke(status));
        }

        void beginStatusUpdate(HookInstaller.Call call) throws ReflectiveOperationException {
            Boolean previous = hideIdlePlus.get();
            Object provider = statusProvider.get(call.thisObject);
            boolean hide = !focused.getBoolean(call.thisObject) && applies(provider);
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
            View container = slot.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar_status_icon_view"));
            View icon = slot.findViewById(ChromeBottomBarHooks.hostId(owner, "location_bar_status_icon"));
            if (container == null || !(icon instanceof ImageView image)) return;
            NewTabEngineIcon binding = new NewTabEngineIcon(ui, owner, field, group, container, image,
                    () -> {
                        try {
                            return applies(model) && locationProvider.get(bar) == model && urlView.get(bar) == field;
                        } catch (ReflectiveOperationException | RuntimeException ignored) {
                            return false;
                        }
                    }, keyword -> {
                        if (keyword == null) selections.remove(owner);
                        else {
                            try {
                                Object tab = ChromeHost.activeTab(owner);
                                if (tab != null) selections.put(owner, new Selection(new WeakReference<>(tab),
                                        new WeakReference<>(model), keyword));
                            } catch (Exception failure) {
                                HookStatus.error(ID, failure);
                            }
                        }
                    });
            state.icon = new WeakReference<>(binding);
            binding.attach();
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
                    state = new NewTabAddressBar(field, ModuleStrings.string(field.getContext(), R.string.bottom_address_hint));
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
