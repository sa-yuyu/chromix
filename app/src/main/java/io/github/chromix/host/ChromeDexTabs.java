// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import static io.github.chromix.host.ChromeDexIndex.*;

import java.util.ArrayList;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;

/** Resolve the model interfaces, including the incognito proxy, from Chrome's own JNI callers. */
final class ChromeDexTabs {
    private static final String TOKEN = "Lorg/chromium/base/Token;";
    private static final String LIST = "Ljava/util/List;";
    private static final String BRIDGE = "Lorg/chromium/chrome/browser/tabmodel/TabModelJniBridge;";
    private final ChromeDexIndex index;

    ChromeDexTabs(ChromeDexIndex index) { this.index = index; }

    void discover() {
        // Chrome can lay out the button before initializeWithNative assigns its
        // listeners. R8 inlines ToggleTabStackButtonCoordinator into ToolbarManager.
        index.resolve("tabs_button_init", () -> {
            Method startup = unique(index.anchored(ChromeDexBottomBar.ANCHOR_POSITION_STARTUP),
                    m -> instance(m) && signature(m, "V"));
            return unique(index.methods(startup.getDefiningClass()), m -> {
                if (!instance(m) || !m.getReturnType().equals("V") || m.getName().equals("<init>")
                        || fieldReferences(m, "iget-object").stream().noneMatch(field ->
                                field.getType().equals("Lorg/chromium/chrome/browser/toolbar/top/ToggleTabStackButton;"))) {
                    return false;
                }
                var calls = references(m);
                return calls.stream().anyMatch(call -> call.getName().equals("setOnClickListener")
                        && signature(call, "V", "Landroid/view/View$OnClickListener;"))
                        && calls.stream().anyMatch(call -> call.getName().equals("setOnLongClickListener")
                        && signature(call, "V", "Landroid/view/View$OnLongClickListener;"));
            });
        });
        // NewTabAnimationUtils.updateRects is shared by the phone and Hub layouts.
        // Both CENTER and BOTTOM_CENTER compute centerX, only CENTER uses centerY.
        index.resolve("tabs_animation_rects", () -> {
            index.indexMethods();
            return unique(index.tabAnimationCandidates, method -> {
                var calls = references(method);
                return calls.stream().filter(r -> r.getDefiningClass().equals("Landroid/graphics/Rect;")
                        && r.getName().equals("centerX")).count() == 2
                        && calls.stream().filter(r -> r.getDefiningClass().equals("Landroid/graphics/Rect;")
                        && r.getName().equals("centerY")).count() == 1;
            });
        });
        // Chrome inlines showTabSwitcherFromSwipe into ToolbarSwipeHandler.onSwipeUpdated.
        index.resolve("tabs_toolbar_swipe", () -> unique(index.anchored("MobileToolbarSwipeOpenStackView"),
                m -> instance(m) && signature(m, "V", "Landroid/view/MotionEvent;", "F", "F", "F", "F")));
        index.resolve("tabs_show_layout", () -> {
            Method swipe = index.implementation(index.require("tabs_toolbar_swipe"));
            // LayoutManager.showLayout is called directly or via the shared
            // Hub helper. Hook the concrete receiver held by the swipe handler.
            var calls = references(swipe);
            Method show;
            if (calls.stream().anyMatch(r -> signature(r, "V", "I", "Z"))) {
                show = index.referenced(swipe, r -> signature(r, "V", "I", "Z"));
            } else {
                Method hub = index.referenced(swipe, r -> r.getParameterTypes().size() == 3
                        && signature(r, "V", r.getParameterTypes().get(0).toString(), "Z", "I"));
                if (instance(hub) || !strings(hub).contains("Android.Hub.ShowReason"))
                    throw new IllegalStateException("Unknown Hub helper");
                String manager = hub.getParameterTypes().get(0).toString();
                Method dispatch = index.referenced(hub, r -> manager.equals(r.getDefiningClass())
                        && signature(r, "V", "I", "Z"));
                var receiver = uniqueField(fieldReferences(swipe, "iget-object"), f ->
                        f.getDefiningClass().equals(swipe.getDefiningClass())
                                && index.implementsType(f.getType(), manager));
                show = index.named(receiver.getType(), dispatch.getName(), "V", "I", "Z");
            }
            if (!instance(show) || show.getImplementation() == null
                    || fieldReferences(swipe, "iget-object").stream().noneMatch(f ->
                    f.getDefiningClass().equals(swipe.getDefiningClass()) && f.getType().equals(show.getDefiningClass()))) {
                throw new IllegalStateException("Unknown toolbar swipe layout manager");
            }
            return show;
        });
        index.resolveField("tabs_layout_manager", () -> uniqueField(index.fields(TABBED),
                f -> !staticField(f) && f.getType().equals(index.require("tabs_show_layout").owner())));

        index.resolve("tabs_color_order", () -> unique(index.anchored("UpdateTabGroupColors"),
                m -> !instance(m) && signature(m, LIST)));
        index.resolve("tabs_color_item", () -> {
            // The drag preview reads both fill and text from the picker helper.
            // Only the fill resolves one resource across both palette variants.
            String owner = index.require("tabs_color_order").owner();
            String shadow = "Lorg/chromium/chrome/browser/compositor/overlays/strip/reorder/StripDragShadowView;";
            return unique(index.anchored("UpdateTabGroupColors"), m -> m.getDefiningClass().equals(owner)
                    && !instance(m) && signature(m, "I", "Landroid/content/Context;", "I", "Z")
                    && references(m).stream().filter(r -> r.getName().equals("getColor")
                            && signature(r, "I", "I")).count() == 1
                    && index.methods(shadow).stream().anyMatch(caller -> references(caller).stream()
                            .anyMatch(r -> r.getDefiningClass().equals(owner) && r.getName().equals(m.getName())
                                    && signature(r, "I", "Landroid/content/Context;", "I", "Z"))));
        });
        index.resolveField("tabs_pending", () -> {
            Method save = unique(index.anchored("incognitoReauthPending"), m -> instance(m)
                    && signature(m, "V", "Landroid/os/Bundle;", "Landroid/os/PersistableBundle;")
                    && references(m).stream().anyMatch(r -> r.getName().equals("putBoolean")));
            return uniqueField(fieldReferences(save, "iget-boolean"),
                    f -> f.getDefiningClass().equals(save.getDefiningClass()));
        });
        index.resolveField("tabs_reauth", () -> uniqueField(index.hierarchyFields(index.require("selector_model").owner()),
                f -> !staticField(f) && f.getType().equals(index.require("tabs_pending").owner())));
        index.resolve("tabs_lock_enabled", () -> unique(index.anchored("incognito.incognito_reauthentication"),
                m -> !instance(m) && signature(m, "Z", PROFILE)
                        && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(PREF_SERVICE))));
        index.resolve("tabs_select", () -> {
            Method select = index.referenced(index.named(BRIDGE, "setIndex", "V", "I"),
                    r -> signature(r, "V", "I", "I"));
            return index.named(MODEL, select.getName(), "V", "I", "I");
        });
        index.resolve("tabs_group", () -> unique(index.methods(MODEL), m -> instance(m) && signature(m, "V", TAB)));
        index.resolve("tabs_merge", () -> unique(index.methods(MODEL), m -> instance(m)
                && signature(m, "V", LIST, TOKEN, "Ljava/lang/Integer;", "I")));
        index.resolve("tabs_ungrouper", () -> unique(index.methods(MODEL), m -> instance(m)
                && m.getParameterTypes().isEmpty() && index.classes.containsKey(m.getReturnType())
                && index.methods(m.getReturnType()).stream().anyMatch(r -> signature(r, "V", TOKEN))
                && index.methods(m.getReturnType()).stream().anyMatch(r -> instance(r)
                        && r.getParameterTypes().size() == 4 && r.getParameterTypes().get(0).toString().equals(LIST)
                        && r.getParameterTypes().get(1).toString().equals("Z")
                        && r.getParameterTypes().get(2).toString().equals("Z"))));
        index.resolve("tabs_ungroup", () -> unique(index.methods(index.require("tabs_ungrouper").result()),
                m -> instance(m) && signature(m, "V", TOKEN)));

        // Follow closeTabFromNative only to identify the contracts. Use the public remover
        // with dialogs enabled, preserving Chrome's shared-group checks and undo behavior.
        index.resolve("tabs_remover", () -> index.referenced(close(), r -> r.getDefiningClass().equals(MODEL)
                && r.getParameterTypes().isEmpty()));
        index.resolve("tabs_close", () -> index.referenced(close(), r ->
                r.getDefiningClass().equals(index.require("tabs_remover").result())
                && r.getParameterTypes().size() == 3 && r.getParameterTypes().get(1).toString().equals("Z")
                && r.getReturnType().equals("V")));
        index.resolve("tabs_single", () -> index.referenced(close(), r -> r.getDefiningClass().equals(params())
                && r.getParameterTypes().size() == 1 && r.getParameterTypes().get(0).toString().equals(TAB)));
        index.resolve("tabs_multiple", () -> unique(index.methods(params()), m -> !instance(m)
                && signature(m, index.require("tabs_single").result(), LIST)));
        // The native group menu shares a helper for CloseGroup and DeleteGroup.
        // Require the group factory and the same dialog-aware remover as individual tabs.
        index.resolve("tabs_close_group", () -> {
            Method menu = unique(index.anchored("CloseGroup"), m -> strings(m).contains("DeleteGroup")
                    && strings(m).contains("Ungroup") && references(m).stream().anyMatch(r ->
                    r.getDefiningClass().equals(MODEL) && r.getName().equals("containsTabGroup")
                            && signature(r, "Z", TOKEN)));
            Method helper = index.referenced(menu, r -> signature(r, "V", MODEL, TOKEN, "I", "Z", "Z",
                    "Lorg/chromium/base/Callback;"));
            Member remover = index.require("tabs_close");
            if (instance(helper) || references(helper).stream().noneMatch(r -> r.getDefiningClass().equals(params())
                    && signature(r, index.require("tabs_single").result(), TOKEN, MODEL))
                    || references(helper).stream().noneMatch(r -> Member.of(r, false).equals(remover))) {
                throw new IllegalStateException();
            }
            return helper;
        });
        index.resolve("tabs_build", () -> index.referenced(close(), r ->
                r.getDefiningClass().equals(index.require("tabs_single").result()) && signature(r, params())));
        // R8 inlines Builder.hideTabGroups. Follow the hide argument of the verified
        // group-menu helper to its builder field, never guess by field order.
        index.resolveField("tabs_hide_groups", () -> {
            Method helper = index.implementation(index.require("tabs_close_group"));
            String builder = index.require("tabs_build").owner();
            var fields = new ArrayList<FieldReference>();
            ChromeDexFlow.visit(helper, (op, origins, registers) -> {
                if (op.getOpcode().name.equals("iput-boolean") && op instanceof TwoRegisterInstruction store
                        && Integer.valueOf(4).equals(origins.get(store.getRegisterA()))
                        && op instanceof ReferenceInstruction ref && ref.getReference() instanceof FieldReference field
                        && field.getDefiningClass().equals(builder) && field.getType().equals("Z")) fields.add(field);
            });
            return uniqueField(fields, f -> true);
        });
    }

    private String params() { return index.require("tabs_close").parameters().get(0); }

    private Method close() {
        return index.named("Lorg/chromium/chrome/browser/tab/TabImpl;", "closeTabFromNative", "V", TAB);
    }
}
