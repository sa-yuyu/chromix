package io.github.chromix.host;

import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Field;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.StringReference;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Offline DEX discovery. No host class loading, JNI invocation, or version/name guesses. */
public final class ChromeDexIndex {
    public static final int SCHEMA = 80;
    static final String TABBED = "Lorg/chromium/chrome/browser/ChromeTabbedActivity;";
    static final String TAB = "Lorg/chromium/chrome/browser/tab/Tab;";
    static final String MODEL = "Lorg/chromium/chrome/browser/tabmodel/TabModel;";
    static final String CONTENTS = "Lorg/chromium/content_public/browser/WebContents;";
    static final String FRAME = "Lorg/chromium/content/browser/framehost/RenderFrameHostImpl;";
    static final String EMPTY = "Lorg/chromium/chrome/browser/settings/search/EmptyFragment;";
    static final String PAGE_INFO = "Lorg/chromium/components/page_info/PageInfoController;";
    static final String PAGE_INFO_ROW = "Lorg/chromium/components/page_info/PageInfoRowView;";
    static final String PROFILE = "Lorg/chromium/chrome/browser/profiles/Profile;";
    static final String PROFILE_MANAGER = "Lorg/chromium/chrome/browser/profiles/ProfileManager;";
    static final String BROWSER_CONTEXT = "Lorg/chromium/content_public/browser/BrowserContextHandle;";
    static final String PREF_SERVICE = "Lorg/chromium/components/prefs/PrefService;";
    static final String DO_NOT_TRACK_SETTINGS = "Lorg/chromium/chrome/browser/privacy/settings/DoNotTrackSettings;";
    public static final String[] KEYS = {"resume_created_contents", "replace_warmup_entry", "contents_warm_renderer", "activity_tab", "activity_from_contents", "tab_selector", "selector_model",
            "address_regular_ntp", "address_toolbar_provider", "address_model_private", "address_model_url",
            "address_is_ntp", "address_optional", "address_button_spec", "address_identity_disc",
            "address_center", "address_url_view", "address_location_provider", "address_classification",
            "address_regular_context", "address_status_provider", "address_show_engine",
            "address_top_preference", "address_transition", "address_ntp_inline",
            "address_toolbar_manager", "address_controller", "address_reposition", "address_refresh_visuals",
            "address_top_inset", "address_controller_toolbar",
            "address_status_coordinator", "address_status_mediator",
            "address_suggestions_measure", "address_suggestions_touch", "address_suggestions_list",
            "address_suggestions_manager", "address_suggestions_reverse",
            "address_suggestions_divider", "address_suggestions_divider_height",
            "address_menu_show", "tabs_button_init", "tabs_animation_rects", "tabs_toolbar_swipe", "tabs_show_layout", "tabs_layout_manager",
            "tabs_pending", "tabs_reauth", "tabs_lock_enabled", "tabs_select", "tabs_group",
            "tabs_color_order", "tabs_color_item", "tabs_merge", "tabs_ungrouper", "tabs_ungroup", "tabs_remover",
            "tabs_close", "tabs_single", "tabs_multiple", "tabs_build", "tabs_close_group", "tabs_hide_groups",
            "startup_ntp", "startup_selector", "startup_private",
            "startup_orchestrator", "startup_load_state", "startup_last_url",
            "homepage_manager", "homepage_url",
            "ntp_urls_available", "ntp_suggestion_source", "ntp_under_limit",
            "ntp_reorder", "ntp_touch", "ntp_draggable", "ntp_view_suggestion",
            "plus_toolbar", "plus_address_bar", "plus_group_dialog", "plus_group_strip", "plus_ntp_url",
            "startup_store", "startup_pending", "startup_url", "startup_privacy", "startup_merge",
            "tab_creator", "create_tab", "frame_id", "frame_url", "settings_title", "settings_title_factory", "settings_title_inline",
            "settings_view", "settings_created", "settings_save", "settings_main", "settings_navigation",
            "settings_open", "settings_close", "fragment_activity", "nav_url", "nav_renderer", "url_spec",
            "url_valid", "download_tab", "observer_list", "observer_contents", "observer_proxy", "main_frame",
            "frame_lifecycle", "frame_evaluate", "install_intercept", "install_result", "fragment_context",
            "port_pair", "port_post", "port_begin", "port_send", "port_close", "port_receive",
            "port_pack", "port_text", "port_unpack", "port_frames", "port_root",
            "settings_screen", "lifecycle_fragment", "settings_back_activity",
            "settings_back_host", "preference_find", "preference_add", "preference_key", "preference_summary",
            "preference_title", "preference_order_value", "preference_order", "preference_children",
            "preference_extras", "preference_fragment", "menu_build", "menu_group", "menu_context", "menu_items",
            "menu_list_add_observer", "menu_list_remove_observer",
            "menu_template", "menu_builder", "menu_model", "menu_handler", "menu_model_values", "menu_row_model",
            "menu_set", "menu_click", "nav_primary", "nav_same_document", "nav_transition", "nav_gesture",
            "nav_contents", "nav_error", "nav_committed", "nav_page", "lifecycle_resume", "lifecycle_pause",
            "lifecycle_destroy", "menu_key_id", "menu_key_title", "menu_key_description", "menu_key_icon",
            "download_home", "download_in_chrome", "page_info_in_menu", "page_info_secure_icon", "page_info_update", "page_info_view", "page_info_row", "page_info_contents",
            "page_info_dismiss", "page_info_launch", "page_info_subpage_removed",
            "page_info_row_icon", "page_info_row_title", "page_info_row_subtitle",
            "page_info_about_id", "page_info_history_id",
            "profile_manager_regular", "profile_manager_initialized", "user_prefs_get",
            "pref_service_get_string", "pref_service_set_string",
            "pref_service_get_boolean", "pref_service_set_boolean", "pref_service_clear",
            "omnibox_show", "omnibox_build", "omnibox_basic", "omnibox_publish", "omnibox_row_model",
            "omnibox_type", "omnibox_matches", "omnibox_result",
            "omnibox_manager", "omnibox_source", "omnibox_default_allowed", "omnibox_last_text",
            "omnibox_position", "omnibox_divider", "omnibox_separator", "omnibox_group_index", "omnibox_group_size",
            "omnibox_header",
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
            "status_model_get", "status_binder_bind",
            "bottom_bar_enabled", "bottom_bar_eligible", "bottom_bar_user_enabled",
            "bottom_bar_tablet", "bottom_bar_automotive", "bottom_bar_show_toggle", "bottom_bar_inflate", "bottom_bar_layout",
            "bottom_bar_slot_container", "bottom_bar_set_slot_visible",
            "bottom_bar_apply_theme", "bottom_bar_ripple_factory",
            "bottom_bar_btn_tint", "bottom_bar_btn_inflate", "bottom_bar_btn_child",
            "bottom_bar_host_attach", "bottom_bar_host_notify",
            "bottom_bar_host_coordinator", "bottom_bar_coord_view",
            "bottom_bar_iph_show",
            "toolbar_phone_show_back", "toolbar_phone_menu_ctrl",
            "toolbar_phone_update_menu", "menu_btn_set_visible",
            "location_bar_set_back_visible",
            "activity_tab_set",
            "tab_can_go_back", "tab_go_back", "tab_can_go_forward", "tab_go_forward",
            "app_menu_delegate_ctor", "app_menu_item_extras",
            "menu_key_title_condensed", "menu_key_enabled", "menu_key_checkable",
            "menu_key_checked", "menu_key_icon_show_badge", "menu_key_icon_no_tint",
            "menu_key_additional_icons",
            "activity_root_ui", "root_ui_menu_coord", "menu_coord_delegate",
            "app_menu_delegate_dismiss", "app_menu_delegate_model_list", "app_menu_delegate_readaloud_pos", "app_menu_delegate_readaloud_added"};

    public record JniTarget(Member method, int switchNum) {
        public String encode() { return method.encode() + "|" + switchNum; }
        public static JniTarget decode(String value) {
            int split = value.lastIndexOf('|');
            if (split <= 0) throw new IllegalArgumentException("Invalid JNI cache entry");
            return new JniTarget(Member.decode(value.substring(0, split)), Integer.parseInt(value.substring(split + 1)));
        }
    }

    public record Member(String owner, String name, String result, List<String> parameters, boolean isStatic) {
        static Member of(MethodReference method, boolean isStatic) {
            return new Member(method.getDefiningClass(), method.getName(), method.getReturnType(),
                    method.getParameterTypes().stream().map(CharSequence::toString).collect(java.util.stream.Collectors.toList()), isStatic);
        }
        static Member of(FieldReference field, boolean isStatic) {
            return new Member(field.getDefiningClass(), field.getName(), field.getType(), List.of("@field"), isStatic);
        }
        public boolean isField() { return parameters.equals(List.of("@field")); }
        public String encode() { return owner + "|" + name + "|" + result + "|" + String.join(",", parameters) + "|" + isStatic; }
        public static Member decode(String value) {
            String[] parts = value.split("\\|", -1);
            if (parts.length != 5 || !(parts[4].equals("true") || parts[4].equals("false")))
                throw new IllegalArgumentException("Invalid host member cache");
            return new Member(parts[0], parts[1], parts[2], parts[3].isEmpty() ? List.of() : List.of(parts[3].split(",")),
                    Boolean.parseBoolean(parts[4]));
        }
    }
    public record Result(Map<String, Member> members, Map<String, String> failures,
                         Map<String, JniTarget> jniTargets, String siteSearchCtorOrder) {
        public Result(Map<String, Member> members, Map<String, String> failures) {
            this(members, failures, Map.of(), "");
        }
    }
    final Map<String, ClassDef> classes = new HashMap<>();
    final Map<String, Member> resolved = new LinkedHashMap<>();
    final Map<String, JniTarget> resolvedJni = new LinkedHashMap<>();
    final Map<String, String> failures = new LinkedHashMap<>();
    String siteSearchCtorOrder = "";

    static final String NAVIGATION_CONTROLLER =
            "Lorg/chromium/content/browser/framehost/NavigationControllerImpl;";

    private Consumer<String> steps;

    private void step(String name) {
        if (steps != null) steps.accept(name);
    }

    public static Result scan(List<File> apks) throws IOException {
        return scan(apks, null);
    }

    static Result scan(List<File> apks, Consumer<String> steps) throws IOException {
        ChromeDexIndex index = new ChromeDexIndex();
        index.steps = steps;
        for (File apk : apks) index.readClasses(apk);
        index.step("classes");
        return index.discover();
    }
    void readClasses(File apk) throws IOException {
        var container = DexFileFactory.loadDexContainer(apk, Opcodes.getDefault());
        for (String entry : container.getDexEntryNames()) {
            var dex = container.getEntry(entry);
            if (dex == null) throw new IOException("Missing dex entry");
            var dexFile = dex.getDexFile();
            for (ClassDef definition : dexFile.getClasses()) {
                if (classes.putIfAbsent(definition.getType(), definition) != null)
                    throw new IOException("Duplicate host class definition");
            }
        }
    }

    // Also used by fixtures with renamed classes/methods, without any Android runtime.
    public static Result scanClasses(Collection<? extends ClassDef> definitions) {
        ChromeDexIndex index = new ChromeDexIndex();
        for (ClassDef definition : definitions) index.classes.put(definition.getType(), definition);
        return index.discover();
    }
    private Result discover() {
        ChromeDexSuggestions suggestions = new ChromeDexSuggestions(this);
        ChromeDexNavigation navigation = new ChromeDexNavigation(this);
        ChromeDexSettings settings = new ChromeDexSettings(this);
        ChromeDexMenu menu = new ChromeDexMenu(this);
        ChromeDexStartup startup = new ChromeDexStartup(this);

        startup.discoverStartup();
        step("startup");
        navigation.discoverWarmup();
        step("warmup");
        navigation.discoverTabs();
        step("tabs");
        navigation.discoverFrameIdentity();
        step("frameIdentity");
        new ChromeDexPorts(this).discover();
        step("ports");
        settings.discoverSettingsHost();
        step("settingsHost");
        navigation.discoverNavigation();
        step("navigation");
        navigation.discoverFrameObservers();
        step("frameObservers");
        navigation.discoverScriptInstallation();
        step("scriptInstallation");
        settings.discoverSettingsLifecycle();
        step("settingsLifecycle");
        settings.discoverPreferences();
        step("preferences");
        menu.discoverAppMenu();
        step("appMenu");
        // Download discovery depends on the menu click handler.
        menu.discoverDownloads();
        step("downloads");
        menu.discoverPageInfo();
        step("pageInfo");
        settings.discoverProfilePreferences();
        step("profilePreferences");
        suggestions.discoverNtpShortcuts();
        step("ntpShortcuts");
        suggestions.discoverOmnibox();
        step("omnibox");
        new ChromeDexSearchEngines(this).discover();
        step("searchEngines");
        new ChromeDexBottomBar(this).discover();
        step("bottomBar");
        // The disk cache requires an explicit result even for a skipped discovery group.
        for (String key : KEYS) if (!resolved.containsKey(key)) failures.putIfAbsent(key, "Host entry unavailable");
        for (String key : ChromeDexSearchEngines.JNI_KEYS) if (!resolvedJni.containsKey(key)) failures.putIfAbsent(key, "Host JNI entry unavailable");
        return new Result(Map.copyOf(resolved), Map.copyOf(failures), Map.copyOf(resolvedJni), siteSearchCtorOrder);
    }
    static final String MOST_VISITED = "Lorg/chromium/chrome/browser/suggestions/mostvisited/MostVisitedSitesBridge;";
    static final String SUGGESTION = "Lorg/chromium/chrome/browser/suggestions/SiteSuggestion;";
    static final int CUSTOM_LINKS = 3;

    static final String GURL = "Lorg/chromium/url/GURL;";
    static final String NAV = "Lorg/chromium/content_public/browser/NavigationHandle;";
    static final String PROXY = "Lorg/chromium/content/browser/webcontents/WebContentsObserverProxy;";
    static final String RFH = "Lorg/chromium/content_public/browser/RenderFrameHost;";
    static final String PREF = "Landroidx/preference/Preference;";
    static final String SCREEN = "Landroidx/preference/PreferenceScreen;";
    static final String PROPERTY = "Lorg/chromium/ui/modelutil/PropertyModel;";
    static final String CONTEXT = "Landroid/content/Context;";
    static final String STRING = "Ljava/lang/String;";
    static final String TEXT = "Ljava/lang/CharSequence;";
    static final String BUNDLE = "Landroid/os/Bundle;";
    private Map<String, List<Method>> stringIndex;

    private static final Set<String> ANCHORS = Set.of(
            "MobileTopToolbarNewTabButton", "MobileTopToolbarOptionalButtonNewTab",
            "MobileNewTabOpened.", "TabCreator.launchNtp",
            "Suggestions.Drag.ReorderItem", "Suggestions.Keyboard.ReorderItem",
            "Chrome.Homepage.UseNTP",
            "AutocompleteMediator.loadTypedOmniboxText",
            "PageContentProviderImpl.queryGetVisibleUrl",
            " did not call through to super.onResume()",
            " did not call through to super.onPause()",
            " did not call through to super.onDestroyView()",
            "MobileMenuDefaultBrowserPromoShown",
            "SearchEngine_ManualChange", "OmniboxSiteSearch",
            "), is managed=",
            "custom_search_engine_item_list",
            ChromeDexBottomBar.ANCHOR_POSITION_STARTUP, ChromeDexBottomBar.ANCHOR_POSITION_CHANGED,
            "MobileUsingMenuBySwButtonTap", "MobileToolbarSwipeOpenStackView",
            "incognitoReauthPending", "incognito.incognito_reauthentication", "UpdateTabGroupColors", "CloseGroup",
            ChromeDexBottomBar.ANCHOR_BOTTOM_BAR_ENABLED,
            ChromeDexBottomBar.ANCHOR_BOTTOM_BAR_IPH);
    private List<Method> cachedActivityMethods;
    private RuntimeException indexFailure;
    private final ChromeDexSearchEngines.Candidates search = new ChromeDexSearchEngines.Candidates();
    final List<ClassDef> bottomBarOwners = new ArrayList<>();
    final List<Method> tabAnimationCandidates = new ArrayList<>();
    final List<Method> tileLimitCandidates = new ArrayList<>();
    final List<Method> downloadDelegates = new ArrayList<>();

    List<Method> anchored(String text) {
        indexMethods();
        return stringIndex.getOrDefault(text, List.of());
    }
    ChromeDexSearchEngines.Candidates search() {
        indexMethods();
        return search;
    }
    void indexMethods() {
        // Discovery rules recover independently. Never let a later rule infer
        // uniqueness from the prefix of a failed traversal.
        if (indexFailure != null) throw indexFailure;
        if (stringIndex != null) return;
        step("indexStart");
        stringIndex = new HashMap<>();
        try {
            for (ClassDef type : classes.values()) {
                boolean hasBar = false;
                for (Field field : type.getInstanceFields()) {
                    String fieldType = field.getType();
                    if (ChromeDexBottomBar.BOTTOM_BAR_VIEW.equals(fieldType)) hasBar = true;
                    search.recordField(type, fieldType);
                }
                if (hasBar) bottomBarOwners.add(type);
                for (Method method : type.getMethods()) indexMethod(method);
            }
        } catch (RuntimeException failure) {
            indexFailure = failure;
            throw failure;
        } finally {
            step("indexMethods");
        }
    }
    private void indexMethod(Method method) {
        // Signature-only rules must also see native and abstract methods.
        search.recordSignature(method);
        var body = method.getImplementation();
        if (body == null) return;
        if (method.getName().equals("downloadUrl") && instance(method) && signature(method, "V", STRING))
            downloadDelegates.add(method);
        if (!instance(method) && signature(method, "Z", "Ljava/util/List;"))
            tileLimitCandidates.add(method);
        if (!instance(method) && signature(method, "V", "I", "Z", "Landroid/graphics/Rect;", "Landroid/graphics/Rect;"))
            tabAnimationCandidates.add(method);
        Set<String> matched = null;
        boolean categoryCall = false;
        for (Instruction instruction : body.getInstructions()) {
            if (!(instruction instanceof ReferenceInstruction ref)) continue;
            var reference = ref.getReference();
            if (reference instanceof StringReference sr) {
                String value = sr.getString();
                if (ANCHORS.contains(value)) {
                    if (matched == null) matched = new HashSet<>(2);
                    if (matched.add(value)) stringIndex.computeIfAbsent(value, ignored -> new ArrayList<>()).add(method);
                }
            } else if (reference instanceof MethodReference call && !categoryCall
                    && ChromeDexSearchEngines.isCategoryCall(call)) {
                categoryCall = true;
            }
        }
        if (categoryCall && instance(method) && signature(method, "V")) search.categoryCallers.add(method);
    }

    static boolean branchesOnResult(Iterator<? extends Instruction> code) {
        if (!code.hasNext() || !(code.next() instanceof OneRegisterInstruction result)
                || result.getOpcode() != Opcode.MOVE_RESULT || !code.hasNext()) return false;
        Instruction next = code.next();
        if (next.getOpcode() == Opcode.CONST_4 && next instanceof OneRegisterInstruction constant
                && constant.getRegisterA() != result.getRegisterA() && code.hasNext()) next = code.next();
        return next.getOpcode() == Opcode.IF_NEZ && next instanceof OneRegisterInstruction branch
                && branch.getRegisterA() == result.getRegisterA();
    }
    Method anchor(String text) { return unique(anchored(text), method -> true); }
    Method named(String owner,String name,String result,String... parameters) {
        return unique(methods(owner), method -> method.getName().equals(name) && signature(method,result,parameters));
    }
    Method implementation(Member member) { return named(member.owner(),member.name(),member.result(),member.parameters().toArray(new String[0])); }
    Method referenced(Method method,Predicate<MethodReference> predicate) {
        Map<String,MethodReference> matches=new HashMap<>();
        for (MethodReference ref : references(method)) if (predicate.test(ref)) matches.put(Member.of(ref,false).encode(),ref);
        if (matches.size()!=1) throw new IllegalStateException("Expected one referenced method, found "+matches.size());
        MethodReference ref=matches.values().iterator().next();
        return named(ref.getDefiningClass(),ref.getName(),ref.getReturnType(),ref.getParameterTypes().stream().map(CharSequence::toString).toArray(String[]::new));
    }
    List<Method> hierarchyMethods(String type) {
        List<Method> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
        while (type!=null && classes.containsKey(type) && seen.add(type)) { result.addAll(methods(type)); type=definition(type).getSuperclass(); }
        return result;
    }
    List<FieldReference> hierarchyFields(String type) {
        List<FieldReference> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
        while (type!=null && classes.containsKey(type) && seen.add(type)) { result.addAll(fields(type)); type=definition(type).getSuperclass(); }
        return result;
    }
    List<FieldReference> fields(String type) {
        List<FieldReference> result=new ArrayList<>(); for (Field field : definition(type).getFields()) result.add(field); return result;
    }
    static boolean staticField(FieldReference field) { return field instanceof Field && ((((Field)field).getAccessFlags() & 8)!=0); }
    static boolean fieldMatches(FieldReference field,Member member) { return field.getDefiningClass().equals(member.owner()) && field.getName().equals(member.name()) && field.getType().equals(member.result()); }
    static FieldReference uniqueField(Collection<? extends FieldReference> fields,Predicate<FieldReference> predicate) {
        Map<String,FieldReference> found=new LinkedHashMap<>();
        for (FieldReference field : fields) if (predicate.test(field)) found.put(Member.of(field,false).encode(),field);
        if (found.size()!=1) throw new IllegalStateException("Expected one field, found "+found.size());
        return found.values().iterator().next();
    }
    interface FieldDiscovery { FieldReference find(); }
    void resolveField(String key, FieldDiscovery discovery) {
        resolveMember(key, () -> {
            FieldReference ref = discovery.find();
            FieldReference actual = uniqueField(fields(ref.getDefiningClass()), field ->
                    field.getName().equals(ref.getName()) && field.getType().equals(ref.getType()));
            return Member.of(actual, staticField(actual));
        });
    }

    boolean implementsType(String type,String target) { return implementsType(type,target,new HashSet<>()); }
    boolean implementsType(String type,String target,Set<String> seen) {
        if (target.equals(type)) return true;
        if (type==null || !seen.add(type) || !classes.containsKey(type)) return false;
        ClassDef def=definition(type);
        for (String iface : def.getInterfaces()) if (implementsType(iface,target,seen)) return true;
        return implementsType(def.getSuperclass(),target,seen);
    }
    // ChromeTabCreator.createNewTab resumes the WebContents transferred via an Intent.
    // Select the sole WebContents.()V call, never a version-specific obfuscated name.
    static List<FieldReference> fieldReferences(Method method,String opcodePrefix) {
        List<FieldReference> result=new ArrayList<>();
        if (method.getImplementation()!=null) for (Instruction instruction : method.getImplementation().getInstructions())
            if (instruction.getOpcode().name.startsWith(opcodePrefix) && instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof FieldReference field) result.add(field);
        return result;
    }
    static FieldReference parameterStore(Method method,int parameter) {
        List<FieldReference> found=new ArrayList<>();
        ChromeDexFlow.visit(method,(instruction,origins,registers) -> {
            if (instruction.getOpcode().name.startsWith("iput") && instruction instanceof TwoRegisterInstruction two
                    && Integer.valueOf(parameter).equals(origins.get(two.getRegisterA())) && Integer.valueOf(-1).equals(origins.get(two.getRegisterB()))
                    && instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof FieldReference field
                    && field.getDefiningClass().equals(method.getDefiningClass()) && field.getType().equals(method.getParameterTypes().get(parameter).toString())) found.add(field);
        });
        return uniqueField(found,field -> true);
    }
    interface Discovery { Method find(); }
    void resolve(String key, Discovery discovery) {
        resolveMember(key, () -> {
            Method method = discovery.find();
            return Member.of(method, !instance(method));
        });
    }

    void resolveMember(String key, java.util.function.Supplier<Member> discovery) {
        try {
            resolved.put(key, discovery.get());
        } catch (RuntimeException unavailable) {
            String reason = unavailable.getMessage();
            failures.put(key, reason == null ? unavailable.getClass().getSimpleName() : reason);
        }
    }

    void resolveJni(String key, java.util.function.Supplier<JniTarget> discovery) {
        try {
            resolvedJni.put(key, discovery.get());
        } catch (RuntimeException unavailable) {
            String reason = unavailable.getMessage();
            failures.put(key, reason == null ? unavailable.getClass().getSimpleName() : reason);
        }
    }

    JniTarget requireJni(String key) {
        JniTarget result = resolvedJni.get(key);
        if (result == null) throw new IllegalStateException("JNI dependency unavailable: " + key);
        return result;
    }

    Member require(String key) {
        Member result = resolved.get(key);
        if (result == null) throw new IllegalStateException("Dependency unavailable: " + key);
        return result;
    }
    ClassDef definition(String type) {
        ClassDef value = classes.get(type);
        if (value == null) throw new IllegalStateException("Missing definition: " + type);
        return value;
    }
    List<Method> methods(String type) {
        List<Method> result = new ArrayList<>();
        for (Method method : definition(type).getMethods()) result.add(method);
        return result;
    }
    List<Method> activityMethods() {
        if (cachedActivityMethods == null) {
            cachedActivityMethods = hierarchyMethods("Lorg/chromium/chrome/browser/ChromeTabbedActivity;");
        }
        return cachedActivityMethods;
    }
    static Method unique(Collection<? extends Method> methods, Predicate<Method> matches) {
        List<Method> found = methods.stream().filter(matches).map(method -> (Method) method).collect(java.util.stream.Collectors.toList());
        if (found.size() != 1) throw new IllegalStateException("Expected one candidate, found " + found.size());
        return found.get(0);
    }
    static boolean instance(Method method) { return (method.getAccessFlags() & 8) == 0; }
    static boolean signature(MethodReference method, String result, String... parameters) {
        return method.getReturnType().equals(result) && method.getParameterTypes().equals(List.of(parameters));
    }
    static List<MethodReference> references(Method method) {
        List<MethodReference> result = new ArrayList<>();
        if (method.getImplementation() != null) for (Instruction instruction : method.getImplementation().getInstructions()) {
            if (instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call) result.add(call);
        }
        return result;
    }
    static Set<String> strings(Method method) {
        Set<String> result = new HashSet<>();
        if (method.getImplementation() != null) for (Instruction instruction : method.getImplementation().getInstructions()) {
            if (instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof StringReference text) result.add(text.getString());
        }
        return result;
    }
}
