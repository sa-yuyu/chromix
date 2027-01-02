// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import static io.github.chromix.host.ChromeDexIndex.*;

final class ChromeDexMenu {
    private final ChromeDexIndex index;

    ChromeDexMenu(ChromeDexIndex index) {
        this.index = index;
    }

    void discoverAppMenu() {
        index.resolve("menu_build", () -> unique(index.anchored("MobileMenuDefaultBrowserPromoShown"), method -> instance(method) && method.getParameterTypes().isEmpty() && method.getReturnType().startsWith("L")));
        index.resolve("menu_group", () -> index.referenced(index.implementation(index.require("menu_build")), ref -> ref.getDefiningClass().equals(index.definition(index.require("menu_build").owner()).getSuperclass()) && signature(ref,"I")));
        index.resolveField("menu_context", () -> uniqueField(index.hierarchyFields(index.require("menu_build").owner()), field -> !staticField(field) && field.getType().equals(CONTEXT)));
        index.resolveField("menu_items", () -> uniqueField(index.hierarchyFields(index.require("menu_build").result()), field -> !staticField(field) && field.getType().equals("Ljava/util/ArrayList;")));
        index.resolve("menu_list_add_observer", () -> listObserverMethod("add"));
        index.resolve("menu_list_remove_observer", () -> listObserverMethod("remove"));
        index.resolve("menu_template", () -> index.referenced(index.implementation(index.require("menu_build")), ref -> signature(ref,PROPERTY,CONTEXT,"I","I","I","I")));
        index.resolve("menu_builder", () -> unique(index.methods(index.require("menu_template").owner()), method -> !instance(method) && method.getParameterTypes().size()==3
                && method.getParameterTypes().get(0).toString().startsWith("L") && method.getParameterTypes().subList(1,3).equals(List.of("I","Z")) && method.getReturnType().startsWith("L")));
        index.resolve("menu_model", () -> unique(index.methods(index.require("menu_builder").result()), method -> instance(method) && signature(method,PROPERTY)));
        index.resolveField("menu_handler", () -> uniqueField(index.hierarchyFields(index.require("menu_build").owner()), field -> !staticField(field) && field.getType().equals(index.require("menu_builder").parameters().get(0))));
        index.resolveField("menu_model_values", () -> uniqueField(index.fields(PROPERTY), field -> !staticField(field) && field.getType().equals("Ljava/util/Map;")));
        index.resolveField("menu_row_model", () -> {
            Set<String> owners=new HashSet<>();
            for (MethodReference ref : references(index.implementation(index.require("menu_build")))) if (ref.getName().equals("<init>") && signature(ref,"V",PROPERTY,"I")) owners.add(ref.getDefiningClass());
            if (owners.size()!=1) throw new IllegalStateException("Menu row constructor is not unique");
            return uniqueField(index.fields(owners.iterator().next()), field -> !staticField(field) && field.getType().equals(PROPERTY));
        });
        for (var entry : Map.of("menu_key_id",1,"menu_key_title",2,"menu_key_description",3,"menu_key_icon",4).entrySet())
            index.resolveField(entry.getKey(), () -> menuKey(index.implementation(index.require("menu_template")),entry.getValue()));
        index.resolve("menu_set", () -> unique(index.methods(PROPERTY), method -> instance(method) && signature(method,"V",index.require("menu_key_title").result(),"Ljava/lang/Object;")));
        index.resolve("menu_click", () -> {
            Method base=unique(index.activityMethods(), method -> strings(method).contains("MobileMenuSettings") && method.getReturnType().equals("Z")
                    && method.getParameterTypes().size()==4 && method.getParameterTypes().subList(0,3).equals(List.of("I","Z",BUNDLE)));
            return unique(index.methods("Lorg/chromium/chrome/browser/ChromeTabbedActivity;"), method -> method.getName().equals(base.getName()) && method.getParameterTypes().equals(base.getParameterTypes()) && method.getReturnType().equals("Z"));
        });
    }

    // ListModelBase inherits ListObservableImpl. Both registration methods delegate to
    // ObserverList, whose mutations are distinguishable even after name obfuscation.
    private Method listObserverMethod(String mutation) {
        String base = index.definition(index.require("menu_items").owner()).getSuperclass();
        return unique(index.methods(base), method -> {
            if (!instance(method) || !method.getReturnType().equals("V")
                    || method.getParameterTypes().size() != 1) return false;
            String type = method.getParameterTypes().get(0).toString();
            if (!index.classes.containsKey(type) || (index.definition(type).getAccessFlags() & 0x200) == 0)
                return false;
            var calls = references(method);
            if (calls.size() != 1) return false;
            var call = calls.iterator().next();
            if (!signature(call, "Z", "Ljava/lang/Object;")
                    || !index.classes.containsKey(call.getDefiningClass())) return false;
            Method change = index.referenced(method, ref -> ref.equals(call));
            return references(change).stream().anyMatch(ref ->
                    ref.getDefiningClass().equals("Ljava/util/ArrayList;") && ref.getName().equals(mutation));
        });
    }

    void discoverDownloads() {
        index.resolve("download_in_chrome", () -> {
            index.indexMethods();
            return unique(index.downloadDelegates, this::tabDownloadDelegate);
        });
        index.resolve("download_home", () -> {
            Method menu = index.implementation(index.require("menu_click"));
            if (!strings(menu).contains("MobileMenuDownloadManager"))
                throw new IllegalStateException("Download menu evidence missing");
            Method target = index.referenced(menu, ref -> ref.getDefiningClass().equals("Lorg/chromium/chrome/browser/download/DownloadUtils;")
                    && signature(ref, "Z", "Landroid/app/Activity;", TAB,
                            "Lorg/chromium/chrome/browser/profiles/OtrProfileId;", "I"));
            if (instance(target)) throw new IllegalStateException("Download manager must be static");
            return target;
        });
    }

    void discoverPageInfo() {
        index.resolve("page_info_update", () -> unique(index.methods(PAGE_INFO),
                method -> instance(method) && method.getName().equals("updatePermissionDisplay") && signature(method, "V")));
        index.resolveField("page_info_view", () -> uniqueField(index.fields(PAGE_INFO),
                field -> !staticField(field) && index.classes.containsKey(field.getType())
                        && "Landroid/widget/FrameLayout;".equals(index.definition(field.getType()).getSuperclass())
                        && index.methods(field.getType()).stream().anyMatch(m -> strings(m).contains("Unable to find click callback for view: "))));
        index.resolveField("page_info_row", () -> uniqueField(index.fields(index.require("page_info_view").result()),
                field -> !staticField(field) && field.getType().equals(PAGE_INFO_ROW)));
        index.resolveField("page_info_contents", () -> uniqueField(index.fields(PAGE_INFO),
                field -> !staticField(field) && field.getType().equals(CONTENTS)));
        index.resolve("page_info_dismiss", () -> {
            FieldReference dialogField = uniqueField(index.fields(PAGE_INFO), field -> !staticField(field)
                    && index.classes.containsKey(field.getType())
                    && index.fields(field.getType()).stream().anyMatch(f -> !staticField(f) && f.getType().equals("Landroid/app/Dialog;")));
            String dialogType = dialogField.getType();
            return unique(index.methods(PAGE_INFO), method -> instance(method) && signature(method, "V")
                    && references(method).size() == 1
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals(dialogType) && signature(ref, "V", "Z")));
        });
        index.resolve("page_info_launch", () -> unique(index.methods(PAGE_INFO), method -> instance(method)
                && method.getReturnType().equals("V") && method.getParameterTypes().size() == 1
                && index.classes.containsKey(method.getParameterTypes().get(0).toString())
                && (index.definition(method.getParameterTypes().get(0).toString()).getAccessFlags() & 0x200) != 0
                && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/util/ArrayDeque;")
                        && ref.getName().equals("addFirst"))));
        index.resolve("page_info_subpage_removed", () -> {
            String iface = index.require("page_info_launch").parameters().get(0);
            Method onDismiss = unique(index.methods(PAGE_INFO), method -> instance(method)
                    && signature(method, "V", PROPERTY, "I")
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/util/ArrayDeque;")
                            && ref.getName().equals("removeFirst"))
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals(iface)
                            && signature(ref, "V")));
            return index.referenced(onDismiss, ref -> ref.getDefiningClass().equals(iface) && signature(ref, "V"));
        });
        index.resolveField("page_info_row_icon", () -> uniqueField(index.fields(PAGE_INFO_ROW),
                field -> !staticField(field) && field.getType().equals("Landroid/widget/ImageView;")));
        index.resolveField("page_info_row_title", () -> pageInfoRowTextField(true));
        index.resolveField("page_info_row_subtitle", () -> pageInfoRowTextField(false));
        index.resolveField("page_info_about_id", () -> additionalRowId(false));
        index.resolveField("page_info_history_id", () -> additionalRowId(true));
    }

    // Chrome inlines createAdditionalRowViews into PageInfoController. These are generated
    // view IDs, not APK resources. Match the owning controller, never the row order.
    private FieldReference additionalRowId(boolean history) {
        Method setup = unique(index.methods(PAGE_INFO), method -> references(method).stream().anyMatch(
                ref -> PAGE_INFO_ROW.equals(ref.getDefiningClass()) && ref.getName().equals("<init>")));
        List<FieldReference> ids = new ArrayList<>();
        Instruction previous = null;
        for (Instruction instruction : setup.getImplementation().getInstructions()) {
            if (instruction instanceof ReferenceInstruction invoke && invoke.getReference() instanceof MethodReference call
                    && call.getName().equals("setId") && signature(call, "V", "I")
                    && previous instanceof ReferenceInstruction read && read.getOpcode() == Opcode.SGET
                    && read.getReference() instanceof FieldReference field && field.getType().equals("I")) {
                ids.add(field);
            }
            previous = instruction;
        }
        return uniqueField(ids, field -> {
            String owner = field.getDefiningClass();
            if (!index.classes.containsKey(owner)) return false;
            var fields = index.fields(owner);
            if (fields.stream().noneMatch(f -> f.getType().equals(PAGE_INFO_ROW))
                    || fields.stream().noneMatch(f -> f.getType().equals(PAGE_INFO))) return false;
            if (history) {
                if (fields.stream().noneMatch(f -> f.getType().equals(
                        "Lorg/chromium/chrome/browser/history/BrowsingHistoryBridge;"))) return false;
            } else if (!index.definition(owner).getInterfaces().isEmpty()
                    || fields.stream().noneMatch(f -> f.getType().equals(CONTENTS))
                    || !strings(setup).contains("Could not parse proto: %s")) return false;
            Method init = index.named(owner, "<clinit>", "V");
            var writes = fieldReferences(init, "sput");
            return writes.contains(field) && writes.stream().filter(f -> f.getType().equals("I")).count() == 1
                    && references(init).stream().anyMatch(ref -> ref.getDefiningClass().equals("Landroid/view/View;")
                            && ref.getName().equals("generateViewId") && signature(ref, "I"));
        });
    }

    private List<FieldReference> cachedPageInfoRowTextFields;

    // NativePageHost.downloadUrl uses only the tab. Accept a standalone delegate only
    // when its constructor merely stores arguments and downloadUrl reads only that tab.
    private boolean tabDownloadDelegate(Method method) {
        String owner = method.getDefiningClass();
        List<FieldReference> reads = fieldReferences(method, "iget");
        if (reads.isEmpty() || reads.stream().anyMatch(f -> !owner.equals(f.getDefiningClass()) || !TAB.equals(f.getType()))
                || references(method).stream().noneMatch(m -> m.getName().equals("getWebContents") && signature(m, CONTENTS))) return false;
        Method init = unique(index.methods(owner), m -> m.getName().equals("<init>"));
        var args = init.getParameterTypes();
        if (args.size() != 4 || !TAB.contentEquals(args.get(0)) || args.stream().anyMatch(p -> p.charAt(0) != 'L')) return false;
        for (Instruction i : init.getImplementation().getInstructions()) {
            if (i.getOpcode() == Opcode.INVOKE_DIRECT && i instanceof ReferenceInstruction ref
                    && ref.getReference() instanceof MethodReference m && m.getDefiningClass().equals("Ljava/lang/Object;")
                    && m.getName().equals("<init>") && signature(m, "V")) continue;
            if (i.getOpcode() != Opcode.IPUT_OBJECT && i.getOpcode() != Opcode.RETURN_VOID) return false;
        }
        return reads.stream().allMatch(f -> f.equals(parameterStore(init, 0)));
    }

    private FieldReference pageInfoRowTextField(boolean title) {
        if (cachedPageInfoRowTextFields == null) {
            Method setParams = unique(index.methods(PAGE_INFO_ROW), method -> instance(method)
                    && !method.getName().equals("<init>") && method.getReturnType().equals("V")
                    && method.getParameterTypes().size() == 1
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Landroid/widget/TextView;")
                            && ref.getName().equals("setSingleLine")));
            List<FieldReference> order = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (FieldReference field : fieldReferences(setParams, "iget")) {
                if (field.getDefiningClass().equals(PAGE_INFO_ROW) && field.getType().equals("Landroid/widget/TextView;")
                        && seen.add(field.getName())) order.add(field);
            }
            if (order.size() != 2) throw new IllegalStateException("Expected two PageInfoRowView TextView fields, found " + order.size());
            cachedPageInfoRowTextFields = order;
        }
        return cachedPageInfoRowTextFields.get(title ? 0 : 1);
    }

    private static FieldReference menuKey(Method method,int parameter) {
        List<FieldReference> found=new ArrayList<>();
        ChromeDexFlow.visit(method,(instruction,origins,regs) -> {
            if (instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call && regs.length==3
                    && ((call.getDefiningClass().equals("Ljava/util/Map;") && call.getName().equals("put"))
                    || (call.getDefiningClass().equals(PROPERTY) && call.getReturnType().equals("V")))
                    && origins.get(regs[1]) instanceof FieldReference field && Integer.valueOf(parameter).equals(origins.get(regs[2]))) found.add(field);
        });
        return uniqueField(found,field -> true);
    }
}
