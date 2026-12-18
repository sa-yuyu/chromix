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
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.StringReference;
import static io.github.chromix.host.ChromeDexIndex.*;

final class ChromeDexStartup {
    private final ChromeDexIndex index;

    ChromeDexStartup(ChromeDexIndex index) {
        this.index = index;
    }

    private Method homepageGetter() {
        // R8 may keep the two preference reads in separate boolean getters on HomepageManager.
        Set<Method> candidates = new LinkedHashSet<>();
        for (Method anchor : index.anchored("Chrome.Homepage.UseNTP")) {
            if (!instance(anchor)) continue;
            String owner = anchor.getDefiningClass();
            if (signature(anchor, GURL, "Z", "Z") && strings(anchor).contains("homepage_partner_enabled")) {
                candidates.add(anchor);
            } else if (signature(anchor, "Z")) {
                List<Method> methods = index.methods(owner);
                for (Method getter : methods) {
                    if (!instance(getter) || !signature(getter, GURL, "Z", "Z")) continue;
                    List<MethodReference> calls = references(getter);
                    if (calls.contains(anchor) && methods.stream().anyMatch(flag -> !flag.equals(anchor)
                            && instance(flag) && signature(flag, "Z") && calls.contains(flag)
                            && strings(flag).contains("homepage_partner_enabled"))) candidates.add(getter);
                }
            }
        }
        return unique(candidates, method -> references(method).stream().anyMatch(ref ->
                ref.getDefiningClass().equals(method.getDefiningClass()) && signature(ref, GURL)));
    }

    void discoverStartup() {
        index.resolve("homepage_url", this::homepageGetter);
        index.resolve("homepage_manager", () -> {
            String manager = index.require("homepage_url").owner();
            return unique(index.methods(manager), method -> !instance(method) && signature(method, manager)
                    && fieldReferences(method, "sget-object").stream().anyMatch(f -> manager.equals(f.getType())));
        });
        try {
            List<Method> activity = index.methods(TABBED);
            Method init = unique(activity, method -> instance(method) && strings(method).containsAll(List.of(
                    "ChromeTabbedActivity.initializeState", "NewTabPage.AsHomeSurface.ShownAtStartup")));
            Method decision = unique(activity, method -> instance(method) && signature(method, "Z")
                    && strings(method).contains("Chrome.StartSurface.LastVisibleTimeMs"));
            if (Collections.frequency(references(init), decision) != 1) throw new IllegalStateException("Startup call");
            // The first branch must check the selected tab model before any return-to-Chrome policy.
            var code = decision.getImplementation().getInstructions().iterator();
            Instruction load = code.next(), call = code.next();
            if (load.getOpcode() != Opcode.IGET_OBJECT || !(load instanceof TwoRegisterInstruction registers)
                    || !(((ReferenceInstruction) load).getReference() instanceof FieldReference selector)
                    || !TABBED.equals(selector.getDefiningClass())
                    || (call.getOpcode() != Opcode.INVOKE_INTERFACE && call.getOpcode() != Opcode.INVOKE_VIRTUAL)
                    || !(call instanceof FiveRegisterInstruction invoke)
                    || invoke.getRegisterCount() != 1 || invoke.getRegisterC() != registers.getRegisterA()
                    || !(((ReferenceInstruction) call).getReference() instanceof MethodReference guard)
                    || !selector.getType().equals(guard.getDefiningClass()) || !signature(guard, "Z")
                    || !branchesOnResult(code))
                throw new IllegalStateException("Startup private guard");
            index.resolved.put("startup_ntp", Member.of(decision, false));
            index.resolved.put("startup_selector", Member.of(selector, false));
            index.resolved.put("startup_private", Member.of(guard, false));
            discoverLastActiveUrl(init, decision);
        } catch (RuntimeException unavailable) {
            for (String key : List.of("startup_ntp", "startup_selector", "startup_private", "startup_orchestrator", "startup_load_state", "startup_last_url"))
                index.failures.put(key, "Startup decision unavailable");
            return;
        }
        discoverStartupLoad();
    }

    private void discoverLastActiveUrl(Method init, Method decision) {
        // initializeState reads the active URL for the home surface, then clears it before recording UMA.
        boolean afterDecision = false;
        Set<FieldReference> reads = new HashSet<>();
        Set<FieldReference> cleared = new HashSet<>();
        for (Instruction ins : init.getImplementation().getInstructions()) {
            if (!(ins instanceof ReferenceInstruction ref)) continue;
            if (decision.equals(ref.getReference())) afterDecision = true;
            if (!afterDecision) continue;
            if (ref.getReference() instanceof StringReference text
                    && "NewTabPage.AsHomeSurface.ShownAtStartup".equals(text.getString())) break;
            if (!(ref.getReference() instanceof FieldReference field) || !TABBED.equals(field.getDefiningClass())
                    || !"Ljava/lang/String;".equals(field.getType())) continue;
            if (ins.getOpcode() == Opcode.IGET_OBJECT) reads.add(field);
            if (ins.getOpcode() == Opcode.IPUT_OBJECT && reads.contains(field)) cleared.add(field);
        }
        if (cleared.size() == 1) index.resolved.put("startup_last_url", Member.of(cleared.iterator().next(), false));
        else index.failures.put("startup_last_url", "Startup active URL unavailable");
    }

    private void discoverStartupLoad() {
        try {
            Method init = unique(index.methods(TABBED), method -> instance(method)
                    && strings(method).containsAll(List.of("ChromeTabbedActivity.initializeState", "no-restore-state")));
            MethodReference load = uniqueReference(references(init));
            Method method = unique(index.methods(load.getDefiningClass()), m -> instance(m) && m.equals(load));
            // The two restoration flags are passed on to the tab store. Only the second is regular tabs.
            if (references(method).stream().noneMatch(ref -> signature(ref, "V", "Z", "Z")))
                throw new IllegalStateException("Tab store call");
            Instruction previous = null;
            boolean afterDecision = false;
            for (Instruction ins : init.getImplementation().getInstructions()) {
                if (ins instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call) {
                    if (Member.of(call, false).equals(index.require("startup_ntp"))) afterDecision = true;
                    if (call.equals(load) && afterDecision && ins.getOpcode() == Opcode.INVOKE_VIRTUAL
                            && ins instanceof FiveRegisterInstruction invoke && previous instanceof TwoRegisterInstruction get
                            && previous.getOpcode() == Opcode.IGET_OBJECT && get.getRegisterA() == invoke.getRegisterC()
                            && ((ReferenceInstruction) previous).getReference() instanceof FieldReference field
                            && TABBED.equals(field.getDefiningClass())
                            && load.getDefiningClass().equals(index.definition(field.getType()).getSuperclass())) {
                        index.resolved.put("startup_orchestrator", Member.of(field, false));
                        index.resolved.put("startup_load_state", Member.of(load, false));
                        discoverPendingTabs(method);
                        return;
                    }
                }
                previous = ins;
            }
            throw new IllegalStateException("Startup tab orchestrator");
        } catch (RuntimeException unavailable) {
            index.failures.put("startup_load_state", "Startup state unavailable");
            index.failures.put("startup_orchestrator", "Startup state unavailable");
        }
    }
    private void discoverPendingTabs(Method loadState) {
        try {
            // The primary store is called directly. The optional secondary store has a null guard.
            List<FieldReference> stores = new ArrayList<>();
            Instruction previous = null;
            for (Instruction ins : loadState.getImplementation().getInstructions()) {
                if (ins.getOpcode() == Opcode.INVOKE_INTERFACE && ins instanceof FiveRegisterInstruction invoke
                        && previous instanceof TwoRegisterInstruction read && previous.getOpcode() == Opcode.IGET_OBJECT
                        && read.getRegisterA() == invoke.getRegisterC()
                        && ((ReferenceInstruction) previous).getReference() instanceof FieldReference field
                        && loadState.getDefiningClass().equals(field.getDefiningClass())
                        && ((ReferenceInstruction) ins).getReference() instanceof MethodReference call
                        && field.getType().equals(call.getDefiningClass()) && signature(call, "V", "Z", "Z")) stores.add(field);
                previous = ins;
            }
            FieldReference store = uniqueField(stores, f -> true);
            List<Method> candidates = new ArrayList<>();
            for (ClassDef type : index.classes.values()) {
                if (!type.getInterfaces().contains(store.getType())) continue;
                for (Method m : type.getMethods()) if (instance(m) && signature(m, "V", "Z")
                        && strings(m).contains("LoadFirstTabState")) candidates.add(m);
            }
            Method restore = unique(candidates, m -> references(m).stream().anyMatch(ref ->
                    "Ljava/util/ArrayDeque;".equals(ref.getDefiningClass()) && "removeFirst".equals(ref.getName())));
            FieldReference queue = uniqueField(fieldReferences(restore, "iget-object"), field ->
                    "Ljava/util/ArrayDeque;".equals(field.getType()) && restore.getDefiningClass().equals(field.getDefiningClass()));
            Method restoreTab = unique(index.methods(restore.getDefiningClass()), m -> instance(m)
                    && m.getParameterTypes().size() == 3 && "Z".contentEquals(m.getParameterTypes().get(2))
                    && strings(m).stream().anyMatch(text -> text.startsWith("Incognito state mismatch.")));
            String details = restoreTab.getParameterTypes().get(0).toString();
            if (references(restore).stream().noneMatch(ref -> signature(ref, "V", details, "Z")))
                throw new IllegalStateException("Unknown first tab type");
            FieldReference url = uniqueField(index.fields(details), f -> !staticField(f) && "Ljava/lang/String;".equals(f.getType()));
            FieldReference merge = uniqueField(index.fields(details), f -> !staticField(f) && "Z".equals(f.getType()));
            // Missing TabState: Chrome checks the incognito tri-state for NOT_SET before restoring.
            List<FieldReference> guards = new ArrayList<>();
            Instruction last = null;
            for (Instruction ins : restoreTab.getImplementation().getInstructions()) {
                if ((ins.getOpcode() == Opcode.IF_EQZ || ins.getOpcode() == Opcode.IF_NEZ)
                        && last instanceof TwoRegisterInstruction read && last.getOpcode() == Opcode.IGET_BYTE
                        && read.getRegisterA() == ((OneRegisterInstruction) ins).getRegisterA()
                        && ((ReferenceInstruction) last).getReference() instanceof FieldReference f
                        && details.equals(f.getDefiningClass()) && "B".equals(f.getType())) guards.add(f);
                last = ins;
            }
            FieldReference privacy = uniqueField(guards, f -> true);
            index.resolved.put("startup_store", Member.of(store, false));
            index.resolved.put("startup_pending", Member.of(queue, false));
            index.resolved.put("startup_url", Member.of(url, false));
            index.resolved.put("startup_privacy", Member.of(privacy, false));
            index.resolved.put("startup_merge", Member.of(merge, false));
        } catch (RuntimeException unavailable) {
            for (String key : StartupTabQueue.KEYS)
                index.failures.put(key, "Startup tab queue unavailable");
        }
    }

    private static MethodReference uniqueReference(List<MethodReference> calls) {
        MethodReference found = null;
        for (MethodReference call : calls) if (signature(call, "V", "Z", "Z", "Lorg/chromium/base/Callback;")) {
            if (found != null) throw new IllegalStateException("Ambiguous startup load");
            found = call;
        }
        if (found == null) throw new IllegalStateException("Missing startup load");
        return found;
    }
}
