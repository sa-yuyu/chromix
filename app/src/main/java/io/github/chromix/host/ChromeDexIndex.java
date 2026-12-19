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
import java.util.function.Predicate;

/** Offline DEX discovery. No host class loading, JNI invocation, or version/name guesses. */
public final class ChromeDexIndex {
    public static final int SCHEMA = 36;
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
            "startup_ntp", "startup_selector", "startup_private",
            "startup_orchestrator", "startup_load_state", "startup_last_url",
            "homepage_manager", "homepage_url",
            "ntp_urls_available", "ntp_suggestion_source",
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
            "menu_template", "menu_builder", "menu_model", "menu_handler", "menu_model_values", "menu_row_model",
            "menu_set", "menu_click", "nav_primary", "nav_same_document", "nav_transition", "nav_gesture",
            "nav_contents", "nav_error", "nav_committed", "nav_page", "lifecycle_resume", "lifecycle_pause",
            "lifecycle_destroy", "menu_key_id", "menu_key_title", "menu_key_description", "menu_key_icon",
            "download_home", "download_in_chrome", "page_info_update", "page_info_view", "page_info_row", "page_info_contents",
            "page_info_dismiss", "page_info_launch", "page_info_subpage_removed",
            "page_info_row_icon", "page_info_row_title", "page_info_row_subtitle",
            "profile_manager_regular", "profile_manager_initialized", "user_prefs_get",
            "pref_service_get_string", "pref_service_set_string",
            "pref_service_get_boolean", "pref_service_set_boolean", "pref_service_clear",
            "omnibox_show", "omnibox_build", "omnibox_basic", "omnibox_publish", "omnibox_row_model",
            "omnibox_type", "omnibox_matches", "omnibox_result",
            "omnibox_manager", "omnibox_source", "omnibox_default_allowed", "omnibox_last_text",
            "omnibox_position", "omnibox_divider", "omnibox_separator", "omnibox_group_index", "omnibox_group_size",
            "omnibox_header"};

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
    public record Result(Map<String, Member> members, Map<String, String> failures) { }
    final Map<String, ClassDef> classes = new HashMap<>();
    final Map<String, Member> resolved = new LinkedHashMap<>();
    final Map<String, String> failures = new LinkedHashMap<>();

    static final String NAVIGATION_CONTROLLER =
            "Lorg/chromium/content/browser/framehost/NavigationControllerImpl;";
    // Chrome 159.0.8154.58 arm64, split_chrome.apk/classes.dex. JNI boolean
    // positions alone cannot distinguish a future swap of same-typed flags.
    private static final String WARMUP_DEX_SHA256 =
            "5d0605853f247171be484fff08ac46dbc0ca29d21be8ef2e78e2fb16ff676360";
    boolean verifiedWarmupDex;

    static boolean verifiedWarmupDex(byte[] bytes) {
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            return WARMUP_DEX_SHA256.contentEquals(hex);
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            return false;
        }
    }

    public static Result scan(List<File> apks) throws IOException {
        ChromeDexIndex index = new ChromeDexIndex();
        for (File apk : apks) {
            var container = DexFileFactory.loadDexContainer(apk, Opcodes.getDefault());
            for (String entry : container.getDexEntryNames()) {
                var dex = container.getEntry(entry);
                if (dex == null) throw new IOException("Missing dex entry");
                var dexFile = dex.getDexFile();
                for (ClassDef definition : dexFile.getClasses()) {
                    if (NAVIGATION_CONTROLLER.equals(definition.getType())) {
                        index.verifiedWarmupDex = verifiedWarmupDex(dexFile.getBuffer().getBuf());
                    }
                    if (index.classes.putIfAbsent(definition.getType(), definition) != null)
                        throw new IOException("Duplicate host class definition");
                }
            }
        }
        return index.discover();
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
        navigation.discoverWarmup();
        navigation.discoverTabs();
        navigation.discoverFrameIdentity();
        new ChromeDexPorts(this).discover();
        settings.discoverSettingsHost();
        navigation.discoverNavigation();
        navigation.discoverFrameObservers();
        navigation.discoverScriptInstallation();
        settings.discoverSettingsLifecycle();
        settings.discoverPreferences();
        menu.discoverAppMenu();
        // Download discovery depends on the menu click handler.
        menu.discoverDownloads();
        menu.discoverPageInfo();
        settings.discoverProfilePreferences();
        suggestions.discoverNtpShortcuts();
        suggestions.discoverOmnibox();
        // The disk cache requires an explicit result even for a skipped discovery group.
        for (String key : KEYS) if (!resolved.containsKey(key)) failures.putIfAbsent(key, "Host entry unavailable");
        return new Result(Map.copyOf(resolved), Map.copyOf(failures));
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
            "Chrome.Homepage.UseNTP",
            "AutocompleteMediator.loadTypedOmniboxText",
            "PageContentProviderImpl.queryGetVisibleUrl",
            " did not call through to super.onResume()",
            " did not call through to super.onPause()",
            " did not call through to super.onDestroyView()",
            "MobileMenuDefaultBrowserPromoShown");
    private List<Method> cachedActivityMethods;
    final List<Method> downloadDelegates = new ArrayList<>();

    List<Method> anchored(String text) {
        indexMethods();
        return stringIndex.getOrDefault(text, List.of());
    }
    void indexMethods() {
        if (stringIndex == null) {
            stringIndex = new HashMap<>();
            for (ClassDef type : classes.values()) for (Method method : type.getMethods()) {
                if (method.getImplementation() == null) continue;
                if (method.getName().equals("downloadUrl") && instance(method) && signature(method, "V", STRING))
                    downloadDelegates.add(method);
                Set<String> matched = null;
                for (Instruction instruction : method.getImplementation().getInstructions()) {
                    if (instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof StringReference sr) {
                        String value = sr.getString();
                        if (ANCHORS.contains(value)) {
                            if (matched == null) matched = new HashSet<>(2);
                            if (matched.add(value)) stringIndex.computeIfAbsent(value, ignored -> new ArrayList<>()).add(method);
                        }
                    }
                }
            }
        }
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
