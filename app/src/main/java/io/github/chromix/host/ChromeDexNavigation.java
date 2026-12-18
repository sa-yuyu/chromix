// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import static io.github.chromix.host.ChromeDexIndex.*;

final class ChromeDexNavigation {
    private final ChromeDexIndex index;

    ChromeDexNavigation(ChromeDexIndex index) {
        this.index = index;
    }

    void discoverWarmup() {
        try {
            index.resolved.put("replace_warmup_entry", Member.of(replaceWarmupEntry(), false));
        } catch (RuntimeException unavailable) {
            index.failures.put("replace_warmup_entry", "Navigation replacement flag unavailable");
        }
        index.resolve("contents_warm_renderer", () -> unique(index.methods("Lorg/chromium/content/browser/webcontents/WebContentsImpl;"),
                method -> instance(method) && signature(method, "V", STRING)
                        && references(method).stream().anyMatch(ref -> ref.getName().equals("isDestroyed"))
                        && references(method).stream().anyMatch(ref -> signature(ref, "V", "I", "J",
                                "Ljava/lang/Object;", "Ljava/lang/Object;"))));
    }

    void discoverTabs() {
        index.resolve("activity_tab", () -> unique(index.activityMethods(), method -> instance(method) && signature(method, TAB)
                && references(method).stream().anyMatch(ref -> ref.getReturnType().equals(MODEL))));
        index.resolve("activity_from_contents", () -> unique(index.activityMethods(), method -> !instance(method)
                && signature(method, method.getDefiningClass(), CONTENTS)
                && references(method).stream().anyMatch(ref -> signature(ref, "Landroid/app/Activity;", CONTENTS))));
        index.resolve("tab_selector", () -> unique(index.activityMethods(), method -> instance(method)
                && method.getParameterTypes().isEmpty() && method.getReturnType().startsWith("L")
                && strings(method).contains("Attempting to access TabModelSelector before initialization")));
        index.resolve("selector_model", () -> unique(index.methods(index.require("tab_selector").result()),
                method -> instance(method) && signature(method, MODEL, "Z")));
        index.resolve("tab_creator", () -> unique(index.activityMethods(), method -> instance(method)
                && method.getParameterTypes().equals(List.of("Z")) && method.getReturnType().startsWith("L")
                && strings(method).contains("Attempting to access TabCreator before initialization")));
        discoverPlusButtons();
        index.resolve("resume_created_contents", this::resumeCreatedContents);
        index.resolve("create_tab", () -> unique(index.methods(index.require("tab_creator").result()), method -> instance(method)
                && signature(method, TAB, "Lorg/chromium/content_public/browser/LoadUrlParams;", "I", TAB, "I")));
    }

    void discoverFrameIdentity() {
        index.resolve("frame_id", () -> {
            Method factory = unique(index.methods(FRAME), method -> !instance(method) && method.getName().equals("create")
                    && signature(method, FRAME, "J", "Lorg/chromium/content/browser/framehost/RenderFrameHostDelegate;", "Z", "I", "I"));
            List<MethodReference> constructors = references(factory).stream()
                    .filter(ref -> ref.getName().equals("<init>") && signature(ref, "V", "I", "I")).collect(java.util.stream.Collectors.toList());
            if (constructors.size() != 1) throw new IllegalStateException("Frame ID constructor is not unique");
            String id = constructors.get(0).getDefiningClass();
            ClassDef definition = index.definition(id);
            long fields = 0;
            for (var field : definition.getInstanceFields()) {
                if (!field.getType().equals("I")) throw new IllegalStateException("Frame ID has an unexpected field");
                fields++;
            }
            if (fields != 2) throw new IllegalStateException("Frame ID must contain two integers");
            unique(index.methods(id), method -> method.getName().equals("equals") && signature(method, "Z", "Ljava/lang/Object;"));
            return unique(index.methods(FRAME), method -> instance(method) && signature(method, id));
        });
        index.resolve("frame_url", () -> unique(index.methods(FRAME), method -> instance(method)
                && signature(method, "Lorg/chromium/url/GURL;")));
    }

    void discoverNavigation() {
        // @CalledByNative contracts retain names and full signatures. Trace parameter stores;
        // neither field names nor declaration order are part of the selection criteria.
        String[] start = {GURL,"I",GURL,"Z","Z","Lorg/chromium/url/Origin;","I","Z","Z","Z","Z","J","Z","Z",STRING,"J",CONTENTS};
        String[] finish = {GURL,"Z","Z","Z","Z","Z","I","I",STRING,"I","Z","Z",STRING,"Lorg/chromium/content_public/browser/Page;","Z","Ljava/util/Map;","I"};
        for (var entry : Map.of("nav_primary",3,"nav_same_document",4,"nav_transition",6,"nav_gesture",8,"nav_contents",16).entrySet())
            index.resolveField(entry.getKey(), () -> parameterStore(index.named(NAV,"didStart","V",start),entry.getValue()));
        index.resolveField("nav_url", () -> parameterStore(index.named(NAV,"didFinish","V",finish),0));
        index.resolveField("nav_renderer", () -> parameterStore(index.named(NAV,"<init>","V","J",GURL,"Z","Z","Z","Z","Z","Z"),2));
        for (var entry : Map.of("nav_error",1,"nav_committed",2,"nav_page",13).entrySet())
            index.resolveField(entry.getKey(), () -> parameterStore(index.named(NAV,"didFinish","V",finish),entry.getValue()));
        index.resolveField("url_spec", () -> uniqueField(index.fields(GURL), field -> !staticField(field) && field.getType().equals(STRING)));
        index.resolveField("url_valid", () -> uniqueField(index.fields(GURL), field -> !staticField(field) && field.getType().equals("Z")));
        index.resolveField("download_tab", () -> uniqueField(index.fields("Lorg/chromium/chrome/browser/tab/TabWebContentsDelegateAndroidImpl;"),
                field -> !staticField(field) && index.implementsType(field.getType(),TAB)));
    }

    void discoverFrameObservers() {
        index.resolveField("observer_list", () -> uniqueField(index.fields(PROXY), field -> !staticField(field) && index.implementsType(field.getType(),"Ljava/lang/Iterable;")));
        index.resolveField("observer_contents", () -> uniqueField(index.fields(index.definition(PROXY).getSuperclass()), field -> !staticField(field) && field.getType().equals(CONTENTS)));
        index.resolve("observer_proxy", () -> index.named(PROXY,"getFromWebContents",PROXY,CONTENTS));
        index.resolve("main_frame", () -> index.referenced(index.anchor("PageContentProviderImpl.queryGetVisibleUrl"), ref -> ref.getDefiningClass().equals(CONTENTS) && signature(ref,RFH)));
        index.resolve("frame_lifecycle", () -> unique(index.methods(FRAME), method -> instance(method) && signature(method,"I")
                && references(method).stream().anyMatch(ref -> signature(ref,"I","I","J"))));
        index.resolve("frame_evaluate", () -> unique(index.methods(FRAME), method -> instance(method)
                && signature(method,"V",STRING,"Lorg/chromium/content_public/browser/JavaScriptCallback;")
                && isolatedWorldCall(method)));
    }

    void discoverScriptInstallation() {
        index.resolve("install_intercept", () -> {
            String base = "Lorg/chromium/components/navigation_interception/InterceptNavigationDelegate;";
            List<Method> candidates = new ArrayList<>();
            for (ClassDef type : index.classes.values()) if (base.equals(type.getSuperclass()) && index.methods(type.getType()).stream().anyMatch(method -> strings(method).contains("Android.TabNavigationInterceptResult."))) candidates.addAll(index.methods(type.getType()));
            return unique(candidates, method -> instance(method) && method.getReturnType().equals("V")
                    && method.getParameterTypes().size()==6 && method.getParameterTypes().subList(0,5).equals(List.of(NAV,GURL,"Z","Z","Z"))
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals(method.getParameterTypes().get(5).toString())
                        && ref.getName().equals("onResult") && signature(ref,"V","Ljava/lang/Object;")));
        });
        index.resolve("install_result", () -> index.named(index.require("install_intercept").parameters().get(5),"onResult","V","Ljava/lang/Object;"));
    }

    private static boolean plusClick(Method m) {
        return instance(m) && m.getName().equals("onClick") && signature(m, "V", "Landroid/view/View;");
    }

    private void discoverPlusButtons() {
        // The address-bar shortcut has a different click listener from the tab switcher.
        index.resolve("plus_address_bar", () -> {
            String creator = index.require("tab_creator").result();
            return unique(index.anchored("MobileTopToolbarOptionalButtonNewTab"), m -> plusClick(m)
                    && references(m).stream().anyMatch(r -> signature(r, creator, "Z"))
                    && references(m).stream().anyMatch(r -> creator.equals(r.getDefiningClass())
                            && signature(r, "V", "I")));
        });
        index.resolve("plus_toolbar", () -> unique(index.anchored("MobileTopToolbarNewTabButton"), m -> plusClick(m)
                && strings(m).contains("MobileToolbarStackViewNewIncognitoTab")
                && references(m).stream().anyMatch(r -> TABBED.equals(r.getDefiningClass())
                        && signature(r, index.require("tab_creator").result(), "Z"))));
        index.resolve("plus_ntp_url", () -> {
            Method launch = index.anchor("TabCreator.launchNtp");
            if (!strings(launch).contains("chrome-native://newtab/")) throw new IllegalStateException("Missing NTP URL");
            List<MethodReference> urls = references(launch).stream().filter(r -> signature(r, STRING, STRING))
                    .collect(java.util.stream.Collectors.toList());
            if (urls.size() != 1) throw new IllegalStateException("Ambiguous NTP resolver");
            MethodReference url = urls.get(0);
            return unique(index.methods(url.getDefiningClass()), m -> m.equals(url) && instance(m)
                    && m.getImplementation() != null && strings(m).contains("chrome://newtab/"));
        });
        for (boolean dialog : new boolean[]{true, false}) {
            index.resolve(dialog ? "plus_group_dialog" : "plus_group_strip", () -> unique(index.anchored("MobileNewTabOpened."),
                    m -> plusClick(m) && strings(m).contains("chrome-native://newtab/")
                    && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(index.require("plus_ntp_url").owner())
                            && signature(r, STRING, STRING))
                    && (dialog ? strings(m).contains("TabGridDialog.Exit") : references(m).stream().anyMatch(r ->
                            TAB.equals(r.getDefiningClass()) && r.getName().equals("isIncognito") && signature(r, "Z")))));
        }
    }

    private Method resumeCreatedContents() {
        String creator = index.require("tab_creator").result();
        List<Method> candidates = new ArrayList<>();
        for (ClassDef type : index.classes.values()) {
            if (!type.getInterfaces().contains(creator) && !creator.equals(type.getSuperclass())
                    && !creator.equals(type.getType())) continue;
            for (Method method : type.getMethods()) {
                if (!instance(method) || !signature(method, TAB, "Lorg/chromium/content_public/browser/LoadUrlParams;",
                        STRING, "I", TAB, "I", "Landroid/content/Intent;", "Z")) continue;
                Set<String> markers = strings(method);
                if (!markers.contains("ChromeTabCreator.createNewTab") || !markers.contains("com.android.chrome.parent_intent")) continue;
                for (MethodReference ref : references(method)) {
                    if (ref.getDefiningClass().equals(CONTENTS) && signature(ref, "V")) {
                        candidates.add(unique(index.methods(CONTENTS), m -> instance(m) && m.getName().equals(ref.getName()) && signature(m, "V")));
                    }
                }
            }
        }
        return unique(candidates, method -> true);
    }

    // NavigationControllerImpl.loadUrl, Chromium 159: the JNI boolean tail is
    // local resources, renderer initiated, replace entry, gesture, clear history, PDF, redirect.
    // Reject changed layouts rather than ever writing a neighboring flag (notably clear history).
    private FieldReference replaceWarmupEntry() {
        if (!index.verifiedWarmupDex) throw new IllegalStateException("Unverified navigation controller");
        String params = "Lorg/chromium/content_public/browser/LoadUrlParams;";
        Method load = unique(index.methods(NAVIGATION_CONTROLLER),
                m -> instance(m) && signature(m, "Lorg/chromium/content_public/browser/NavigationResult;", params));
        List<FieldReference> flags = fieldReferences(load, "iget-boolean").stream()
                .filter(f -> params.equals(f.getDefiningClass())).collect(java.util.stream.Collectors.toList());
        if (new HashSet<>(flags).size() != 6 || flags.size() != 6) throw new IllegalStateException();
        Map<Integer, FieldReference> registers = new HashMap<>();
        FieldReference candidate = null;
        for (Instruction ins : load.getImplementation().getInstructions()) {
            if (ins.getOpcode() == Opcode.INVOKE_STATIC_RANGE && ins instanceof RegisterRangeInstruction call
                    && ins instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference method
                    && method.getDefiningClass().equals("LJ/N;") && method.getName().equals("OIIIIJJJOOOOOOOOOOZZZZZZZ")) {
                int start = call.getStartRegister() + call.getRegisterCount() - flags.size();
                if (candidate != null) throw new IllegalStateException();
                for (int i = 0; i < flags.size(); i++) {
                    if (!flags.get(i).equals(registers.get(start + i))) throw new IllegalStateException();
                }
                candidate = flags.get(1);
            }
            if (ins.getOpcode().setsRegister() && ins instanceof OneRegisterInstruction dest) {
                FieldReference value = null;
                if (ins.getOpcode() == Opcode.IGET_BOOLEAN && ins instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof FieldReference field) value = field;
                else if (ins.getOpcode().name.startsWith("move") && ins instanceof TwoRegisterInstruction move)
                    value = registers.get(move.getRegisterB());
                registers.put(dest.getRegisterA(), value);
            }
        }
        return Objects.requireNonNull(candidate);
    }

    private boolean isolatedWorldCall(Method method) {
        int[] found={0};
        ChromeDexFlow.visit(method,(instruction,origins,regs) -> {
            if (!(instruction instanceof ReferenceInstruction ref) || !(ref.getReference() instanceof MethodReference call)) return;
            // Multiplexed JNI: dispatcher selector is intentionally unconstrained. Validate
            // world ID, script and callback argument positions, and that the callee is native.
            if (signature(call,"V","I","I","J","Ljava/lang/Object;","Ljava/lang/Object;") && regs.length==6
                    && Long.valueOf(4).equals(origins.get(regs[1])) && Integer.valueOf(0).equals(origins.get(regs[4])) && Integer.valueOf(1).equals(origins.get(regs[5]))) {
                Method nativeMethod=index.named(call.getDefiningClass(),call.getName(),call.getReturnType(),call.getParameterTypes().stream().map(CharSequence::toString).toArray(String[]::new));
                if ((nativeMethod.getAccessFlags() & 0x100)!=0) found[0]++;
            }
        });
        return found[0]==1;
    }
}
