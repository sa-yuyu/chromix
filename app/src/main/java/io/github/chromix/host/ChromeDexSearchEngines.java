// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.*;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.StringReference;
import static io.github.chromix.host.ChromeDexIndex.*;

/** Dynamic DEX discovery for Chrome 159+ custom search engines and the Omnibox quick-switch bar. */
final class ChromeDexSearchEngines {
    static final String TURL = "Lorg/chromium/components/search_engines/TemplateUrl;";
    static final String TURL_SERVICE = "Lorg/chromium/components/search_engines/TemplateUrlService;";
    static final String SITE_SEARCH_SETTINGS = "Lorg/chromium/chrome/browser/search_engines/settings/SiteSearchSettings;";
    static final String AUTOCOMPLETE_CONTROLLER = "Lorg/chromium/chrome/browser/omnibox/suggestions/AutocompleteController;";
    static final String SEARCH_ENGINE_SERVICE = "Lorg/chromium/chrome/browser/omnibox/SearchEngineService;";
    static final String COOKIE_CONTROLS = "Lorg/chromium/components/content_settings/CookieControlsBridge;";
    static final String STATUS_VIEW = "Lorg/chromium/chrome/browser/omnibox/status/StatusView;";
    static final String SEARCH_ACTIVITY = "Lorg/chromium/chrome/browser/searchwidget/SearchActivity;";
    static final String CHROME_BASE_PREF = "Lorg/chromium/components/browser_ui/settings/ChromeBasePreference;";
    static final String ON_CLICK = "Landroid/view/View$OnClickListener;";
    static final String DRAWABLE = "Landroid/graphics/drawable/Drawable;";
    static final String MATCH = "Lorg/chromium/components/omnibox/AutocompleteMatch;";
    static final String BITMAP = "Landroid/graphics/Bitmap;";
    static final String CALLBACK = "Lorg/chromium/base/Callback;";
    static final String JNI_PTR = "Lorg/jni_zero/JniPtr;";
    static final String JNI_UNIQUE_PTR = "Lorg/jni_zero/JniUniquePtr;";
    static final String ARRAY_LIST = "Ljava/util/ArrayList;";
    static final String LIST = "Ljava/util/List;";
    static final String RUNNABLE = "Ljava/lang/Runnable;";

    static final String[] KEYS = {
            "site_search_flag_field", "site_search_flag_enabled",
            "turl_factory_get", "turl_service_native_ptr", "turl_service_run_loaded",
            "turl_service_is_loaded", "turl_service_default", "turl_service_full_name",
            "turl_service_observer_remove", "turl_service_observer_add",
            "turl_keyword", "turl_short_name", "turl_prepopulated", "turl_builtin_icon",
            "turl_native_ptr", "site_search_dialog_init", "site_search_dialog_build", "site_search_dialog_service",
            "site_search_settings_create", "site_search_settings_site_section", "site_search_section_mediator",
            "site_search_add_runnable", "site_search_dialog_title_key", "site_search_dialog_add_save",
            "preference_icon", "preference_click_listener", "preference_bind", "view_holder_item_view",
            "site_search_cat_ptr_field", "site_search_cat_close", "site_search_jni_ptr_get",
            "omnibox_coord_enter", "omnibox_coord_mediator",
            "omnibox_med_input", "omnibox_med_controller", "omnibox_med_context",
            "omnibox_med_provider", "omnibox_med_text_provider", "omnibox_med_begin",
            "omnibox_med_set_site", "omnibox_med_strip_keyword", "omnibox_text_get",
            "omnibox_provider_profile", "omnibox_provider_contents",
            "omnibox_input_get_site", "omnibox_input_set_site",
            "omnibox_input_user_text", "omnibox_input_page_class",
            "omnibox_input_current_url", "omnibox_input_session_mode",
            "omnibox_input_zero_suggest", "omnibox_session_mode_fn",
            "omnibox_site_ctor", "omnibox_site_keyword", "omnibox_site_full_name",
            "omnibox_site_entered_space", "omnibox_site_starter_id", "omnibox_site_preview",
            "omnibox_controller_start", "omnibox_controller_native_ptr",
            "omnibox_controller_sync_jni", "omnibox_match_keyword", "omnibox_match_url",
            "omnibox_dse_service_get", "omnibox_dse_icon",
            "profile_is_otr",
            "status_fusebox_enabled",
            "status_med_update", "status_med_search_icon", "status_med_set_click",
            "status_med_visibility", "status_med_model", "status_med_context",
            "status_med_url_focus", "status_med_default_icon", "status_med_site_icon",
            "status_med_fusebox_click", "status_view_icon_image",
            "status_med_session", "status_session_input",
            "status_icon_drawable_ctor", "status_icon_bitmap_ctor",
            "status_icon_bitmap_field", "status_icon_drawable_field",
            "status_icon_res_field", "status_icon_tint_field",
            "status_prop_click_key", "status_prop_icon_key",
            "status_model_get", "status_binder_bind"
    };

    static final String[] JNI_KEYS = {
            "turl_jni_get_all",
            "turl_jni_set_default",
            "turl_jni_is_managed",
            "turl_jni_display_url",
            "turl_jni_add",
            "turl_jni_remove",
            "site_search_cat_create",
            "site_search_cat_list"
    };

    // Only retain narrow candidates for this scan. Dependency and uniqueness checks
    // stay in the individual rules below, after the shared DEX pass is complete.
    static final class Candidates {
        final List<Method> factories = new ArrayList<>();
        final List<Method> fusebox = new ArrayList<>();
        final List<Method> dialogInitializers = new ArrayList<>();
        final List<Method> dialogBuilders = new ArrayList<>();
        final List<Method> saveActions = new ArrayList<>();
        final List<Method> categoryCallers = new ArrayList<>();
        final Set<String> binders = new LinkedHashSet<>();
        final Set<ClassDef> urlOwners = new LinkedHashSet<>();
        final List<String> statusMediators = new ArrayList<>();

        void recordField(ClassDef owner, String type) {
            if (TURL.equals(type)) urlOwners.add(owner);
            if (SEARCH_ENGINE_SERVICE.equals(type) && !statusMediators.contains(owner.getType())) {
                for (var field : owner.getInstanceFields()) {
                    if (COOKIE_CONTROLS.equals(field.getType())) {
                        statusMediators.add(owner.getType());
                        break;
                    }
                }
            }
        }

        void recordSignature(Method method) {
            String result = method.getReturnType();
            if (!instance(method)) {
                if (TURL_SERVICE.equals(result) && signature(method, TURL_SERVICE, PROFILE)) factories.add(method);
                if ("Z".equals(result) && signature(method, "Z", PROFILE, TURL_SERVICE)) fusebox.add(method);
            } else if (PROPERTY.equals(result)) {
                dialogBuilders.add(method);
            }
            if (!"V".equals(result)) return;
            var params = method.getParameterTypes();
            if (params.size() == 2 && PROPERTY.contentEquals(params.get(0)) && STATUS_VIEW.contentEquals(params.get(1)))
                binders.add(method.getDefiningClass());
            if (params.size() != 3 || !instance(method) || method.getImplementation() == null) return;
            if (PROPERTY.contentEquals(params.get(0)) && TURL.contentEquals(params.get(2))) dialogInitializers.add(method);
            if (STRING.contentEquals(params.get(0)) && STRING.contentEquals(params.get(1))
                    && STRING.contentEquals(params.get(2))) saveActions.add(method);
        }
    }

    static boolean isCategoryCall(MethodReference call) {
        return "OIJ".equals(call.getName()) && "LJ/N;".equals(call.getDefiningClass())
                && signature(call, "Ljava/lang/Object;", "I", "I", "J");
    }

    private final ChromeDexIndex index;

    ChromeDexSearchEngines(ChromeDexIndex index) {
        this.index = index;
    }

    void discover() {
        discoverFeatureFlag();
        discoverTemplateUrlService();
        discoverMultiplexedJni();
        discoverCategorizedLists();
        discoverSiteSearchDialog();
        discoverOmniboxSession();
        discoverSearchEngineService();
        discoverStatusBar();
    }

    private void discoverFeatureFlag() {
        index.resolveField("site_search_flag_field", () -> {
            List<FieldReference> found = new ArrayList<>();
            for (Method m : index.anchored("OmniboxSiteSearch")) {
                if (!m.getName().equals("<clinit>")) continue;
                var code = instructions(m);
                for (int i = 0; i < code.size(); i++) {
                    if (!(code.get(i) instanceof ReferenceInstruction ref)
                            || !(ref.getReference() instanceof StringReference sr)
                            || !"OmniboxSiteSearch".equals(sr.getString())) continue;
                    // Expect const-string "OmniboxSiteSearch", invoke-static factory, move-result-object, sput-object field.
                    int end = Math.min(code.size(), i + 6);
                    for (int j = i + 1; j < end; j++) {
                        Instruction insn = code.get(j);
                        if (insn.getOpcode() == Opcode.SPUT_OBJECT
                                && insn instanceof ReferenceInstruction fref
                                && fref.getReference() instanceof FieldReference field) {
                            found.add(field);
                            break;
                        }
                    }
                }
            }
            return uniqueField(found, f -> true);
        });
        index.resolve("site_search_flag_enabled", () -> {
            String flagType = index.require("site_search_flag_field").result();
            return unique(index.methods(flagType), m -> instance(m) && signature(m, "Z"));
        });
    }

    private void discoverTemplateUrlService() {
        index.resolve("turl_factory_get", () -> unique(index.search().factories, m -> true));
        index.resolveField("turl_service_native_ptr", () ->
                uniqueField(index.fields(TURL_SERVICE), f -> !staticField(f) && "J".equals(f.getType())));
        index.resolve("turl_service_run_loaded", () ->
                unique(index.methods(TURL_SERVICE), m -> instance(m) && signature(m, "V", RUNNABLE)));
        index.resolve("turl_service_is_loaded", () -> {
            Method run = index.implementation(index.require("turl_service_run_loaded"));
            return index.referenced(run, ref -> TURL_SERVICE.equals(ref.getDefiningClass()) && signature(ref, "Z"));
        });
        index.resolve("turl_service_default", () ->
                unique(index.methods(TURL_SERVICE), m -> instance(m) && signature(m, TURL)));
        index.resolve("turl_service_observer_remove", () -> {
            Method destroy = unique(index.methods(SITE_SEARCH_SETTINGS), m -> instance(m)
                    && signature(m, "V") && references(m).stream().anyMatch(r -> "close".equals(r.getName()) && signature(r, "V")));
            return index.referenced(destroy, ref -> TURL_SERVICE.equals(ref.getDefiningClass())
                    && ref.getReturnType().equals("V") && ref.getParameterTypes().size() == 1
                    && !RUNNABLE.equals(ref.getParameterTypes().get(0).toString()));
        });
        index.resolve("turl_service_observer_add", () -> {
            Member remove = index.require("turl_service_observer_remove");
            String obs = remove.parameters().get(0);
            return unique(index.methods(TURL_SERVICE), m -> instance(m)
                    && signature(m, "V", obs) && !m.getName().equals(remove.name()));
        });
        index.resolve("turl_keyword", () -> templateUrlToStringCalls().get(0));
        index.resolve("turl_short_name", () -> templateUrlToStringCalls().get(1));
        index.resolve("turl_prepopulated", () -> {
            Method toString = index.named(TURL, "toString", STRING);
            if (!strings(toString).contains("TemplateURL -- keyword: "))
                throw new IllegalStateException("Unexpected TemplateUrl.toString()");
            return index.referenced(toString, ref -> TURL.equals(ref.getDefiningClass()) && signature(ref, "Z"));
        });
        index.resolve("turl_builtin_icon", () ->
                unique(index.methods(TURL), m -> instance(m) && signature(m, BITMAP)));
        index.resolve("profile_is_otr", () -> index.named(PROFILE, "isOffTheRecord", "Z"));
    }

    private List<Method> templateUrlToStringCalls() {
        Method toString = index.named(TURL, "toString", STRING);
        if (!strings(toString).contains("TemplateURL -- keyword: "))
            throw new IllegalStateException("Unexpected TemplateUrl.toString()");
        List<Method> calls = new ArrayList<>();
        for (MethodReference ref : references(toString)) {
            if (TURL.equals(ref.getDefiningClass()) && signature(ref, STRING)) {
                calls.add(index.named(TURL, ref.getName(), STRING));
            }
        }
        if (calls.size() != 2 || calls.get(0).getName().equals(calls.get(1).getName()))
            throw new IllegalStateException("Unexpected TemplateUrl string getters: " + calls.size());
        return calls;
    }

    private void discoverMultiplexedJni() {
        index.resolveJni("turl_jni_set_default", () -> {
            Method onClick = index.anchor("SearchEngine_ManualChange");
            Member nativePtr = index.require("turl_service_native_ptr");
            return findJniWithNativePtr(onClick, nativePtr, "LJ/N;", "VIJO", 0, 2);
        });
        index.resolveJni("turl_jni_get_all", () -> {
            String adapter = index.anchor("SearchEngine_ManualChange").getDefiningClass();
            Member nativePtr = index.require("turl_service_native_ptr");
            List<JniTarget> found = new ArrayList<>();
            for (Method m : index.methods(adapter)) {
                if (m.getImplementation() == null) continue;
                var code = instructions(m);
                for (int i = 0; i < code.size(); i++) {
                    if (!(code.get(i) instanceof ReferenceInstruction ref)
                            || !(ref.getReference() instanceof MethodReference call)
                            || !"LJ/N;".equals(call.getDefiningClass())
                            || !"VJO".equals(call.getName())
                            || !signature(call, "V", "I", "J", "Ljava/lang/Object;")) continue;
                    int[] args = callArgs(code.get(i));
                    if (args.length < 4) continue;
                    if (!readsField(code, i, args[1], nativePtr)) continue;
                    if (!isNewArrayList(code, i, args[3])) continue;
                    Integer sw = constInt(code, i, args[0]);
                    if (sw != null) found.add(new JniTarget(Member.of(call, true), sw));
                }
            }
            return uniqueJni(found);
        });
        index.resolveJni("turl_jni_is_managed", () -> {
            Method managed = index.anchor("), is managed=");
            Member nativePtr = index.require("turl_service_native_ptr");
            var code = instructions(managed);
            List<JniTarget> found = new ArrayList<>();
            for (int i = 0; i < code.size(); i++) {
                if (!(code.get(i) instanceof ReferenceInstruction ref)
                        || !(ref.getReference() instanceof StringReference sr)
                        || !"), is managed=".equals(sr.getString())) continue;
                // Walk backwards up to 120 instructions for the ZJ(switchNum, turlService.c) call.
                // Or inspect all ZJ calls in this method on turl_service_native_ptr.
                for (int j = 0; j < i; j++) {
                    if (!(code.get(j) instanceof ReferenceInstruction callRef)
                            || !(callRef.getReference() instanceof MethodReference call)
                            || !"LJ/N;".equals(call.getDefiningClass())
                            || !"ZJ".equals(call.getName())
                            || !signature(call, "Z", "I", "J")) continue;
                    int[] args = callArgs(code.get(j));
                    if (args.length < 3) continue;
                    if (!readsField(code, j, args[1], nativePtr)) continue;
                    Integer sw = constInt(code, j, args[0]);
                    if (sw != null) found.add(new JniTarget(Member.of(call, true), sw));
                }
            }
            return uniqueJni(found);
        });
    }

    private void discoverCategorizedLists() {
        index.resolveJni("site_search_cat_create", () -> {
            Method c2 = index.anchor("custom_search_engine_item_list");
            Member nativePtr = index.require("turl_service_native_ptr");
            var code = instructions(c2);
            List<JniTarget> found = new ArrayList<>();
            for (int i = 0; i < code.size(); i++) {
                if (!(code.get(i) instanceof ReferenceInstruction ref)
                        || !(ref.getReference() instanceof MethodReference call)
                        || !"LJ/N;".equals(call.getDefiningClass())
                        || !"OJ".equals(call.getName())
                        || !signature(call, "Ljava/lang/Object;", "I", "J")) continue;
                int[] args = callArgs(code.get(i));
                if (args.length < 3) continue;
                if (!readsField(code, i, args[1], nativePtr)) continue;
                Integer sw = constInt(code, i, args[0]);
                if (sw != null) found.add(new JniTarget(Member.of(call, true), sw));
            }
            return uniqueJni(found);
        });
        index.resolveField("site_search_cat_ptr_field", () -> {
            Method destroy = unique(index.methods(SITE_SEARCH_SETTINGS), m -> instance(m)
                    && signature(m, "V") && references(m).stream().anyMatch(r -> "close".equals(r.getName()) && signature(r, "V")));
            Method close = index.referenced(destroy, r -> "close".equals(r.getName()) && signature(r, "V"));
            return uniqueField(index.fields(close.getDefiningClass()), f -> !staticField(f) && JNI_UNIQUE_PTR.equals(f.getType()));
        });
        index.resolve("site_search_cat_close", () -> {
            String holder = index.require("site_search_cat_ptr_field").owner();
            return index.named(holder, "close", "V");
        });
        index.resolve("site_search_jni_ptr_get", () -> {
            String holder = index.require("site_search_cat_ptr_field").owner();
            Map<String, Method> found = new LinkedHashMap<>();
            for (Method m : index.search().categoryCallers) {
                if (!readsHolder(m, holder)) continue;
                for (MethodReference r : references(m)) {
                    if (signature(r, "J", JNI_PTR)) {
                        Method target = index.named(r.getDefiningClass(), r.getName(), "J", JNI_PTR);
                        found.put(Member.of(target, true).encode(), target);
                    }
                }
            }
            return unique(found.values(), m -> true);
        });
        index.resolveJni("site_search_cat_list", () -> {
            String holder = index.require("site_search_cat_ptr_field").owner();
            List<JniTarget> found = new ArrayList<>();
            Set<Integer> categoriesSeen = new HashSet<>();
            for (Method m : index.search().categoryCallers) {
                if (!readsHolder(m, holder)) continue;
                var code = instructions(m);
                for (int i = 0; i < code.size(); i++) {
                    if (!(code.get(i) instanceof ReferenceInstruction ref)
                            || !(ref.getReference() instanceof MethodReference call)
                            || !isCategoryCall(call)) continue;
                    int[] args = callArgs(code.get(i));
                    if (args.length < 4) continue;
                    Integer sw = constInt(code, i, args[0]);
                    Integer cat = constInt(code, i, args[1]);
                    if (sw != null && cat != null) {
                        categoriesSeen.add(cat);
                        JniTarget t = new JniTarget(Member.of(call, true), sw);
                        if (found.stream().noneMatch(e -> e.encode().equals(t.encode()))) found.add(t);
                    }
                }
            }
            if (!categoriesSeen.contains(0) || !categoriesSeen.contains(1))
                throw new IllegalStateException("Expected categorized site search calls 0 and 1, got " + categoriesSeen);
            return uniqueJni(found);
        });
    }

    private static boolean readsHolder(Method method, String holder) {
        return fieldReferences(method, "iget-object").stream().anyMatch(f -> holder.equals(f.getType()));
    }

    private static List<JniTarget> addCalls(Method method, Member nativePtr) {
        return findJniCalls(method, nativePtr, "LJ/N;", "ZJOOO",
                new String[]{"Z", "I", "J", "Ljava/lang/Object;", "Ljava/lang/Object;", "Ljava/lang/Object;"}, 0, 1);
    }

    private void discoverSiteSearchDialog() {
        index.resolve("turl_native_ptr", () -> index.named(TURL, "getNativePtr", "J"));
        index.resolve("site_search_dialog_init", () -> {
            Member nativePtr = index.require("turl_service_native_ptr");
            return unique(index.search().dialogInitializers, m -> !findJniCalls(m, nativePtr, "LJ/N;", "OJJ",
                    new String[]{"Ljava/lang/Object;", "I", "J", "J"}, 0, 1).isEmpty());
        });
        index.resolveField("site_search_dialog_service", () -> {
            String mediator = index.require("site_search_dialog_init").owner();
            return uniqueField(index.fields(mediator), f -> !staticField(f) && TURL_SERVICE.equals(f.getType()));
        });
        index.resolve("site_search_dialog_build", () -> {
            String mediator = index.require("site_search_dialog_init").owner();
            return unique(index.search().dialogBuilders, m -> signature(m, PROPERTY, "Landroid/view/View;", mediator, "I", "I"));
        });
        index.resolveJni("turl_jni_display_url", () -> {
            Method init = index.implementation(index.require("site_search_dialog_init"));
            Member nativePtr = index.require("turl_service_native_ptr");
            return uniqueJni(findJniCalls(init, nativePtr, "LJ/N;", "OJJ",
                    new String[]{"Ljava/lang/Object;", "I", "J", "J"}, 0, 1));
        });
        index.resolveJni("turl_jni_add", () -> {
            String saveAction = index.require("site_search_dialog_init").parameters().get(1);
            Member nativePtr = index.require("turl_service_native_ptr");
            List<JniTarget> found = new ArrayList<>();
            for (Method m : index.search().saveActions) {
                if (index.implementsType(m.getDefiningClass(), saveAction)) found.addAll(addCalls(m, nativePtr));
            }
            return uniqueJni(found);
        });
        index.resolveJni("turl_jni_remove", () -> {
            String dialogCoord = index.require("site_search_dialog_build").owner();
            Member nativePtr = index.require("turl_service_native_ptr");
            List<JniTarget> found = new ArrayList<>();
            for (ClassDef cls : index.search().urlOwners) {
                if (index.fields(cls.getType()).stream().noneMatch(f -> !staticField(f) && dialogCoord.equals(f.getType()))) continue;
                for (Method m : cls.getMethods()) {
                    if (m.getImplementation() == null) continue;
                    found.addAll(findJniCalls(m, nativePtr, "LJ/N;", "ZJO",
                            new String[]{"Z", "I", "J", "Ljava/lang/Object;"}, 0, 1));
                }
            }
            return uniqueJni(found);
        });
        index.resolve("site_search_dialog_add_save", () -> {
            String saveAction = index.require("site_search_dialog_init").parameters().get(1);
            Member nativePtr = index.require("turl_service_native_ptr");
            return unique(index.search().saveActions, m -> index.implementsType(m.getDefiningClass(), saveAction)
                    && !addCalls(m, nativePtr).isEmpty());
        });
        index.resolveField("site_search_dialog_title_key", () -> {
            Method build = index.implementation(index.require("site_search_dialog_build"));
            var code = instructions(build);
            List<FieldReference> found = new ArrayList<>();
            for (int i = 0; i < code.size(); i++) {
                if (!(code.get(i) instanceof ReferenceInstruction ref)
                        || !(ref.getReference() instanceof MethodReference call)
                        || !CONTEXT.equals(call.getDefiningClass())
                        || !"getString".equals(call.getName())
                        || !signature(call, STRING, "I")) continue;
                int end = Math.min(code.size(), i + 6);
                for (int j = i + 1; j < end; j++) {
                    Instruction next = code.get(j);
                    if (next.getOpcode() == Opcode.SGET_OBJECT
                            && next instanceof ReferenceInstruction fref
                            && fref.getReference() instanceof FieldReference field) {
                        found.add(field);
                        break;
                    }
                }
                break;
            }
            return uniqueField(found, f -> true);
        });
        index.resolve("site_search_settings_create", () -> index.anchor("custom_search_engine_item_list"));
        index.resolveField("site_search_settings_site_section", () -> {
            String dialogCoord = index.require("site_search_dialog_build").owner();
            return uniqueField(index.fields(SITE_SEARCH_SETTINGS), f -> {
                if (staticField(f) || !index.classes.containsKey(f.getType())) return false;
                boolean hasCoord = false;
                boolean hasMediatorWithRunnable = false;
                for (var sf : index.fields(f.getType())) {
                    if (staticField(sf)) continue;
                    if (dialogCoord.equals(sf.getType())) hasCoord = true;
                    if (index.classes.containsKey(sf.getType()) && hasRunnableField(sf.getType())) {
                        hasMediatorWithRunnable = true;
                    }
                }
                return hasCoord && hasMediatorWithRunnable;
            });
        });
        index.resolveField("site_search_section_mediator", () -> {
            String sectionType = index.require("site_search_settings_site_section").result();
            return uniqueField(index.fields(sectionType), f ->
                    !staticField(f) && index.classes.containsKey(f.getType()) && hasRunnableField(f.getType()));
        });
        index.resolveField("site_search_add_runnable", () -> {
            String mediatorType = index.require("site_search_section_mediator").result();
            return uniqueField(index.fields(mediatorType), f -> !staticField(f) && RUNNABLE.equals(f.getType()));
        });
        index.resolve("preference_icon", () ->
                unique(index.methods(PREF), m -> instance(m) && signature(m, "V", "Landroid/graphics/drawable/Drawable;")));
        index.resolveField("preference_click_listener", () -> {
            Method performClick = unique(index.methods(PREF), m -> instance(m) && signature(m, "V")
                    && references(m).stream().anyMatch(r -> CONTEXT.equals(r.getDefiningClass())
                            && "startActivity".equals(r.getName())
                            && signature(r, "V", "Landroid/content/Intent;")));
            return uniqueField(fieldReferences(performClick, "iget-object"), f ->
                    PREF.equals(f.getDefiningClass())
                            && index.classes.containsKey(f.getType())
                            && index.methods(f.getType()).stream()
                                    .filter(lm -> instance(lm) && signature(lm, "Z", PREF)).count() == 1);
        });
        index.resolve("preference_bind", () ->
                unique(index.methods(CHROME_BASE_PREF), m -> {
                    if (!instance(m) || !"V".equals(m.getReturnType()) || m.getParameterTypes().size() != 1)
                        return false;
                    String vh = m.getParameterTypes().get(0).toString();
                    if (!index.classes.containsKey(vh)) return false;
                    boolean hasSparseArray = index.fields(vh).stream()
                            .anyMatch(f -> !staticField(f) && "Landroid/util/SparseArray;".equals(f.getType()));
                    if (!hasSparseArray) return false;
                    String superVh = index.definition(vh).getSuperclass();
                    return superVh != null && index.classes.containsKey(superVh)
                            && index.fields(superVh).stream()
                                    .anyMatch(f -> !staticField(f) && "Landroid/view/View;".equals(f.getType()));
                }));
        index.resolveField("view_holder_item_view", () -> {
            String vh = index.require("preference_bind").parameters().get(0);
            String superVh = index.definition(vh).getSuperclass();
            return uniqueField(index.fields(superVh),
                    f -> !staticField(f) && "Landroid/view/View;".equals(f.getType()));
        });
    }

    private boolean hasRunnableField(String classType) {
        for (var f : index.fields(classType)) {
            if (!staticField(f) && RUNNABLE.equals(f.getType())) return true;
        }
        return false;
    }

    private void discoverOmniboxSession() {
        index.resolve("omnibox_coord_enter", () -> {
            Method m = index.anchor("AutocompleteMediator.loadTypedOmniboxText");
            if (!signature(m, "V", "I", "J")) throw new IllegalStateException("Unexpected loadTypedOmniboxText signature");
            return m;
        });
        index.resolveField("omnibox_coord_mediator", () -> {
            String coord = index.require("omnibox_coord_enter").owner();
            String med = index.require("omnibox_show").owner();
            return uniqueField(index.fields(coord), f -> !staticField(f) && med.equals(f.getType()));
        });
        index.resolveField("omnibox_med_input", () -> {
            String med = index.require("omnibox_show").owner();
            String input = index.require("omnibox_show").parameters().get(0);
            return uniqueField(index.fields(med), f -> !staticField(f) && input.equals(f.getType()));
        });
        index.resolveField("omnibox_med_controller", () -> {
            String med = index.require("omnibox_show").owner();
            return uniqueField(index.fields(med), f -> !staticField(f) && AUTOCOMPLETE_CONTROLLER.equals(f.getType()));
        });
        index.resolveField("omnibox_med_context", () -> {
            String med = index.require("omnibox_show").owner();
            return uniqueField(index.fields(med), f -> !staticField(f) && CONTEXT.equals(f.getType()));
        });
        index.resolveField("omnibox_med_text_provider", () -> {
            Method enter = index.implementation(index.require("omnibox_coord_enter"));
            String med = index.require("omnibox_show").owner();
            return uniqueField(fieldReferences(enter, "iget-object"), f -> med.equals(f.getDefiningClass())
                    && index.classes.containsKey(f.getType())
                    && index.methods(f.getType()).stream().anyMatch(m -> instance(m) && signature(m, STRING)
                    && enterCalls(enter, f.getType(), m.getName())));
        });
        index.resolve("omnibox_text_get", () -> {
            String textProvider = index.require("omnibox_med_text_provider").result();
            Method enter = index.implementation(index.require("omnibox_coord_enter"));
            return index.referenced(enter, ref -> textProvider.equals(ref.getDefiningClass()) && signature(ref, STRING));
        });
        index.resolve("omnibox_med_begin", () -> {
            String med = index.require("omnibox_show").owner();
            Member inputField = index.require("omnibox_med_input");
            String inputType = inputField.result();
            return unique(index.methods(med), m -> instance(m) && signature(m, "V", inputType)
                    && fieldReferences(m, "iput-object").stream().anyMatch(f -> fieldMatches(f, inputField)));
        });
        index.resolve("omnibox_input_get_site", () -> {
            String inputType = index.require("omnibox_med_input").result();
            return unique(index.methods(inputType), m -> instance(m) && m.getParameterTypes().isEmpty()
                    && isSiteSearchData(m.getReturnType()));
        });
        index.resolve("omnibox_input_set_site", () -> {
            String inputType = index.require("omnibox_med_input").result();
            String siteType = index.require("omnibox_input_get_site").result();
            return unique(index.methods(inputType), m -> instance(m) && signature(m, "V", siteType));
        });
        index.resolve("omnibox_med_set_site", () -> {
            String med = index.require("omnibox_show").owner();
            String siteType = index.require("omnibox_input_get_site").result();
            return unique(index.methods(med), m -> instance(m) && signature(m, "V", siteType));
        });
        index.resolve("omnibox_med_strip_keyword", () -> {
            String med = index.require("omnibox_show").owner();
            Member getSite = index.require("omnibox_input_get_site");
            return unique(index.methods(med), m -> instance(m)
                    && signature(m, STRING, STRING)
                    && references(m).stream().anyMatch(r -> getSite.owner().equals(r.getDefiningClass())
                            && getSite.name().equals(r.getName())
                            && signature(r, getSite.result()))
                    && references(m).stream().anyMatch(r -> STRING.equals(r.getDefiningClass())
                            && "startsWith".equals(r.getName())
                            && signature(r, "Z", STRING)));
        });
        index.resolve("omnibox_site_ctor", () -> {
            String siteType = index.require("omnibox_input_get_site").result();
            return unique(index.methods(siteType), m -> instance(m) && "<init>".equals(m.getName())
                    && m.getParameterTypes().size() == 5);
        });
        index.resolve("turl_service_full_name", () -> {
            Method preview = findSiteSearchPreviewMethod();
            return index.referenced(preview, ref -> TURL_SERVICE.equals(ref.getDefiningClass()) && signature(ref, STRING, STRING));
        });
        index.resolveField("omnibox_med_provider", () -> {
            Method preview = findSiteSearchPreviewMethod();
            String med = index.require("omnibox_show").owner();
            return uniqueField(fieldReferences(preview, "iget-object"), f -> med.equals(f.getDefiningClass())
                    && index.classes.containsKey(f.getType())
                    && index.fields(f.getType()).stream().anyMatch(pf -> !staticField(pf) && PROFILE.equals(pf.getType())));
        });
        index.resolveField("omnibox_provider_profile", () -> {
            String provider = index.require("omnibox_med_provider").result();
            return uniqueField(index.fields(provider), f -> !staticField(f) && PROFILE.equals(f.getType()));
        });
        index.resolveField("omnibox_provider_contents", () -> {
            String provider = index.require("omnibox_med_provider").result();
            return uniqueField(index.fields(provider), f -> !staticField(f) && CONTENTS.equals(f.getType()));
        });
        index.resolveField("omnibox_match_keyword", () -> {
            Method preview = findSiteSearchPreviewMethod();
            return uniqueField(fieldReferences(preview, "iget-object"),
                    f -> MATCH.equals(f.getDefiningClass()) && STRING.equals(f.getType()));
        });
        index.resolveField("omnibox_match_url", () -> {
            Method enter = index.implementation(index.require("omnibox_coord_enter"));
            return uniqueField(fieldReferences(enter, "iget-object"),
                    f -> MATCH.equals(f.getDefiningClass()) && GURL.equals(f.getType()));
        });
        index.resolve("omnibox_controller_start", () -> {
            String inputType = index.require("omnibox_med_input").result();
            return unique(index.methods(AUTOCOMPLETE_CONTROLLER),
                    m -> instance(m) && signature(m, "V", CONTENTS, inputType, "I", "Z"));
        });
        discoverSiteSearchFieldMap();
        try {
            index.siteSearchCtorOrder = resolveSiteSearchCtorOrder();
        } catch (RuntimeException unavailable) {
            index.siteSearchCtorOrder = "";
        }
        index.resolveField("omnibox_controller_native_ptr", () ->
                uniqueField(index.fields(AUTOCOMPLETE_CONTROLLER), f -> !staticField(f) && "J".equals(f.getType())));
        index.resolve("omnibox_controller_sync_jni", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            return index.referenced(start, ref -> "LJ/N;".equals(ref.getDefiningClass())
                    && "VIIIJOOOOZZZZ".equals(ref.getName()));
        });
        index.resolve("omnibox_input_user_text", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            String inputType = index.require("omnibox_med_input").result();
            String getSite = index.require("omnibox_input_get_site").name();
            String siteType = index.require("omnibox_input_get_site").result();
            // In AutocompleteController.c, the text field is an ObservableSupplier<String> (e.g., j0),
            // and AutocompleteInput exposes a unique ()->String called by Q() next to getSiteSearchData().
            Member keywordField = index.require("omnibox_site_keyword");
            // Find the String supplier field read in AutocompleteController.start right before siteType.keyword!
            var code = instructions(start);
            for (int i = 0; i < code.size(); i++) {
                if (code.get(i) instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof MethodReference call
                        && inputType.equals(call.getDefiningClass())
                        && getSite.equals(call.getName())
                        && signature(call, siteType)) {
                    // Find the unique ()->String on inputType that returns the same supplier field's value.
                    break;
                }
            }
            Set<String> supplierFields = new HashSet<>();
            for (FieldReference f : fieldReferences(start, "iget-object")) {
                if (inputType.equals(f.getDefiningClass())) supplierFields.add(f.getName());
            }
            // Match the unique ()->String method on inputType reading one of those supplier fields,
            // excluding g() which prefers k0 (displayText). j() reads only the supplier field!
            List<Method> getters = new ArrayList<>();
            for (Method m : index.methods(inputType)) {
                if (!instance(m) || !signature(m, STRING) || m.getImplementation() == null) continue;
                var reads = fieldReferences(m, "iget-object");
                if (reads.size() == 2 && supplierFields.contains(reads.get(0).getName())
                        && !reads.get(0).getType().equals(STRING) && reads.get(1).getType().equals("Ljava/lang/Object;")) {
                    getters.add(m);
                }
            }
            return unique(getters, m -> true);
        });
        index.resolve("omnibox_input_page_class", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            String inputType = index.require("omnibox_med_input").result();
            Method enter = index.implementation(index.require("omnibox_coord_enter"));
            Set<String> enterCalls = new HashSet<>();
            for (MethodReference r : references(enter)) {
                if (inputType.equals(r.getDefiningClass()) && signature(r, "I")) enterCalls.add(r.getName());
            }
            return index.referenced(start, ref -> inputType.equals(ref.getDefiningClass())
                    && signature(ref, "I") && enterCalls.contains(ref.getName()));
        });
        index.resolveField("omnibox_input_current_url", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            String inputType = index.require("omnibox_med_input").result();
            return uniqueField(fieldReferences(start, "iget-object"),
                    f -> inputType.equals(f.getDefiningClass()) && GURL.equals(f.getType()));
        });
        index.resolve("omnibox_input_session_mode", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            String inputType = index.require("omnibox_med_input").result();
            String pageClass = index.require("omnibox_input_page_class").name();
            return index.referenced(start, ref -> inputType.equals(ref.getDefiningClass())
                    && signature(ref, "I") && !ref.getName().equals(pageClass));
        });
        index.resolve("omnibox_session_mode_fn", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            return index.referenced(start, ref -> !"LJ/N;".equals(ref.getDefiningClass()) && signature(ref, "I", "I", "Z"));
        });
        index.resolveField("omnibox_input_zero_suggest", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            String inputType = index.require("omnibox_med_input").result();
            Member modeFn = index.require("omnibox_session_mode_fn");
            var code = instructions(start);
            List<FieldReference> found = new ArrayList<>();
            for (int i = 0; i < code.size(); i++) {
                if (!(code.get(i) instanceof ReferenceInstruction ref)
                        || !(ref.getReference() instanceof MethodReference call)
                        || !modeFn.owner().equals(call.getDefiningClass())
                        || !modeFn.name().equals(call.getName())) continue;
                int[] args = callArgs(code.get(i));
                if (args.length != 2) continue;
                for (int j = i - 1; j >= Math.max(0, i - 8); j--) {
                    Instruction prev = code.get(j);
                    if (prev.getOpcode() == Opcode.IGET_BOOLEAN
                            && prev instanceof OneRegisterInstruction one && one.getRegisterA() == args[1]
                            && prev instanceof ReferenceInstruction fref
                            && fref.getReference() instanceof FieldReference f
                            && inputType.equals(f.getDefiningClass())) {
                        found.add(f);
                        break;
                    }
                }
            }
            return uniqueField(found, f -> true);
        });
    }

    private void discoverSiteSearchFieldMap() {
        index.resolveField("omnibox_site_keyword", () -> {
            Method start = index.implementation(index.require("omnibox_controller_start"));
            String siteType = index.require("omnibox_input_get_site").result();
            return uniqueField(fieldReferences(start, "iget-object"),
                    f -> siteType.equals(f.getDefiningClass()) && STRING.equals(f.getType()));
        });
        index.resolveField("omnibox_site_full_name", () -> {
            String siteType = index.require("omnibox_input_get_site").result();
            Member keyword = index.require("omnibox_site_keyword");
            return uniqueField(index.fields(siteType), f -> !staticField(f) && STRING.equals(f.getType())
                    && !f.getName().equals(keyword.name()));
        });
        index.resolveField("omnibox_site_starter_id", () -> {
            String siteType = index.require("omnibox_input_get_site").result();
            return uniqueField(index.fields(siteType), f -> !staticField(f) && "I".equals(f.getType()));
        });
        index.resolveField("omnibox_site_entered_space", () -> {
            String siteType = index.require("omnibox_input_get_site").result();
            Method hash = index.named(siteType, "hashCode", "I");
            return uniqueField(fieldReferences(hash, "iget-boolean"), f -> siteType.equals(f.getDefiningClass()));
        });
        index.resolveField("omnibox_site_preview", () -> {
            String siteType = index.require("omnibox_input_get_site").result();
            Member entered = index.require("omnibox_site_entered_space");
            return uniqueField(index.fields(siteType), f -> !staticField(f) && "Z".equals(f.getType())
                    && !f.getName().equals(entered.name()));
        });
    }

    private void discoverSearchEngineService() {
        index.resolve("omnibox_dse_service_get", () ->
                unique(index.methods(SEARCH_ENGINE_SERVICE), m -> !instance(m) && signature(m, SEARCH_ENGINE_SERVICE, PROFILE)));
        index.resolve("omnibox_dse_icon", () ->
                unique(index.methods(SEARCH_ENGINE_SERVICE), m -> instance(m) && signature(m, "V", TURL, CALLBACK)));
    }

    private void discoverStatusBar() {
        index.resolve("status_fusebox_enabled", () -> unique(index.search().fusebox, m -> true));
        index.resolve("status_med_update", () -> {
            String med = findStatusMediatorType();
            return unique(index.methods(med), m -> instance(m) && signature(m, "V", "I"));
        });
        index.resolve("status_med_set_click", () -> {
            String med = findStatusMediatorType();
            return unique(index.methods(med), m -> instance(m) && signature(m, "V", ON_CLICK));
        });
        index.resolve("status_med_search_icon", () -> {
            String med = findStatusMediatorType();
            Member update = index.require("status_med_update");
            Member setClick = index.require("status_med_set_click");
            Set<String> calledByUpdate = new HashSet<>();
            for (MethodReference ref : references(index.implementation(update))) {
                if (med.equals(ref.getDefiningClass()) && signature(ref, "V")) calledByUpdate.add(ref.getName());
            }
            return unique(index.methods(med), m -> instance(m) && signature(m, "V")
                    && calledByUpdate.contains(m.getName())
                    && references(m).stream().anyMatch(ref -> med.equals(ref.getDefiningClass())
                            && setClick.name().equals(ref.getName()) && signature(ref, "V", ON_CLICK)));
        });
        index.resolve("status_med_visibility", () -> {
            String med = findStatusMediatorType();
            Set<String> fromUpdate = new HashSet<>();
            for (MethodReference ref : references(index.implementation(index.require("status_med_update")))) {
                if (med.equals(ref.getDefiningClass()) && signature(ref, "V")) fromUpdate.add(ref.getName());
            }
            Set<String> fromSearch = new HashSet<>();
            for (MethodReference ref : references(index.implementation(index.require("status_med_search_icon")))) {
                if (med.equals(ref.getDefiningClass()) && signature(ref, "V")) fromSearch.add(ref.getName());
            }
            fromUpdate.retainAll(fromSearch);
            return unique(index.methods(med), m -> instance(m) && signature(m, "V") && fromUpdate.contains(m.getName()));
        });
        index.resolveField("status_med_model", () -> {
            String med = findStatusMediatorType();
            return uniqueField(index.fields(med), f -> !staticField(f) && PROPERTY.equals(f.getType()));
        });
        index.resolveField("status_med_context", () -> {
            String med = findStatusMediatorType();
            return uniqueField(index.fields(med), f -> !staticField(f) && CONTEXT.equals(f.getType()));
        });
        index.resolveField("status_med_url_focus", () -> {
            String med = findStatusMediatorType();
            Method searchIcon = index.implementation(index.require("status_med_search_icon"));
            Method guard = index.referenced(searchIcon, ref -> med.equals(ref.getDefiningClass()) && signature(ref, "Z"));
            return uniqueField(fieldReferences(guard, "iget-boolean"), f -> med.equals(f.getDefiningClass()));
        });
        index.resolveField("status_med_default_icon", () -> {
            String med = findStatusMediatorType();
            Method setter = findSetDefaultIconMethod(med);
            String iconType = setter.getParameterTypes().get(0).toString();
            return uniqueField(fieldReferences(setter, "iput-object"),
                    f -> med.equals(f.getDefiningClass()) && iconType.equals(f.getType()));
        });
        index.resolveField("status_med_site_icon", () -> {
            String med = findStatusMediatorType();
            Member defaultField = index.require("status_med_default_icon");
            String iconType = defaultField.result();
            return uniqueField(index.fields(med),
                    f -> !staticField(f) && iconType.equals(f.getType()) && !f.getName().equals(defaultField.name()));
        });
        index.resolveField("status_med_fusebox_click", () -> {
            String med = findStatusMediatorType();
            Set<String> searchActivityWritten = new HashSet<>();
            for (Method m : index.methods(SEARCH_ACTIVITY)) {
                for (FieldReference f : fieldReferences(m, "iput-object")) {
                    if (med.equals(f.getDefiningClass()) && ON_CLICK.equals(f.getType())) {
                        searchActivityWritten.add(f.getName());
                    }
                }
            }
            if (searchActivityWritten.size() != 1)
                throw new IllegalStateException("Expected one SearchActivity-assigned click listener field, found "
                        + searchActivityWritten.size());
            return uniqueField(index.fields(med), f -> !staticField(f) && ON_CLICK.equals(f.getType())
                    && !searchActivityWritten.contains(f.getName()));
        });
        index.resolveField("status_view_icon_image", () ->
                uniqueField(index.fields(STATUS_VIEW),
                        f -> !staticField(f) && "Landroid/widget/ImageView;".equals(f.getType())));
        index.resolve("status_icon_drawable_ctor", () -> {
            String iconType = index.require("status_med_default_icon").result();
            return unique(index.methods(iconType), m -> instance(m) && "<init>".equals(m.getName())
                    && signature(m, "V", DRAWABLE));
        });
        index.resolve("status_icon_bitmap_ctor", () -> {
            String iconType = index.require("status_med_default_icon").result();
            return unique(index.methods(iconType), m -> instance(m) && "<init>".equals(m.getName())
                    && signature(m, "V", BITMAP));
        });
        index.resolveField("status_icon_bitmap_field", () -> {
            String iconType = index.require("status_med_default_icon").result();
            return uniqueField(index.fields(iconType), f -> !staticField(f) && BITMAP.equals(f.getType()));
        });
        index.resolveField("status_icon_drawable_field", () -> {
            String iconType = index.require("status_med_default_icon").result();
            return uniqueField(index.fields(iconType), f -> !staticField(f) && DRAWABLE.equals(f.getType()));
        });
        index.resolveField("status_icon_res_field", () -> {
            String iconType = index.require("status_med_default_icon").result();
            return uniqueField(index.fields(iconType), f -> !staticField(f) && "Ljava/lang/Integer;".equals(f.getType()));
        });
        index.resolveField("status_icon_tint_field", () -> {
            String iconType = index.require("status_med_default_icon").result();
            return uniqueField(index.fields(iconType), f -> !staticField(f) && "I".equals(f.getType()));
        });
        index.resolveField("status_med_session", () -> {
            String med = findStatusMediatorType();
            String inputType = index.require("omnibox_med_input").result();
            return uniqueField(index.fields(med), f -> !staticField(f)
                    && index.classes.containsKey(f.getType())
                    && index.fields(f.getType()).stream().anyMatch(sf -> !staticField(sf) && inputType.equals(sf.getType())));
        });
        index.resolveField("status_session_input", () -> {
            String sessionType = index.require("status_med_session").result();
            String inputType = index.require("omnibox_med_input").result();
            return uniqueField(index.fields(sessionType), f -> !staticField(f) && inputType.equals(f.getType()));
        });
        index.resolveField("status_prop_click_key", () -> {
            String objKeyType = index.require("menu_set").parameters().get(0);
            Method setClick = index.implementation(index.require("status_med_set_click"));
            return uniqueField(fieldReferences(setClick, "sget-object"), f -> objKeyType.equals(f.getType()));
        });
        index.resolveField("status_prop_icon_key", () -> {
            String objKeyType = index.require("menu_set").parameters().get(0);
            Method searchIcon = index.implementation(index.require("status_med_search_icon"));
            return uniqueField(fieldReferences(searchIcon, "sget-object"), f -> objKeyType.equals(f.getType()));
        });
        index.resolve("status_model_get", () -> {
            String objKeyType = index.require("menu_set").parameters().get(0);
            return unique(index.methods(PROPERTY), m -> instance(m)
                    && "Ljava/lang/Object;".equals(m.getReturnType())
                    && m.getParameterTypes().size() == 1
                    && index.implementsType(objKeyType, m.getParameterTypes().get(0).toString()));
        });
        index.resolve("status_binder_bind", () -> {
            Member clickKey = index.require("status_prop_click_key");
            Set<String> binders = index.search().binders;
            if (binders.size() != 1)
                throw new IllegalStateException("Expected one StatusViewBinder class, found " + binders.size());
            return unique(index.methods(binders.iterator().next()), m -> instance(m)
                    && signature(m, "V", "Ljava/lang/Object;", "Ljava/lang/Object;", "Ljava/lang/Object;")
                    && fieldReferences(m, "sget-object").stream().anyMatch(f -> fieldMatches(f, clickKey)));
        });
    }

    private String findStatusMediatorType() {
        List<String> found = index.search().statusMediators;
        if (found.size() != 1)
            throw new IllegalStateException("Expected one StatusMediator class, found " + found.size());
        return found.get(0);
    }

    private Method findSetDefaultIconMethod(String med) {
        return unique(index.methods(med), m -> {
            if (!instance(m) || !"V".equals(m.getReturnType()) || m.getParameterTypes().size() != 1) return false;
            String param = m.getParameterTypes().get(0).toString();
            if (!index.classes.containsKey(param)) return false;
            boolean hasBitmap = false;
            boolean hasDrawable = false;
            for (FieldReference f : index.fields(param)) {
                if (staticField(f)) continue;
                if (BITMAP.equals(f.getType())) hasBitmap = true;
                if (DRAWABLE.equals(f.getType())) hasDrawable = true;
            }
            return hasBitmap && hasDrawable;
        });
    }

    private Method findSiteSearchPreviewMethod() {
        String med = index.require("omnibox_show").owner();
        String siteCtorOwner = index.require("omnibox_site_ctor").owner();
        return unique(index.methods(med), m -> instance(m) && signature(m, "Z", MATCH)
                && references(m).stream().anyMatch(r -> siteCtorOwner.equals(r.getDefiningClass()) && "<init>".equals(r.getName())));
    }

    private boolean isSiteSearchData(String type) {
        if (!type.startsWith("L") || !index.classes.containsKey(type)) return false;
        int strings = 0, ints = 0, bools = 0, total = 0;
        for (FieldReference f : index.fields(type)) {
            if (staticField(f)) continue;
            total++;
            switch (f.getType()) {
                case STRING -> strings++;
                case "I" -> ints++;
                case "Z" -> bools++;
                default -> { return false; }
            }
        }
        return total == 5 && strings == 2 && ints == 1 && bools == 2;
    }

    private static boolean enterCalls(Method enter, String owner, String name) {
        for (MethodReference r : references(enter)) {
            if (owner.equals(r.getDefiningClass()) && name.equals(r.getName()) && signature(r, STRING)) return true;
        }
        return false;
    }

    private static JniTarget findJniWithNativePtr(Method method, Member nativePtr, String owner, String name,
            int switchArg, int ptrArg) {
        return uniqueJni(findJniCalls(method, nativePtr, owner, name, null, switchArg, ptrArg));
    }

    private static List<JniTarget> findJniCalls(Method method, Member nativePtr, String owner, String name,
            String[] sig, int switchArg, int ptrArg) {
        var code = instructions(method);
        List<JniTarget> found = new ArrayList<>();
        for (int i = 0; i < code.size(); i++) {
            if (!(code.get(i) instanceof ReferenceInstruction ref)
                    || !(ref.getReference() instanceof MethodReference call)
                    || !owner.equals(call.getDefiningClass())
                    || !name.equals(call.getName())) continue;
            if (sig != null && !signature(call, sig[0], Arrays.copyOfRange(sig, 1, sig.length))) continue;
            int[] args = callArgs(code.get(i));
            if (args.length <= Math.max(switchArg, ptrArg)) continue;
            if (!readsField(code, i, args[ptrArg], nativePtr)) continue;
            Integer sw = constInt(code, i, args[switchArg]);
            if (sw != null) found.add(new JniTarget(Member.of(call, true), sw));
        }
        return found;
    }

    private static JniTarget uniqueJni(List<JniTarget> found) {
        Map<String, JniTarget> unique = new LinkedHashMap<>();
        for (JniTarget t : found) unique.put(t.encode(), t);
        if (unique.size() != 1) throw new IllegalStateException("Expected one JNI target, found " + unique.size());
        return unique.values().iterator().next();
    }

    private static List<Instruction> instructions(Method method) {
        List<Instruction> list = new ArrayList<>();
        if (method.getImplementation() != null) method.getImplementation().getInstructions().forEach(list::add);
        return list;
    }

    private static int[] callArgs(Instruction instruction) {
        if (instruction instanceof FiveRegisterInstruction five) {
            return Arrays.copyOf(new int[]{five.getRegisterC(), five.getRegisterD(),
                    five.getRegisterE(), five.getRegisterF(), five.getRegisterG()}, five.getRegisterCount());
        }
        if (instruction instanceof RegisterRangeInstruction range) {
            int[] args = new int[range.getRegisterCount()];
            for (int i = 0; i < args.length; i++) args[i] = range.getStartRegister() + i;
            return args;
        }
        return new int[0];
    }

    private static Integer constInt(List<Instruction> code, int before, int reg) {
        for (int i = before - 1; i >= Math.max(0, before - 24); i--) {
            Instruction insn = code.get(i);
            if (insn instanceof OneRegisterInstruction one && one.getRegisterA() == reg) {
                if (insn instanceof NarrowLiteralInstruction lit && insn.getOpcode().name.startsWith("const")) {
                    return lit.getNarrowLiteral();
                }
                if (insn.getOpcode() == Opcode.MOVE || insn.getOpcode() == Opcode.MOVE_FROM16) {
                    reg = ((TwoRegisterInstruction) insn).getRegisterB();
                    continue;
                }
                return null;
            }
        }
        return null;
    }

    private static boolean readsField(List<Instruction> code, int before, int reg, Member field) {
        for (int i = before - 1; i >= Math.max(0, before - 16); i--) {
            Instruction insn = code.get(i);
            if (insn instanceof OneRegisterInstruction one && one.getRegisterA() == reg) {
                if (insn.getOpcode() == Opcode.IGET_WIDE && insn instanceof ReferenceInstruction ref
                        && ref.getReference() instanceof FieldReference f) {
                    return fieldMatches(f, field);
                }
                if (insn.getOpcode().name.startsWith("move-wide") && insn instanceof TwoRegisterInstruction two) {
                    reg = two.getRegisterB();
                    continue;
                }
                return false;
            }
        }
        return false;
    }

    private static boolean isNewArrayList(List<Instruction> code, int before, int reg) {
        for (int i = before - 1; i >= Math.max(0, before - 16); i--) {
            Instruction insn = code.get(i);
            if (insn instanceof OneRegisterInstruction one && one.getRegisterA() == reg) {
                if (insn.getOpcode() == Opcode.NEW_INSTANCE && insn instanceof ReferenceInstruction ref) {
                    return ARRAY_LIST.equals(ref.getReference().toString());
                }
                if (insn.getOpcode().name.startsWith("move-object") && insn instanceof TwoRegisterInstruction two) {
                    reg = two.getRegisterB();
                    continue;
                }
                return false;
            }
        }
        return false;
    }

    private String resolveSiteSearchCtorOrder() {
        Method ctor = index.implementation(index.require("omnibox_site_ctor"));
        String[] roleKeys = {
                "omnibox_site_keyword", "omnibox_site_full_name",
                "omnibox_site_starter_id", "omnibox_site_entered_space",
                "omnibox_site_preview"
        };
        int[] order = new int[5];
        Arrays.fill(order, -1);
        for (int p = 0; p < 5; p++) {
            FieldReference target = parameterStore(ctor, p);
            boolean matched = false;
            for (int r = 0; r < roleKeys.length; r++) {
                if (fieldMatches(target, index.require(roleKeys[r]))) {
                    if (order[r] != -1) throw new IllegalStateException("Duplicate SiteSearchData ctor role");
                    order[r] = p;
                    matched = true;
                    break;
                }
            }
            if (!matched) throw new IllegalStateException("Unmapped SiteSearchData ctor param " + p);
        }
        for (int pos : order) if (pos < 0) throw new IllegalStateException("Incomplete SiteSearchData ctor map");
        return order[0] + "," + order[1] + "," + order[2] + "," + order[3] + "," + order[4];
    }
}
