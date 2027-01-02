// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.StringReference;
import static io.github.chromix.host.ChromeDexIndex.*;

/** Offline DEX discovery for Chrome's native BottomBarView, top bar controls, Tab nav and AppMenu delegate. */
final class ChromeDexBottomBar {
    static final String BOTTOM_BAR_VIEW = "Lorg/chromium/chrome/browser/ui/bottombar/BottomBarView;";
    static final String BOTTOM_BAR_BUTTON = "Lorg/chromium/chrome/browser/ui/bottombar/BottomBarButtonContainer;";
    static final String TOOLBAR_PHONE = "Lorg/chromium/chrome/browser/toolbar/top/ToolbarPhone;";
    static final String LOCATION_BAR_PHONE = "Lorg/chromium/chrome/browser/omnibox/LocationBarPhone;";
    static final String MENU_BUTTON = "Lorg/chromium/chrome/browser/toolbar/menu_button/MenuButton;";
    static final String ACTIVITY_TAB_PROVIDER = "Lorg/chromium/chrome/browser/ActivityTabProvider;";
    static final String CALLBACK = "Lorg/chromium/base/Callback;";
    static final String COLOR_STATE_LIST = "Landroid/content/res/ColorStateList;";
    static final String RIPPLE_DRAWABLE = "Landroid/graphics/drawable/RippleDrawable;";
    static final String VIEW = "Landroid/view/View;";
    static final String IMAGE_BUTTON = "Landroid/widget/ImageButton;";

    static final String ANCHOR_POSITION_STARTUP = "Android.ToolbarPosition.PositionAtStartup";
    static final String ANCHOR_POSITION_CHANGED = "Android.ToolbarPosition.PositionPrefChanged";
    static final String ANCHOR_BOTTOM_BAR_ENABLED = "Chrome.BottomBar.Enabled";
    static final String ANCHOR_BOTTOM_BAR_IPH = "IPH_AndroidBottomBarEducationTooltips";

    private static final Map<String, String> EXTRA_MENU_KEYS = Map.of(
            "menu_key_title_condensed", "TITLE_CONDENSED",
            "menu_key_enabled", "ENABLED",
            "menu_key_checkable", "CHECKABLE",
            "menu_key_checked", "CHECKED",
            "menu_key_icon_show_badge", "ICON_SHOW_BADGE",
            "menu_key_icon_no_tint", "ICON_NO_TINT",
            "menu_key_additional_icons", "ADDITIONAL_ICONS");

    private final ChromeDexIndex index;

    ChromeDexBottomBar(ChromeDexIndex index) {
        this.index = index;
    }

    void discover() {
        discoverBottomBarCore();
        discoverBottomBarHost();
        discoverTopToolbarHiding();
        new ChromeDexAddressBar(index).discover();
        discoverTabNavigation();
        new ChromeDexTabs(index).discover();
        discoverAppMenuDelegate();
    }

    private void discoverBottomBarCore() {
        index.resolve("bottom_bar_user_enabled", () -> unique(index.anchored(ANCHOR_BOTTOM_BAR_ENABLED),
                m -> !instance(m) && signature(m, "Z")
                        && references(m).stream().anyMatch(r -> r.getName().equals("readBoolean"))));
        index.resolve("bottom_bar_enabled", () -> {
            Member prefGetter = index.require("bottom_bar_user_enabled");
            String owner = prefGetter.owner();
            return unique(index.methods(owner), m -> !instance(m) && signature(m, "Z", CONTEXT)
                    && !strings(m).contains(ANCHOR_BOTTOM_BAR_ENABLED)
                    && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(owner)
                            && r.getName().equals(prefGetter.name()) && signature(r, "Z"))
                    && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(owner)
                            && !r.getName().equals(m.getName()) && signature(r, "Z", CONTEXT)));
        });

        index.resolve("bottom_bar_eligible", () -> {
            Member enabled = index.require("bottom_bar_enabled");
            Method eligible = index.referenced(index.implementation(enabled),
                    r -> r.getDefiningClass().equals(enabled.owner()) && signature(r, "Z", CONTEXT));
            // Only override the known tablet / automotive / CachedFlag decision.
            var calls = references(eligible);
            if (instance(eligible) || calls.size() != 3
                    || !calls.get(0).getDefiningClass().equals("Lorg/chromium/ui/base/DeviceFormFactor;")
                    || !signature(calls.get(0), "Z", CONTEXT)
                    || !calls.get(1).getDefiningClass().equals("Lorg/chromium/base/DeviceInfo;")
                    || !signature(calls.get(1), "Z") || !signature(calls.get(2), "Z")) {
                throw new IllegalStateException("Unknown bottom bar eligibility checks");
            }
            return eligible;
        });
        index.resolve("bottom_bar_tablet", () -> index.referenced(
                index.implementation(index.require("bottom_bar_eligible")),
                r -> r.getDefiningClass().equals("Lorg/chromium/ui/base/DeviceFormFactor;")));
        index.resolve("bottom_bar_automotive", () -> index.referenced(
                index.implementation(index.require("bottom_bar_eligible")),
                r -> r.getDefiningClass().equals("Lorg/chromium/base/DeviceInfo;")));

        index.resolve("bottom_bar_show_toggle", () -> {
            Member eligible = index.require("bottom_bar_eligible");
            Method appearance = unique(index.methods("Lorg/chromium/chrome/browser/appearance/settings/AppearanceSettingsFragment;"), m ->
                    strings(m).contains("bottom_bar_switch")
                    && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(eligible.owner())
                            && r.getName().equals(eligible.name()) && signature(r, "Z", CONTEXT)));
            return unique(index.methods(eligible.owner()), m -> {
                if (instance(m) || !signature(m, "Z", CONTEXT)) return false;
                var calls = references(m);
                return calls.size() == 2 && calls.get(0).getDefiningClass().equals(eligible.owner())
                        && calls.get(0).getName().equals(eligible.name()) && signature(calls.get(0), "Z", CONTEXT)
                        && !calls.get(1).getDefiningClass().equals(eligible.owner()) && signature(calls.get(1), "Z")
                        && references(appearance).contains(m);
            });
        });

        index.resolve("bottom_bar_inflate", () -> index.named(BOTTOM_BAR_VIEW, "onFinishInflate", "V"));
        index.resolve("bottom_bar_slot_container", () -> unique(index.methods(BOTTOM_BAR_VIEW),
                m -> instance(m) && signature(m, BOTTOM_BAR_BUTTON, "I")));
        index.resolve("bottom_bar_set_slot_visible", () -> unique(index.methods(BOTTOM_BAR_VIEW),
                m -> instance(m) && signature(m, "V", "I", "Z")));
        index.resolve("bottom_bar_btn_tint", () -> unique(index.methods(BOTTOM_BAR_BUTTON),
                m -> instance(m) && signature(m, "V", COLOR_STATE_LIST, "I")));
        index.resolveField("bottom_bar_btn_child", () -> uniqueField(index.fields(BOTTOM_BAR_BUTTON),
                f -> !staticField(f) && f.getType().equals(VIEW)));
        index.resolve("bottom_bar_apply_theme", () -> {
            Member btnTint = index.require("bottom_bar_btn_tint");
            return unique(index.methods(BOTTOM_BAR_VIEW),
                    m -> instance(m) && signature(m, "V", "I")
                            && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(btnTint.owner())
                                    && r.getName().equals(btnTint.name())
                                    && signature(r, "V", COLOR_STATE_LIST, "I")));
        });
        index.resolve("bottom_bar_ripple_factory", () -> index.referenced(
                index.implementation(index.require("bottom_bar_apply_theme")),
                r -> signature(r, RIPPLE_DRAWABLE, CONTEXT, "I")));
        index.resolve("bottom_bar_iph_show", () -> unique(index.anchored(ANCHOR_BOTTOM_BAR_IPH),
                m -> instance(m) && signature(m, "V")
                        && references(m).stream().anyMatch(r -> "shouldTriggerHelpUi".equals(r.getName()))
                        && index.fields(m.getDefiningClass()).stream()
                                .anyMatch(f -> !staticField(f) && BOTTOM_BAR_VIEW.equals(f.getType()))));
    }

    private void discoverBottomBarHost() {
        record HostMatch(String hostType, Method attach, Method notifyMethod,
                         FieldReference coordField, FieldReference viewField) {}
        HostMatch[] cached = new HostMatch[1];
        RuntimeException[] hostError = {null};
        Runnable resolveAll = () -> {
            if (cached[0] != null) return;
            if (hostError[0] != null) throw hostError[0];
            try {
            List<HostMatch> matches = new ArrayList<>();
            Map<String, FieldReference> coords = new LinkedHashMap<>();
            index.indexMethods();
            for (ClassDef def : index.bottomBarOwners) {
                if (!index.methods(def.getType()).stream().anyMatch(m -> instance(m)
                        && m.getName().equals("destroy") && signature(m, "V"))) continue;
                List<FieldReference> barFields = new ArrayList<>();
                for (FieldReference f : index.fields(def.getType())) {
                    if (!staticField(f) && BOTTOM_BAR_VIEW.equals(f.getType())) barFields.add(f);
                }
                if (barFields.size() == 1) coords.put(def.getType(), barFields.get(0));
            }
            for (ClassDef def : index.classes.values()) {
                List<FieldReference> hostCoordFields = new ArrayList<>();
                for (FieldReference f : def.getInstanceFields()) {
                    if (coords.containsKey(f.getType())) hostCoordFields.add(f);
                }
                if (hostCoordFields.size() != 1) continue;
                FieldReference coordField = hostCoordFields.get(0);
                List<Method> notifies = new ArrayList<>();
                for (Method m : index.methods(def.getType())) {
                    if (instance(m) && signature(m, "V")
                            && references(m).stream().anyMatch(r -> CALLBACK.equals(r.getDefiningClass())
                                    && "onResult".equals(r.getName()) && signature(r, "V", "Ljava/lang/Object;"))) {
                        notifies.add(m);
                    }
                }
                if (notifies.size() > 1) continue;
                Method notify = notifies.isEmpty() ? null : notifies.get(0);
                List<Method> attaches = new ArrayList<>();
                for (Method m : index.methods(def.getType())) {
                    if (instance(m) && "V".equals(m.getReturnType())
                            && m.getParameterTypes().size() == 2
                            && CALLBACK.equals(m.getParameterTypes().get(1).toString())
                            && (notify != null ? references(m).contains(notify)
                                    : inlineSnapshotCallback(m))) {
                        attaches.add(m);
                    }
                }
                if (attaches.size() != 1) continue;
                matches.add(new HostMatch(def.getType(), attaches.get(0), notify,
                        coordField, coords.get(coordField.getType())));
            }
            if (matches.size() != 1) {
                throw new IllegalStateException("Expected one BottomBar host match, found " + matches.size());
            }
            cached[0] = matches.get(0);
            } catch (RuntimeException failure) {
                hostError[0] = failure;
                throw failure;
            }
        };
        index.resolve("bottom_bar_host_attach", () -> { resolveAll.run(); return cached[0].attach(); });
        index.resolve("bottom_bar_host_notify", () -> {
            resolveAll.run();
            if (cached[0].notifyMethod() == null) throw new IllegalStateException("Inline snapshot callback");
            return cached[0].notifyMethod();
        });
        index.resolveField("bottom_bar_host_coordinator", () -> { resolveAll.run(); return cached[0].coordField(); });
        index.resolveField("bottom_bar_coord_view", () -> { resolveAll.run(); return cached[0].viewField(); });
    }

    // Some builds inline the only snapshot notification into attach. Verify
    // the stored callback and its dispatch, never replay the entire attach.
    private boolean inlineSnapshotCallback(Method attach) {
        var reads = fieldReferences(attach, "iget-object");
        return fieldReferences(attach, "iput-object").stream().anyMatch(f ->
                f.getDefiningClass().equals(attach.getDefiningClass()) && CALLBACK.equals(f.getType())
                        && reads.contains(f))
                && references(attach).stream().anyMatch(r -> r.getName().equals("onResult")
                        && signature(r, "V", "Ljava/lang/Object;")
                        && index.implementsType(r.getDefiningClass(), CALLBACK));
    }

    private void discoverTopToolbarHiding() {
        FieldReference[] flagField = new FieldReference[1];
        Runnable findFlag = () -> {
            if (flagField[0] != null) return;
            Member enabled = index.require("bottom_bar_enabled");
            Method init = index.named(TOOLBAR_PHONE, "<init>", "V", CONTEXT, "Landroid/util/AttributeSet;");
            var body = init.getImplementation();
            if (body == null) throw new IllegalStateException("ToolbarPhone.<init> missing body");
            Set<FieldReference> found = new LinkedHashSet<>();
            int resultReg = -1;
            boolean pendingResult = false;
            for (Instruction ins : body.getInstructions()) {
                if (ins instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof MethodReference call
                        && call.getDefiningClass().equals(enabled.owner())
                        && call.getName().equals(enabled.name())
                        && signature(call, "Z", CONTEXT)) {
                    pendingResult = true;
                    resultReg = -1;
                    continue;
                }
                if (pendingResult && ins.getOpcode() == Opcode.MOVE_RESULT
                        && ins instanceof OneRegisterInstruction one) {
                    resultReg = one.getRegisterA();
                    pendingResult = false;
                    continue;
                }
                pendingResult = false;
                if (resultReg >= 0) {
                    if (ins.getOpcode() == Opcode.IPUT_BOOLEAN
                            && ins instanceof TwoRegisterInstruction two
                            && ins instanceof ReferenceInstruction ref
                            && ref.getReference() instanceof FieldReference field
                            && two.getRegisterA() == resultReg
                            && TOOLBAR_PHONE.equals(field.getDefiningClass())
                            && "Z".equals(field.getType())) {
                        found.add(field);
                        resultReg = -1;
                    } else if (ins.getOpcode().setsRegister()
                            && ins instanceof OneRegisterInstruction one
                            && one.getRegisterA() == resultReg) {
                        resultReg = -1;
                    }
                }
            }
            flagField[0] = uniqueField(found, f -> true);
        };

        index.resolve("toolbar_phone_show_back", () -> {
            findFlag.run();
            FieldReference field = flagField[0];
            return unique(index.methods(TOOLBAR_PHONE), m -> instance(m) && signature(m, "Z")
                    && fieldReferences(m, "iget").stream().anyMatch(f -> fieldMatches(f, Member.of(field, false))));
        });
        index.resolveField("toolbar_phone_menu_ctrl", () -> uniqueField(index.hierarchyFields(TOOLBAR_PHONE), f -> {
            if (staticField(f) || !index.classes.containsKey(f.getType())) return false;
            return index.methods(f.getType()).stream().anyMatch(m -> instance(m)
                    && m.getParameterTypes().equals(List.of(MENU_BUTTON)));
        }));
        index.resolve("toolbar_phone_update_menu", () -> {
            findFlag.run();
            FieldReference field = flagField[0];
            String ctrlType = index.require("toolbar_phone_menu_ctrl").result();
            return unique(index.methods(TOOLBAR_PHONE), m -> instance(m) && signature(m, "V")
                    && fieldReferences(m, "iget").stream().anyMatch(f -> fieldMatches(f, Member.of(field, false)))
                    && references(m).stream().anyMatch(r -> ctrlType.equals(r.getDefiningClass())
                            && signature(r, "V", "Z")));
        });
        index.resolve("menu_btn_set_visible", () -> {
            String ctrlType = index.require("toolbar_phone_menu_ctrl").result();
            return index.referenced(index.implementation(index.require("toolbar_phone_update_menu")),
                    r -> ctrlType.equals(r.getDefiningClass()) && signature(r, "V", "Z"));
        });
        index.resolve("location_bar_set_back_visible", () -> unique(index.methods(LOCATION_BAR_PHONE),
                m -> instance(m) && signature(m, "V", "Z")
                        && fieldReferences(m, "iget").stream().anyMatch(f ->
                                LOCATION_BAR_PHONE.equals(f.getDefiningClass()) && IMAGE_BUTTON.equals(f.getType()))
                        && references(m).stream().anyMatch(r -> VIEW.equals(r.getDefiningClass())
                                && "setVisibility".equals(r.getName()) && signature(r, "V", "I"))));
    }

    private void discoverTabNavigation() {
        index.resolve("activity_tab_set", () -> unique(index.methods(ACTIVITY_TAB_PROVIDER),
                m -> instance(m) && signature(m, "V", TAB)));

        Method[] baseClick = new Method[1];
        Runnable findBaseClick = () -> {
            if (baseClick[0] != null) return;
            Member click = index.require("menu_click");
            List<String> params = click.parameters();
            baseClick[0] = unique(index.activityMethods(), m -> instance(m)
                    && strings(m).contains("MobileMenuSettings")
                    && "Z".equals(m.getReturnType())
                    && m.getParameterTypes().stream().map(CharSequence::toString)
                            .collect(java.util.stream.Collectors.toList()).equals(params));
        };

        index.resolve("tab_can_go_back", () -> {
            findBaseClick.run();
            return tabCallBeforeAnchor(baseClick[0], "MobileMenuBack", 12, "Z");
        });
        index.resolve("tab_go_back", () -> {
            findBaseClick.run();
            return tabCallBeforeAnchor(baseClick[0], "MobileMenuBack", 12, "V");
        });
        index.resolve("tab_can_go_forward", () -> {
            findBaseClick.run();
            return tabCallBeforeAnchor(baseClick[0], "MobileMenuForward", 12, "Z");
        });
        index.resolve("tab_go_forward", () -> {
            findBaseClick.run();
            return tabCallBeforeAnchor(baseClick[0], "MobileMenuForward", 12, "V");
        });
    }

    private Method tabCallBeforeAnchor(Method method, String anchor, int window, String returnType) {
        var body = method.getImplementation();
        if (body == null) throw new IllegalStateException("Base menu click missing body");
        List<Instruction> code = new ArrayList<>();
        for (Instruction ins : body.getInstructions()) code.add(ins);
        Map<String, MethodReference> found = new LinkedHashMap<>();
        int anchorCount = 0;
        for (int i = 0; i < code.size(); i++) {
            Instruction ins = code.get(i);
            if (ins instanceof ReferenceInstruction ref
                    && ref.getReference() instanceof StringReference sr
                    && anchor.equals(sr.getString())) {
                anchorCount++;
                int start = Math.max(0, i - window);
                for (int j = start; j < i; j++) {
                    if (code.get(j) instanceof ReferenceInstruction callRef
                            && callRef.getReference() instanceof MethodReference call
                            && TAB.equals(call.getDefiningClass())
                            && signature(call, returnType)) {
                        found.put(Member.of(call, false).encode(), call);
                    }
                }
            }
        }
        if (anchorCount != 1) throw new IllegalStateException("Expected one anchor " + anchor + ", found " + anchorCount);
        if (found.size() != 1) throw new IllegalStateException("Expected one Tab " + returnType + " call before " + anchor + ", found " + found.size());
        MethodReference ref = found.values().iterator().next();
        return index.named(TAB, ref.getName(), returnType);
    }

    // The helper forwards its flags and supplies one additional flag to the handler.
    static boolean menuSignatures(MethodReference helper, MethodReference handler) {
        return (signature(helper, "Z", VIEW, "Z") && signature(handler, "Z", VIEW, "Z", "Z"))
                || (signature(helper, "Z", VIEW, "Z", "Z") && signature(handler, "Z", VIEW, "Z", "Z", "Z"));
    }

    private void discoverAppMenuDelegate() {
        // AppMenuButtonHelperImpl.showAppMenu is shared by touch, keyboard and accessibility.
        index.resolve("address_menu_show", () -> unique(index.anchored("MobileUsingMenuBySwButtonTap"),
                m -> instance(m) && index.fields(MENU_BUTTON).stream().anyMatch(f -> !staticField(f)
                        && f.getType().equals(m.getDefiningClass()))
                        && references(m).stream().anyMatch(r -> menuSignatures(m, r))));
        index.resolve("app_menu_item_extras", () -> {
            String base = index.definition(index.require("menu_build").owner()).getSuperclass();
            if (base == null) throw new IllegalStateException("Menu delegate superclass missing");
            return unique(index.methods(base), m -> instance(m) && signature(m, BUNDLE, PROPERTY));
        });
        index.resolve("app_menu_delegate_dismiss", () -> {
            String owner = index.require("menu_build").owner();
            return unique(index.methods(owner), m -> instance(m) && signature(m, "V")
                    && references(m).stream().anyMatch(r ->
                            "Landroid/view/Choreographer;".equals(r.getDefiningClass())
                                    && "getInstance".equals(r.getName())
                                    && signature(r, "Landroid/view/Choreographer;")));
        });
        index.resolveField("app_menu_delegate_model_list", () -> {
            Member build = index.require("menu_build");
            String base = index.definition(build.owner()).getSuperclass();
            return uniqueField(index.fields(base), f -> !staticField(f) && f.getType().equals(build.result())
                    && f instanceof org.jf.dexlib2.iface.Field field && (field.getAccessFlags() & 0x10) == 0);
        });
        FieldReference[] readAloud = new FieldReference[2];
        boolean[] readAloudDone = {false};
        RuntimeException[] readAloudError = {null};
        Runnable findReadAloud = () -> {
            if (readAloudDone[0]) return;
            if (readAloudError[0] != null) throw readAloudError[0];
            try {
                Member build = index.require("menu_build");
                String base = index.definition(build.owner()).getSuperclass();
                if (base == null) throw new IllegalStateException("Menu delegate superclass missing");
                String listType = build.result();
                Set<FieldReference> writtenInts = new HashSet<>();
                for (Method m : index.methods(base)) {
                    if (instance(m) && signature(m, "V", listType, TAB)) {
                        writtenInts.addAll(fieldReferences(m, "iput"));
                    }
                }
                List<FieldReference[]> matches = new ArrayList<>();
                for (Method m : index.methods(base)) {
                    if (!instance(m) || !signature(m, "V", listType)) continue;
                    boolean callsAdd = references(m).stream().anyMatch(r ->
                            "add".equals(r.getName()) && signature(r, "V", "I", "Ljava/lang/Object;"));
                    if (!callsAdd) continue;
                    var readBool = fieldReferences(m, "iget-boolean");
                    var writeBool = fieldReferences(m, "iput-boolean");
                    var bools = index.fields(base).stream()
                            .filter(f -> !staticField(f) && "Z".equals(f.getType())
                                    && f instanceof org.jf.dexlib2.iface.Field field
                                    && (field.getAccessFlags() & 0x10) == 0
                                    && readBool.contains(f) && writeBool.contains(f))
                            .collect(java.util.stream.Collectors.toList());
                    var readInt = fieldReferences(m, "iget");
                    var ints = index.fields(base).stream()
                            .filter(f -> !staticField(f) && "I".equals(f.getType())
                                    && readInt.contains(f) && writtenInts.contains(f))
                            .collect(java.util.stream.Collectors.toList());
                    if (bools.size() == 1 && ints.size() == 1) {
                        matches.add(new FieldReference[]{ints.get(0), bools.get(0)});
                    }
                }
                if (matches.size() != 1) {
                    throw new IllegalStateException("Expected one Read Aloud menu field pair, found " + matches.size());
                }
                readAloud[0] = matches.get(0)[0];
                readAloud[1] = matches.get(0)[1];
                readAloudDone[0] = true;
            } catch (RuntimeException failure) {
                readAloudError[0] = failure;
                throw failure;
            }
        };
        index.resolveField("app_menu_delegate_readaloud_pos", () -> { findReadAloud.run(); return readAloud[0]; });
        index.resolveField("app_menu_delegate_readaloud_added", () -> { findReadAloud.run(); return readAloud[1]; });

        record CoordChain(FieldReference rootField, FieldReference menuCoordField, FieldReference delegateField) {}
        CoordChain[] chain = new CoordChain[1];
        Runnable findChain = () -> {
            if (chain[0] != null) return;
            String delegateBase = index.definition(index.require("menu_build").owner()).getSuperclass();
            if (delegateBase == null) throw new IllegalStateException("Menu delegate superclass missing");
            List<CoordChain> matches = new ArrayList<>();
            for (FieldReference rootField : index.hierarchyFields(TABBED)) {
                if (staticField(rootField) || !index.classes.containsKey(rootField.getType())) continue;
                List<CoordChain> chains = new ArrayList<>();
                for (FieldReference field : index.definition(rootField.getType()).getInstanceFields()) {
                    if (!index.classes.containsKey(field.getType())) continue;
                    FieldReference delegate = menuDelegate(field.getType(), delegateBase);
                    if (delegate != null) chains.add(new CoordChain(rootField, field, delegate));
                }
                if (chains.size() == 1) matches.add(chains.get(0));
            }
            if (matches.size() != 1) {
                throw new IllegalStateException("Expected one RootUiCoordinator menu chain, found " + matches.size());
            }
            chain[0] = matches.get(0);
        };
        index.resolveField("activity_root_ui", () -> { findChain.run(); return chain[0].rootField(); });
        index.resolveField("root_ui_menu_coord", () -> { findChain.run(); return chain[0].menuCoordField(); });
        index.resolveField("menu_coord_delegate", () -> { findChain.run(); return chain[0].delegateField(); });

        Map<String, FieldReference> keysByName = new LinkedHashMap<>();
        boolean[] scanned = {false};
        RuntimeException[] scanError = {null};
        Runnable scanKeys = () -> {
            if (scanned[0]) return;
            if (scanError[0] != null) throw scanError[0];
            try {
            String owner = index.require("menu_key_id").owner();
            Method clinit = index.named(owner, "<clinit>", "V");
            var body = clinit.getImplementation();
            if (body == null) throw new IllegalStateException("AppMenuItemProperties.<clinit> missing body");
            Map<Integer, String> regString = new HashMap<>();
            Map<Integer, String> regKeyName = new HashMap<>();
            for (Instruction ins : body.getInstructions()) {
                Opcode op = ins.getOpcode();
                if ((op == Opcode.CONST_STRING || op == Opcode.CONST_STRING_JUMBO)
                        && ins instanceof OneRegisterInstruction one
                        && ins instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof StringReference sr) {
                    regString.put(one.getRegisterA(), sr.getString());
                    regKeyName.remove(one.getRegisterA());
                    continue;
                }
                if ((op == Opcode.INVOKE_DIRECT || op == Opcode.INVOKE_DIRECT_RANGE)
                        && ins instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof MethodReference call
                        && "<init>".equals(call.getName())
                        && !call.getParameterTypes().isEmpty()
                        && STRING.equals(call.getParameterTypes().get(0).toString())) {
                    int[] args = args(ins);
                    if (args.length >= 2) {
                        String keyName = regString.get(args[1]);
                        if (keyName != null) regKeyName.put(args[0], keyName);
                        else regKeyName.remove(args[0]);
                    }
                    continue;
                }
                // R8 may inline the property-key constructor. Track the string
                // stored on the receiver until that same key is published.
                if (op == Opcode.IPUT_OBJECT && ins instanceof TwoRegisterInstruction write
                        && ins instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof FieldReference field
                        && "Ljava/lang/String;".equals(field.getType())) {
                    String name = regString.get(write.getRegisterA());
                    if (name != null) regKeyName.put(write.getRegisterB(), name);
                    else regKeyName.remove(write.getRegisterB());
                    continue;
                }
                if (op == Opcode.SPUT_OBJECT
                        && ins instanceof OneRegisterInstruction one
                        && ins instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof FieldReference field
                        && owner.equals(field.getDefiningClass())) {
                    String keyName = regKeyName.get(one.getRegisterA());
                    if (keyName != null && EXTRA_MENU_KEYS.containsValue(keyName)) {
                        if (keysByName.putIfAbsent(keyName, field) != null) {
                            throw new IllegalStateException("Duplicate menu key field for " + keyName);
                        }
                    }
                    continue;
                }
                if (op.name.startsWith("move") && ins instanceof TwoRegisterInstruction two) {
                    String s = regString.get(two.getRegisterB());
                    if (s != null) regString.put(two.getRegisterA(), s); else regString.remove(two.getRegisterA());
                    String k = regKeyName.get(two.getRegisterB());
                    if (k != null) regKeyName.put(two.getRegisterA(), k); else regKeyName.remove(two.getRegisterA());
                    continue;
                }
                if (op.setsRegister() && ins instanceof OneRegisterInstruction one) {
                    regString.remove(one.getRegisterA());
                    regKeyName.remove(one.getRegisterA());
                }
            }
            scanned[0] = true;
            } catch (RuntimeException failure) {
                keysByName.clear();
                scanError[0] = failure;
                throw failure;
            }
        };

        for (var entry : EXTRA_MENU_KEYS.entrySet()) {
            index.resolveField(entry.getKey(), () -> {
                scanKeys.run();
                FieldReference field = keysByName.get(entry.getValue());
                if (field == null) throw new IllegalStateException("Missing menu property key " + entry.getValue());
                return field;
            });
        }
    }

    private static int[] args(Instruction instruction) {
        if (instruction instanceof FiveRegisterInstruction five) {
            return Arrays.copyOf(new int[]{five.getRegisterC(), five.getRegisterD(), five.getRegisterE(),
                    five.getRegisterF(), five.getRegisterG()}, five.getRegisterCount());
        }
        if (instruction instanceof RegisterRangeInstruction range) {
            int[] out = new int[range.getRegisterCount()];
            for (int i = 0; i < out.length; i++) out[i] = range.getStartRegister() + i;
            return out;
        }
        return new int[0];
    }

    // Only coordinators reachable from the activity can participate in this chain.
    private FieldReference menuDelegate(String type, String delegateBase) {
        FieldReference delegate = null;
        boolean hasContext = false;
        for (FieldReference field : index.definition(type).getInstanceFields()) {
            if (delegateBase.equals(field.getType())) {
                if (delegate != null) return null;
                delegate = field;
            }
            if (CONTEXT.equals(field.getType())) hasContext = true;
        }
        return hasContext ? delegate : null;
    }
}
