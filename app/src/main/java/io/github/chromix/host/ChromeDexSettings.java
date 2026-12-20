// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import static io.github.chromix.host.ChromeDexIndex.*;

final class ChromeDexSettings {
    private final ChromeDexIndex index;

    ChromeDexSettings(ChromeDexIndex index) {
        this.index = index;
    }

    void discoverSettingsHost() {
        index.resolve("settings_title", () -> unique(index.methods(EMPTY), method -> instance(method)
                && method.getParameterTypes().isEmpty() && method.getReturnType().startsWith("L")
                && !method.getName().equals("toString")));
        index.resolve("settings_title_factory", () -> {
            Member title = index.require("settings_title");
            Method impl = unique(index.methods(EMPTY), method -> method.getName().equals(title.name())
                    && signature(method, title.result()));
            List<MethodReference> factories = references(impl).stream()
                    .filter(ref -> signature(ref, title.result()) && !ref.getDefiningClass().equals(EMPTY)).collect(java.util.stream.Collectors.toList());
            if (factories.size() != 1) throw new IllegalStateException("Title factory is not unique");
            MethodReference ref = factories.get(0);
            return unique(index.methods(ref.getDefiningClass()), method -> !instance(method)
                    && method.getName().equals(ref.getName()) && signature(method, title.result()));
        });
        if (!index.resolved.containsKey("settings_title_factory")) index.resolve("settings_title_inline", () -> {
            // R8 may inline the supplier factory. Never mutate the cached Chrome search title.
            Member title = index.require("settings_title");
            Method getter = index.implementation(title);
            String type = title.result();
            int allocations = 0;
            for (Instruction insn : getter.getImplementation().getInstructions()) {
                if (insn.getOpcode() == Opcode.NEW_INSTANCE && insn instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof org.jf.dexlib2.iface.reference.TypeReference allocated
                        && type.equals(allocated.getType())) allocations++;
            }
            List<MethodReference> calls = references(getter);
            if (allocations != 1 || calls.stream().anyMatch(ref -> signature(ref, type)))
                throw new IllegalStateException("Ambiguous title supplier");
            boolean hasNoArg = index.methods(type).stream().anyMatch(m -> instance(m) && m.getName().equals("<init>") && signature(m, "V"));
            boolean hasInitialValue = index.methods(type).stream().anyMatch(m -> instance(m) && m.getName().equals("<init>") && signature(m, "V", "Ljava/lang/Object;"));
            if (!hasNoArg && !hasInitialValue) throw new IllegalStateException("Unsupported title supplier constructor");
            return unique(index.methods(type), m -> instance(m) && m.getName().equals("set")
                    && signature(m, "V", "Ljava/lang/Object;") && calls.contains(m));
        });
        index.resolve("settings_view", () -> unique(index.methods(EMPTY), method -> instance(method) && signature(method,
                "Landroid/view/View;", "Landroid/view/LayoutInflater;", "Landroid/view/ViewGroup;", "Landroid/os/Bundle;")));
        index.resolve("settings_created", () -> unique(index.methods(EMPTY), method -> instance(method)
                && signature(method, "V", "Landroid/view/View;", "Landroid/os/Bundle;")));
        index.resolve("settings_save", () -> unique(index.methods(EMPTY), method -> instance(method)
                && signature(method, "V", "Landroid/os/Bundle;") && strings(method).contains("ImageSrc")));
        index.resolve("settings_main", () -> unique(index.methods("Lorg/chromium/chrome/browser/settings/MainSettings;"),
                method -> instance(method) && signature(method, "V", "Ljava/lang/String;", "Landroid/os/Bundle;")));
        index.resolve("settings_navigation", () -> unique(index.methods("Lorg/chromium/chrome/browser/settings/SettingsNavigationFactory;"),
                method -> !instance(method) && method.getParameterTypes().equals(List.of("Landroid/content/Context;"))
                        && method.getReturnType().startsWith("L")));
        index.resolve("settings_open", () -> unique(index.methods(index.require("settings_navigation").result()), method -> instance(method)
                && signature(method, "V", "Landroid/content/Context;", "Ljava/lang/Class;", "Landroid/os/Bundle;", "Z")));
        index.resolve("settings_close", () -> unique(index.methods(index.require("settings_navigation").result()), method -> instance(method)
                && signature(method, "V", index.definition(EMPTY).getSuperclass())));
        index.resolve("fragment_activity", () -> {
            String base = index.definition(EMPTY).getSuperclass();
            Method required = unique(index.methods(base), method -> instance(method)
                    && signature(method, "Landroidx/fragment/app/FragmentActivity;")
                    && strings(method).stream().anyMatch(text -> text.contains("not attached to an activity")));
            Set<Member> calls = new HashSet<>();
            for (MethodReference ref : references(required)) if (ref.getDefiningClass().equals(base)
                    && signature(ref, "Landroidx/fragment/app/FragmentActivity;")) calls.add(Member.of(ref, false));
            if (calls.size() != 1) throw new IllegalStateException("Nullable activity getter is not unique");
            Member ref = calls.iterator().next();
            return unique(index.methods(base), method -> method.getName().equals(ref.name()) && signature(method, ref.result()));
        });
    }

    void discoverSettingsLifecycle() {
        index.resolve("fragment_context", () -> {
            String base=index.definition(EMPTY).getSuperclass();
            Method required=unique(index.methods(base), method -> signature(method,CONTEXT) && strings(method).stream().anyMatch(value -> value.contains("not attached to a context")));
            return index.referenced(required, ref -> ref.getDefiningClass().equals(base) && signature(ref,CONTEXT));
        });
        index.resolve("settings_screen", () -> unique(index.hierarchyMethods("Lorg/chromium/chrome/browser/settings/MainSettings;"), method -> instance(method) && signature(method,SCREEN)));
        for (var entry : Map.of("lifecycle_resume","onResume","lifecycle_pause","onPause","lifecycle_destroy","onDestroyView").entrySet())
            index.resolve(entry.getKey(), () -> unique(index.anchored(" did not call through to super."+entry.getValue()+"()"), method -> instance(method) && signature(method,"V")
                    && strings(method).contains("Fragment#"+entry.getValue())));
        index.resolveField("lifecycle_fragment", () -> {
            String owner=index.require("lifecycle_resume").owner();
            if (!owner.equals(index.require("lifecycle_pause").owner()) || !owner.equals(index.require("lifecycle_destroy").owner()))
                throw new IllegalStateException("Fragment lifecycle owners disagree");
            return uniqueField(index.fields(owner), field -> !staticField(field) && field.getType().equals(index.definition(EMPTY).getSuperclass()));
        });
        index.resolve("settings_back_activity", () -> unique(index.methods("Lorg/chromium/chrome/browser/settings/SettingsActivity;"), method -> instance(method)
                && signature(method, "V", index.definition(EMPTY).getSuperclass())
                && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/lang/ref/WeakReference;") && ref.getName().equals("<init>"))));
        index.resolve("settings_back_host", () -> unique(index.methods("Lorg/chromium/chrome/browser/settings/SettingsHostFragment;"), method -> instance(method)
                && signature(method, "V", index.definition(EMPTY).getSuperclass())
                && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/lang/ref/WeakReference;") && ref.getName().equals("<init>"))));
    }

    void discoverPreferences() {
        index.resolve("preference_find", () -> unique(index.methods(index.definition(SCREEN).getSuperclass()), method -> instance(method) && signature(method,PREF,TEXT)));
        index.resolve("preference_add", () -> unique(index.methods(index.definition(SCREEN).getSuperclass()), method -> instance(method) && signature(method,"V",PREF)
                && strings(method).stream().anyMatch(value -> value.startsWith("Found duplicated key:"))));
        index.resolve("preference_key", () -> unique(index.methods(PREF), method -> signature(method,"V",STRING) && strings(method).contains("Preference does not have a key assigned.")));
        index.resolve("preference_summary", () -> unique(index.methods(PREF), method -> signature(method,"V",TEXT) && strings(method).contains("Preference already has a SummaryProvider set.")));
        index.resolve("preference_title", () -> unique(index.methods(PREF), method -> signature(method,"V",TEXT)
                && !method.getName().equals(index.require("preference_summary").name()) && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Landroid/text/TextUtils;") && ref.getName().equals("equals"))));
        index.resolveField("preference_order_value", () -> {
            Method compare=index.referenced(index.named(PREF,"compareTo","I","Ljava/lang/Object;"), ref -> ref.getDefiningClass().equals(PREF) && signature(ref,"I",PREF));
            return uniqueField(fieldReferences(compare,"iget"), field -> field.getDefiningClass().equals(PREF) && field.getType().equals("I"));
        });
        index.resolve("preference_order", () -> unique(index.methods(PREF), method -> signature(method,"V","I")
                && fieldReferences(method,"iput").stream().anyMatch(field -> fieldMatches(field,index.require("preference_order_value")))));
        index.resolveField("preference_children", () -> uniqueField(index.fields(index.definition(SCREEN).getSuperclass()), field -> !staticField(field) && field.getType().equals("Ljava/util/ArrayList;")));
        index.resolve("preference_extras", () -> unique(index.methods(PREF), method -> instance(method) && signature(method,BUNDLE)));
        index.resolveField("preference_fragment", () -> {
            Method getter=unique(index.methods(PREF), method -> instance(method) && signature(method,STRING) && !method.getName().equals("toString"));
            return uniqueField(fieldReferences(getter,"iget"), field -> field.getDefiningClass().equals(PREF) && field.getType().equals(STRING));
        });
    }

    void discoverProfilePreferences() {
        index.resolve("profile_manager_regular", () -> unique(index.methods(PROFILE_MANAGER), method -> !instance(method)
                && signature(method, PROFILE)
                && strings(method).contains("Browser hasn't finished initialization yet!")));
        index.resolveField("profile_manager_initialized", () -> uniqueField(
                fieldReferences(index.implementation(index.require("profile_manager_regular")), "sget"),
                field -> field.getDefiningClass().equals(PROFILE_MANAGER) && field.getType().equals("Z")));
        index.resolve("user_prefs_get", () -> {
            List<Method> candidates = new ArrayList<>();
            for (ClassDef type : index.classes.values()) {
                for (Method method : type.getMethods()) {
                    if (!instance(method) && signature(method, PREF_SERVICE, BROWSER_CONTEXT)) candidates.add(method);
                }
            }
            return unique(candidates, method -> true);
        });
        index.resolve("pref_service_get_string", () -> unique(index.methods(PREF_SERVICE),
                method -> instance(method) && signature(method, STRING, STRING)));
        index.resolve("pref_service_set_string", () -> unique(index.methods(PREF_SERVICE),
                method -> instance(method) && signature(method, "V", STRING, STRING)));
        index.resolve("pref_service_get_boolean", () -> {
            Method reader = unique(index.methods(DO_NOT_TRACK_SETTINGS),
                    method -> strings(method).contains("enable_do_not_track"));
            return index.referenced(reader, ref -> ref.getDefiningClass().equals(PREF_SERVICE) && signature(ref, "Z", STRING));
        });
        index.resolve("pref_service_set_boolean", () -> unique(index.methods(PREF_SERVICE),
                method -> instance(method) && signature(method, "V", STRING, "Z")));
        index.resolve("pref_service_clear", () -> unique(index.methods(PREF_SERVICE),
                method -> instance(method) && signature(method, "V", STRING)));
    }
}
