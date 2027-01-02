// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.TypeReference;
import static io.github.chromix.host.ChromeDexBottomBar.*;
import static io.github.chromix.host.ChromeDexIndex.*;

/** Native address bar positioning, new-tab presentation and autocomplete. */
final class ChromeDexAddressBar {
    private static final String ADDRESS_PREF = "Lorg/chromium/chrome/browser/toolbar/settings/AddressBarPreference;";
    private final ChromeDexIndex index;

    ChromeDexAddressBar(ChromeDexIndex index) { this.index = index; }

    void discover() {
        // BrowserUiUtils.isPageInfoMovedToAppMenu controls both the secure
        // icon and the native page-info listener. A separate form-factor
        // check in the same method selects the NTP plus button.
        index.resolve("page_info_in_menu", () -> {
            Method update = addressMethod("status_med_update");
            var calls = references(update);
            Method moved = index.referenced(update, ref -> signature(ref, "Z", CONTEXT)
                    && Collections.frequency(calls, ref) >= 2);
            var checks = references(moved);
            if (instance(moved) || checks.size() != 2 || !signature(checks.get(0), "Z")
                    || !checks.get(1).getDefiningClass().equals("Lorg/chromium/ui/base/DeviceFormFactor;")
                    || !signature(checks.get(1), "Z", CONTEXT)) {
                throw new IllegalStateException("Unknown page info placement policy");
            }
            return moved;
        });
        // mShowStatusIconForSecureOrigins is read by both icon selection and
        // visibility. Exclude focus and the transient security-view state.
        index.resolveField("page_info_secure_icon", () -> {
            Method update = addressMethod("status_med_update");
            var visibility = fieldReferences(addressMethod("status_med_visibility"), "iget-boolean");
            var written = fieldReferences(update, "iput-boolean");
            // Input-session builds no longer store a focus boolean.
            Member focus = index.require("status_med_search_icon").parameters().isEmpty()
                    ? index.require("status_med_url_focus") : null;
            return uniqueField(fieldReferences(update, "iget-boolean"), field ->
                    field.getDefiningClass().equals(update.getDefiningClass())
                            && visibility.contains(field) && (focus == null || !fieldMatches(field, focus))
                            && !written.contains(field));
        });
        discoverAddressPosition();
        discoverAddressRefresh();
        discoverSuggestions();
    }

    // Reapply Chrome's own position and visual state if the first toolbar was
    // initialized before the APK scan completed. No synthetic preference changes.
    private void discoverAddressRefresh() {
        index.resolve("address_reposition", () -> {
            Method transition = addressMethod("address_transition");
            Method top = addressMethod("address_top_preference");
            return unique(index.methods(transition.getDefiningClass()), m -> instance(m)
                    && signature(m, "V", "Z") && references(m).contains(transition) && references(m).contains(top));
        });
        // R8 moves consumeTopInset after layoutType. Match the bottom reset call
        // and the phone override that updates both height and padding.
        index.resolve("address_top_inset", () -> {
            Method update = addressMethod("address_reposition");
            // R8 can inline the controller's inset calculation at both call sites.
            // In that case the phone override is the shared padding/height setter.
            String layout = index.definition(TOOLBAR_PHONE).getSuperclass();
            if (references(update).stream().noneMatch(ref -> ref.getDefiningClass().equals(update.getDefiningClass())
                    && signature(ref, "Z", "I", "I", "Z"))) {
                return phoneInsetSetter(update, layout);
            }
            Method inset = index.referenced(update, ref -> ref.getDefiningClass().equals(update.getDefiningClass())
                    && signature(ref, "Z", "I", "I", "Z"));
            if (!instance(inset) || !strings(inset).contains("The top padding to add on the toolbar is ")) {
                throw new IllegalStateException("Unknown toolbar inset callback");
            }
            return inset;
        });
        index.resolveField("address_controller_toolbar", () -> {
            Method inset = addressMethod("address_top_inset");
            String layout = index.definition(TOOLBAR_PHONE).getSuperclass();
            Method source = inset.getDefiningClass().equals(TOOLBAR_PHONE)
                    ? addressMethod("address_reposition") : inset;
            if (source == inset) phoneInsetSetter(source, layout);
            return uniqueField(fieldReferences(source, "iget-object"), f ->
                    f.getDefiningClass().equals(source.getDefiningClass()) && f.getType().equals(layout));
        });
        index.resolveField("address_controller", () -> {
            Method update = addressMethod("address_reposition");
            Method init = unique(index.anchored(ANCHOR_POSITION_STARTUP), m -> instance(m)
                    && signature(m, "V") && references(m).contains(update));
            return uniqueField(fieldReferences(init, "iput-object"), f ->
                    f.getDefiningClass().equals(init.getDefiningClass())
                            && f.getType().equals(update.getDefiningClass()));
        });
        index.resolve("address_toolbar_manager", () -> {
            String manager = index.require("address_controller").owner();
            return unique(index.hierarchyMethods(TABBED), m -> instance(m) && signature(m, manager)
                    && references(m).stream().anyMatch(r -> r.getName().equals("get")
                            && signature(r, "Ljava/lang/Object;")));
        });
        index.resolve("address_refresh_visuals", () -> {
            Method visuals = toolbarVisuals();
            var guards = new HashSet<>(fieldReferences(visuals, "iget-boolean"));
            // The phone implementation overrides ToolbarLayout.onTabOrModelChanged.
            // Its guard is read by updateVisuals and set around that call.
            var parent = index.methods(index.definition(TOOLBAR_PHONE).getSuperclass());
            return unique(index.methods(TOOLBAR_PHONE), m -> instance(m) && signature(m, "V")
                    && !m.getName().equals("<init>") && references(m).contains(visuals)
                    && parent.stream().anyMatch(base -> base.getName().equals(m.getName())
                            && instance(base) && signature(base, "V"))
                    && guardsVisualUpdate(m, visuals, guards));
        });
        index.resolveField("address_status_coordinator", () -> {
            String layout = index.require("address_url_view").owner();
            String mediator = index.require("status_med_update").owner();
            return uniqueField(index.fields(layout), f -> !staticField(f) && f.getType().startsWith("L")
                    && index.classes.containsKey(f.getType()) && index.fields(f.getType()).stream()
                            .anyMatch(child -> !staticField(child) && child.getType().equals(mediator)));
        });
        index.resolveField("address_status_mediator", () ->
                uniqueField(index.fields(index.require("address_status_coordinator").result()), f ->
                        !staticField(f) && f.getType().equals(index.require("status_med_update").owner())));
    }

    private Method phoneInsetSetter(Method source, String layout) {
        Method apply = index.referenced(source, ref -> ref.getDefiningClass().equals(layout)
                && signature(ref, "V", "I"));
        Method phone = index.named(TOOLBAR_PHONE, apply.getName(), "V", "I");
        var calls = references(phone);
        if (!instance(phone) || calls.stream().noneMatch(r -> r.getName().equals("setLayoutParams"))
                || calls.stream().noneMatch(r -> r.getName().equals("setPaddingRelative"))) {
            throw new IllegalStateException("Unknown phone inset layout");
        }
        return phone;
    }

    private void discoverSuggestions() {
        String dropdown = "Lorg/chromium/chrome/browser/omnibox/suggestions/OmniboxSuggestionsDropdown;";
        String linear = "Landroidx/recyclerview/widget/LinearLayoutManager;";
        String container = "Lorg/chromium/chrome/browser/omnibox/suggestions/OmniboxSuggestionsContainer;";
        index.resolve("address_suggestions_measure", () -> index.named(container, "onMeasure", "V", "I", "I"));
        index.resolve("address_suggestions_touch", () ->
                index.named(container, "onTouchEvent", "Z", "Landroid/view/MotionEvent;"));
        index.resolveField("address_suggestions_list", () -> uniqueField(index.fields(container),
                field -> !staticField(field) && dropdown.equals(field.getType())));
        index.resolveField("address_suggestions_manager", () -> uniqueField(index.fields(dropdown),
                field -> !staticField(field) && index.implementsType(field.getType(), linear)));
        // R8 inlines setReverseLayout. Trace the reverseLayout parameter of the
        // AndroidX constructor, distinct from stackFromEnd and shouldReverseLayout.
        index.resolveField("address_suggestions_reverse", () ->
                parameterStore(index.named(linear, "<init>", "V", CONTEXT, "I", "Z"), 2));
        // Of the dropdown's decorations only SuggestionHorizontalDivider subtracts
        // rectangles from the canvas. R8 inlines its constructor and shouldDrawDivider.
        index.resolve("address_suggestions_divider", () -> {
            Method constructor = index.named(dropdown, "<init>", "V", CONTEXT, "Landroid/util/AttributeSet;");
            Set<Method> candidates = new HashSet<>();
            for (Instruction insn : constructor.getImplementation().getInstructions()) {
                if (insn.getOpcode() == Opcode.NEW_INSTANCE && insn instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof TypeReference type && index.classes.containsKey(type.getType())) {
                    candidates.addAll(index.methods(type.getType()));
                }
            }
            String canvas = "Landroid/graphics/Canvas;";
            return unique(candidates, m -> instance(m) && m.getReturnType().equals("V")
                    && m.getParameterTypes().size() == 3 && canvas.equals(m.getParameterTypes().get(0))
                    && "Landroidx/recyclerview/widget/RecyclerView;".equals(m.getParameterTypes().get(1))
                    && references(m).stream().anyMatch(call -> canvas.equals(call.getDefiningClass())
                            && call.getName().equals("clipRect")
                            && signature(call, "Z", "F", "F", "F", "F", "Landroid/graphics/Region$Op;")));
        });
        index.resolveField("address_suggestions_divider_height", () -> {
            Method draw = addressMethod("address_suggestions_divider");
            return uniqueField(fieldReferences(draw, "iget"), f -> f.getDefiningClass().equals(draw.getDefiningClass())
                    && f.getType().equals("I"));
        });
    }

    private void discoverAddressPosition() {
        // ToolbarPhone.isLocationBarShownInGeneralNtp checks the current navigation
        // URL and excludes private tabs, even when the NTP search box is detached.
        index.resolve("address_regular_ntp", () -> unique(index.methods(TOOLBAR_PHONE), m -> {
            if (!instance(m) || !signature(m, "Z")) return false;
            var calls = references(m);
            return calls.stream().anyMatch(privateTab -> privateTab.getName().equals("isIncognito")
                    && signature(privateTab, "Z") && calls.stream().anyMatch(url -> signature(url, GURL)
                            && url.getDefiningClass().equals(privateTab.getDefiningClass())))
                    && calls.stream().anyMatch(test -> signature(test, "Z", GURL));
        }));
        discoverAddressContent();
        index.resolve("address_top_preference", () -> {
            Method changed = unique(index.anchored(ANCHOR_POSITION_CHANGED), m -> instance(m)
                    && m.getName().equals("onSharedPreferenceChanged")
                    && signature(m, "V", "Landroid/content/SharedPreferences;", "Ljava/lang/String;")
                    && strings(m).contains("Chrome.Toolbar.TopAnchored"));
            Method top = index.referenced(changed, r -> r.getDefiningClass().equals(changed.getDefiningClass())
                    && signature(r, "Z"));
            if (instance(top) || references(top).stream().noneMatch(r ->
                    ADDRESS_PREF.equals(r.getDefiningClass()) && signature(r, "Z"))) {
                throw new IllegalStateException("Unknown address bar preference");
            }
            return top;
        });
        index.resolve("address_transition", () -> {
            Member top = index.require("address_top_preference");
            // Both updateCurrentPosition and shouldShowToolbarOnTop (swipe direction)
            // must consult the same preference and calculateStateTransition implementation.
            var methods = index.methods(top.owner());
            Method transition = unique(methods, m -> !instance(m)
                    && signature(m, "I", "Z", "Z", "Z", "Z", "Z", "Z", "Z", "Z", "I")
                    && references(m).stream().anyMatch(r -> ADDRESS_PREF.equals(r.getDefiningClass())
                            && signature(r, "I")));
            unique(methods, m -> instance(m) && signature(m, "V", "Z")
                    && references(m).contains(transition) && references(m).contains(index.implementation(top)));
            Method swipe = unique(methods, m -> !instance(m) && signature(m, "Z", TAB)
                    && references(m).contains(transition) && references(m).contains(index.implementation(top)));
            verifySwipeArguments(swipe, transition, index.implementation(top));
            return transition;
        });
        index.resolve("address_ntp_inline", () -> {
            Method top = index.implementation(index.require("address_top_preference"));
            Method init = unique(index.anchored(ANCHOR_POSITION_STARTUP), m ->
                    instance(m) && signature(m, "V") && references(m).contains(top));
            // The NTP manager supplies isLocationBarShownInNtp both at toolbar startup
            // and when the phone toolbar decides whether to merge with the search box.
            Method inline = index.referenced(init, r -> signature(r, "Z")
                    && fieldReferences(init, "iget-object").stream().anyMatch(f ->
                            f.getType().equals(r.getDefiningClass())
                            && !f.getDefiningClass().equals(init.getDefiningClass()))
                    && index.classes.containsKey(r.getDefiningClass())
                    && index.methods(r.getDefiningClass()).stream()
                            .anyMatch(m -> strings(m).contains("ntp_voice_search_button_clicked")));
            if (!instance(inline) || fieldReferences(inline, "iget-boolean").size() != 3) {
                throw new IllegalStateException("Unknown NTP inline address bar");
            }
            return inline;
        });
    }

    private void discoverAddressContent() {
        // LocationBarModel implements both ToolbarDataProvider and LocationBarDataProvider.
        // Read its original URL directly, independently of the toolbar's visual state.
        index.resolve("address_model_private", () -> index.referenced(addressMethod("address_regular_ntp"),
                r -> r.getName().equals("isIncognito") && signature(r, "Z")));
        index.resolve("address_model_url", () -> index.referenced(addressMethod("address_regular_ntp"),
                r -> signature(r, GURL)));
        index.resolve("address_is_ntp", () -> index.referenced(addressMethod("address_regular_ntp"),
                r -> signature(r, "Z", GURL)));
        index.resolveField("address_toolbar_provider", () -> uniqueField(
                fieldReferences(addressMethod("address_regular_ntp"), "iget-object"),
                f -> f.getType().equals(index.require("address_model_url").owner())));

        index.resolve("address_optional", () -> {
            Method visuals = toolbarVisuals();
            return unique(index.methods(TOOLBAR_PHONE), m -> {
                if (!instance(m) || !m.getReturnType().equals("V") || m.getParameterTypes().size() != 1
                        || !references(visuals).contains(m)) return false;
                String data = m.getParameterTypes().get(0).toString();
                return data.startsWith("L") && fieldReferences(m, "iput-object").stream().anyMatch(f ->
                        f.getDefiningClass().equals(TOOLBAR_PHONE) && f.getType().equals(data)
                                && fieldReferences(visuals, "iget-object").contains(f))
                        && references(m).stream().anyMatch(r -> signature(r, "V", data, "Z"));
            });
        });
        index.resolveField("address_button_spec", () -> uniqueField(
                fieldReferences(addressMethod("address_optional"), "iget-object"),
                f -> f.getDefiningClass().equals(index.require("address_optional").parameters().get(0))));
        index.resolveField("address_identity_disc", () -> uniqueField(
                fieldReferences(addressMethod("address_optional"), "iget-boolean"),
                f -> f.getDefiningClass().equals(index.require("address_button_spec").result())));

        index.resolve("address_center", () -> {
            Method measure = index.named(LOCATION_BAR_PHONE, "onMeasure", "V", "I", "I");
            Method center = index.referenced(measure, r -> LOCATION_BAR_PHONE.equals(r.getDefiningClass())
                    && signature(r, "Z"));
            var calls = references(center);
            if (!instance(center) || !calls.contains(addressMethod("bottom_bar_enabled"))
                    || calls.stream().noneMatch(r -> r.getName().equals("hasFocus") && signature(r, "Z"))
                    || calls.stream().noneMatch(r -> signature(r, "Z", GURL))) {
                throw new IllegalStateException("Unknown phone address centering policy");
            }
            return center;
        });
        index.resolve("address_classification", () -> index.referenced(addressMethod("address_center"),
                r -> signature(r, "I", "Z")));
        index.resolve("address_regular_context", () -> index.referenced(addressMethod("address_center"),
                r -> signature(r, "Z", "I")));
        index.resolveField("address_location_provider", () -> uniqueField(
                fieldReferences(addressMethod("address_center"), "iget-object"),
                f -> f.getType().equals(index.require("address_classification").owner())));
        index.resolveField("address_url_view", () -> uniqueField(
                fieldReferences(addressMethod("address_center"), "iget-object"),
                f -> !fieldMatches(f, index.require("address_location_provider"))
                        && f.getType().startsWith("Lorg/chromium/chrome/browser/omnibox/UrlBar")));

        index.resolve("address_show_engine", () -> {
            Method update = addressMethod("status_med_update");
            Method plus = addressMethod("status_fusebox_enabled");
            Method search = addressMethod("status_med_search_icon");
            // With an explicit Hub flag the renderer no longer repeats the guard.
            boolean explicit = signature(search, "V", "Z");
            Method shouldDisplay = index.referenced(explicit ? update : search,
                    r -> update.getDefiningClass().equals(r.getDefiningClass())
                            && (explicit ? signature(r, "Z", "Z", "Z") : signature(r, "Z")));
            if (!instance(shouldDisplay)) throw new IllegalStateException("Static engine guard");
            // Only suppress the NTP plus if this host can fall through to the
            // same search icon check used by the native icon renderer.
            var calls = references(update);
            if (Collections.frequency(calls, plus) != 1 || calls.indexOf(shouldDisplay) <= calls.indexOf(plus)) {
                throw new IllegalStateException("Unknown NTP icon selection order");
            }
            return shouldDisplay;
        });
        index.resolve("address_pending_navigation", () -> {
            Method update = addressMethod("status_med_update");
            var pending = new ArrayList<Method>();
            for (var ref : new HashSet<>(references(update))) {
                if (!update.getDefiningClass().equals(ref.getDefiningClass()) || !signature(ref, "Z")) continue;
                Method candidate = index.implementation(Member.of(ref, false));
                if (instance(candidate) && references(candidate).stream().anyMatch(r ->
                        r.getDefiningClass().equals("Lorg/chromium/content_public/browser/NavigationController;")
                                && signature(r, "Lorg/chromium/content_public/browser/NavigationEntry;"))) {
                    pending.add(candidate);
                }
            }
            return unique(pending, m -> true);
        });
        index.resolveField("address_status_provider", () -> {
            Method guard = addressMethod("address_show_engine");
            var reads = fieldReferences(guard.getParameterTypes().isEmpty()
                    ? guard : addressMethod("address_pending_navigation"), "iget-object");
            return uniqueField(fieldReferences(addressMethod("status_med_update"), "iget-object"),
                    f -> f.getType().equals(index.require("address_location_provider").result()) && reads.contains(f));
        });
    }

    private Method toolbarVisuals() {
        Method ntp = addressMethod("address_regular_ntp");
        return unique(index.methods(TOOLBAR_PHONE), m -> instance(m) && signature(m, "V")
                && strings(m).contains("ToolbarPhone.updateVisualsForLocationBarState")
                && references(m).contains(ntp));
    }

    private static boolean guardsVisualUpdate(Method method, Method visuals, Set<FieldReference> guards) {
        Set<FieldReference> opened = new HashSet<>();
        boolean called = false;
        for (Instruction insn : method.getImplementation().getInstructions()) {
            if (!(insn instanceof ReferenceInstruction ref)) continue;
            if (ref.getReference().equals(visuals)) called = true;
            if (insn.getOpcode() != Opcode.IPUT_BOOLEAN || !(ref.getReference() instanceof FieldReference field)
                    || !guards.contains(field)) continue;
            if (!called) opened.add(field);
            else if (opened.contains(field)) return true;
        }
        return false;
    }

    // The swipe helper passes a runtime NTP flag and the actual preference.
    // Focus, find-in-page and the remaining transient flags must be false.
    private static void verifySwipeArguments(Method swipe, Method transition, Method preference) {
        boolean[] verified = {false};
        ChromeDexFlow.visit(swipe, (ref, values, args) ->
                ref.getReference().equals(preference) ? preference : null, (insn, origins, args) -> {
            if (!(insn instanceof ReferenceInstruction ref) || !ref.getReference().equals(transition)) return;
            if (verified[0] || args.length != 9 || !preference.equals(origins.get(args[7]))
                    || origins.containsKey(args[1])) throw new IllegalStateException("Unknown toolbar arguments");
            for (int i = 0; i < 7; i++) {
                if (i != 1 && !Long.valueOf(0).equals(origins.get(args[i]))) {
                    throw new IllegalStateException("Unexpected swipe override");
                }
            }
            verified[0] = true;
        });
        if (!verified[0]) throw new IllegalStateException("Missing toolbar transition");
    }

    private Method addressMethod(String key) {
        return index.implementation(index.require(key));
    }
}
