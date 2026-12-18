package io.github.chromix.host;

import org.jf.dexlib2.DexFileFactory;
import org.jf.dexlib2.Opcodes;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Field;
import org.jf.dexlib2.iface.instruction.RegisterRangeInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction;
import org.jf.dexlib2.iface.instruction.formats.Instruction11n;
import org.jf.dexlib2.iface.instruction.formats.Instruction22c;
import org.jf.dexlib2.iface.instruction.formats.Instruction22t;
import org.jf.dexlib2.iface.instruction.OffsetInstruction;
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
    public static final int SCHEMA = 35;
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
    private final Map<String, ClassDef> classes = new HashMap<>();
    private final Map<String, Member> resolved = new LinkedHashMap<>();
    private final Map<String, String> failures = new LinkedHashMap<>();

    private static final String NAVIGATION_CONTROLLER =
            "Lorg/chromium/content/browser/framehost/NavigationControllerImpl;";
    // Chrome 159.0.8154.58 arm64, split_chrome.apk/classes.dex. JNI boolean
    // positions alone cannot distinguish a future swap of same-typed flags.
    private static final String WARMUP_DEX_SHA256 =
            "5d0605853f247171be484fff08ac46dbc0ca29d21be8ef2e78e2fb16ff676360";
    private boolean verifiedWarmupDex;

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
        discoverStartup();
        discoverWarmup();
        discoverTabs();
        discoverFrameIdentity();
        discoverSettingsHost();
        discoverNavigation();
        discoverFrameObservers();
        discoverScriptInstallation();
        discoverSettingsLifecycle();
        discoverPreferences();
        discoverAppMenu();
        // Download discovery depends on the menu click handler.
        discoverDownloads();
        discoverPageInfo();
        discoverProfilePreferences();
        discoverNtpShortcuts();
        discoverOmnibox();
        // The disk cache requires an explicit result even for a skipped discovery group.
        for (String key : KEYS) if (!resolved.containsKey(key)) failures.putIfAbsent(key, "Host entry unavailable");
        return new Result(Map.copyOf(resolved), Map.copyOf(failures));
    }
    static final String MOST_VISITED = "Lorg/chromium/chrome/browser/suggestions/mostvisited/MostVisitedSitesBridge;";
    static final String SUGGESTION = "Lorg/chromium/chrome/browser/suggestions/SiteSuggestion;";
    static final int CUSTOM_LINKS = 3;

    private void discoverNtpShortcuts() {
        resolve("ntp_urls_available", () -> unique(methods(MOST_VISITED), method ->
                instance(method) && method.getName().equals("onURLsAvailable")
                        && signature(method, "V", "Z", LIST) && method.getImplementation() != null));
        resolveField("ntp_suggestion_source", () -> {
            require("ntp_urls_available");
            String[] args = {STRING, GURL, "I", "I", "I"};
            Method factory = unique(methods(MOST_VISITED), method -> !instance(method)
                    && method.getName().equals("makeSiteSuggestion") && signature(method, SUGGESTION, args));
            Method constructor = unique(methods(SUGGESTION), method -> instance(method)
                    && method.getName().equals("<init>") && signature(method, "V", args));
            if (!references(factory).contains(constructor)) throw new IllegalStateException("Missing suggestion constructor");
            // title, url, titleSource, source, section. The adjacent ints must never substitute for source.
            FieldReference source = parameterStore(constructor, 3);
            unique(methods(SUGGESTION), method -> customLinkPredicate(method, source));
            return uniqueField(fields(SUGGESTION), field -> !staticField(field) && source.equals(field));
        });
    }

    // Accept only the verified R8 shape: return this.source == CUSTOM_LINKS.
    // Another predicate on the same field checks AI_MODE, so check both branches and the return register.
    private static boolean customLinkPredicate(Method method, FieldReference source) {
        var body = method.getImplementation();
        if (!instance(method) || !signature(method, "Z") || body == null || !body.getTryBlocks().isEmpty()) return false;
        List<Instruction> code = new ArrayList<>();
        for (Instruction instruction : body.getInstructions()) {
            if (code.size() == 7) return false;
            code.add(instruction);
        }
        if (code.size() != 7 || code.get(0).getOpcode() != Opcode.IGET
                || !(code.get(0) instanceof Instruction22c read) || !source.equals(read.getReference())
                || read.getRegisterB() != body.getRegisterCount() - 1
                || !(code.get(1) instanceof Instruction11n constant) || constant.getNarrowLiteral() != CUSTOM_LINKS
                || constant.getRegisterA() == read.getRegisterA()
                || code.get(2).getOpcode() != Opcode.IF_NE || !(code.get(2) instanceof Instruction22t branch)
                || branch.getRegisterA() != read.getRegisterA() || branch.getRegisterB() != constant.getRegisterA()
                || branch.getCodeOffset() != 4 || code.get(4).getOpcode() != Opcode.GOTO
                || ((OffsetInstruction) code.get(4)).getCodeOffset() != 2) return false;
        return code.get(3) instanceof Instruction11n yes && yes.getNarrowLiteral() == 1
                && code.get(5) instanceof Instruction11n no && no.getNarrowLiteral() == 0
                && code.get(6).getOpcode() == Opcode.RETURN && code.get(6) instanceof OneRegisterInstruction result
                && result.getRegisterA() == yes.getRegisterA() && result.getRegisterA() == no.getRegisterA();
    }

    private static final String MATCH = "Lorg/chromium/components/omnibox/AutocompleteMatch;";
    private static final String RESULT = "Lorg/chromium/components/omnibox/AutocompleteResult;";
    private static final String LIST = "Ljava/util/List;";

    // M158 R8 inlines list construction and the default-match getters. Follow the JNI
    // callback into the mediator, then identify the two surviving list operations.
    private void discoverOmnibox() {
        resolve("omnibox_show", () -> referenced(named(
                "Lorg/chromium/chrome/browser/omnibox/suggestions/AutocompleteController;",
                "onSuggestionsReceived", "V", RESULT, "Z"), ref -> ref.getReturnType().equals("V")
                && ref.getParameterTypes().size() == 3 && ref.getParameterTypes().subList(1, 3).equals(List.of(RESULT, "Z"))));
        resolve("omnibox_build", () -> unique(methods(require("omnibox_show").owner()), method ->
                signature(method, "Z") && references(method).stream().anyMatch(ref -> signature(ref, "V",
                        require("omnibox_show").parameters().get(0), MATCH, PROPERTY, "I"))));
        resolve("omnibox_publish", () -> referenced(implementation(require("omnibox_build")),
                ref -> signature(ref, "V", LIST)));
        resolveField("omnibox_row_model", () -> uniqueField(fieldReferences(implementation(require("omnibox_build")), "iget"),
                f -> f.getType().equals(PROPERTY)));
        resolve("omnibox_basic", () -> {
            String input = require("omnibox_show").parameters().get(0);
            Method processor = referenced(implementation(require("omnibox_build")),
                    ref -> signature(ref, "V", input, MATCH, PROPERTY, "I"));
            List<Method> candidates = new ArrayList<>();
            for (ClassDef cls : classes.values()) {
                if (!implementsType(cls.getType(), processor.getDefiningClass())) continue;
                for (Method method : cls.getMethods()) {
                    if (!signature(method, "Z", MATCH, "I") || method.getImplementation() == null) continue;
                    var code = new ArrayList<Instruction>();
                    method.getImplementation().getInstructions().forEach(code::add);
                    if (code.size() == 2 && code.get(0) instanceof org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction lit
                            && lit.getNarrowLiteral() == 1 && code.get(1).getOpcode() == org.jf.dexlib2.Opcode.RETURN) {
                        candidates.add(named(cls.getType(), processor.getName(), "V", input, MATCH, PROPERTY, "I"));
                    }
                }
            }
            return unique(candidates, method -> true);
        });
        resolveField("omnibox_type", () -> matchTypeField(named(MATCH, "toString", STRING)));
        resolveField("omnibox_matches", () -> uniqueField(fields(RESULT), f -> f.getType().equals(LIST) && !staticField(f)));
        resolveField("omnibox_result", () -> uniqueField(fieldReferences(implementation(require("omnibox_build")), "iget"),
                f -> f.getDefiningClass().equals(require("omnibox_show").owner()) && f.getType().equals(RESULT)));
        resolveField("omnibox_source", () -> uniqueField(fieldReferences(implementation(require("omnibox_build")), "iput-object"),
                f -> f.getType().equals(LIST)));
        resolveField("omnibox_manager", () -> uniqueField(fieldReferences(implementation(require("omnibox_build")), "iget"),
                f -> f.getDefiningClass().equals(require("omnibox_show").owner())
                        && f.getType().equals(require("omnibox_source").owner())));
        String[] keys = {"omnibox_position", "omnibox_divider", "omnibox_separator", "omnibox_group_index", "omnibox_group_size"};
        for (int i = 0; i < keys.length; i++) {
            int index = i;
            resolveField(keys[i], () -> verticalKeys().get(index));
        }
        resolveField("omnibox_header", () -> {
            Method build = implementation(require("omnibox_build"));
            Method setter = referenced(build, ref -> ref.getDefiningClass().equals(PROPERTY)
                    && ref.getParameterTypes().size() == 2
                    && ref.getParameterTypes().get(1).equals("Ljava/lang/Object;") && ref.getReturnType().equals("V"));
            Set<String> vertical = new HashSet<>();
            for (String key : keys) vertical.add(require(key).name());
            return uniqueField(fieldReferences(build, "sget-object"), field ->
                    field.getDefiningClass().equals(require("omnibox_position").owner())
                            && field.getType().equals(setter.getParameterTypes().get(0))
                            && !vertical.contains(field.getName()));
        });
        resolveField("omnibox_default_allowed", () -> uniqueField(
                fieldReferences(implementation(require("omnibox_show")), "iget-boolean"),
                f -> f.getDefiningClass().equals(MATCH)));
        resolveField("omnibox_last_text", () -> {
            Method show = implementation(require("omnibox_show"));
            Method enter = anchor("AutocompleteMediator.loadTypedOmniboxText");
            List<FieldReference> reads = fieldReferences(enter, "iget-object");
            return uniqueField(fieldReferences(show, "iput-object"), f -> f.getDefiningClass().equals(show.getDefiningClass())
                    && f.getType().equals(STRING) && reads.contains(f));
        });
    }

    // Vertical construction writes position, divider, separator, index and size
    // from static keys before calling populateModel. The horizontal path comes later.
    private List<FieldReference> verticalKeys() {
        List<FieldReference> keys = new ArrayList<>();
        List<String> types = new ArrayList<>();
        FieldReference previous = null;
        for (Instruction insn : implementation(require("omnibox_build")).getImplementation().getInstructions()) {
            if (insn instanceof ReferenceInstruction instruction && instruction.getReference() instanceof MethodReference m) {
                if (signature(m, "V", require("omnibox_show").parameters().get(0), MATCH, PROPERTY, "I")) break;
                if (previous != null && m.getDefiningClass().equals(PROPERTY) && m.getParameterTypes().size() == 2
                        && m.getParameterTypes().get(0).equals(previous.getType())) {
                    keys.add(previous);
                    types.add(m.getParameterTypes().get(1).toString());
                }
            }
            previous = insn.getOpcode() == org.jf.dexlib2.Opcode.SGET_OBJECT
                    ? (FieldReference) ((ReferenceInstruction) insn).getReference() : null;
        }
        if (!types.equals(List.of("I", "Z", "I", "I", "I"))
                || keys.stream().map(FieldReference::getName).distinct().count() != 5
                || keys.stream().map(FieldReference::getDefiningClass).distinct().count() != 1) {
            throw new IllegalStateException("Unknown vertical group layout");
        }
        return keys;
    }
    private static FieldReference matchTypeField(Method description) {
        // R8 can move the field read across the construction of StringBuilder("mType=").
        FieldReference field = null;
        int value = -1, label = -1, builder = -1;
        for (Instruction insn : description.getImplementation().getInstructions()) {
            if (insn.getOpcode().name.startsWith("move-object") && field == null && label < 0) continue;
            if (!(insn instanceof ReferenceInstruction ref)) break;
            if (insn.getOpcode() == org.jf.dexlib2.Opcode.IGET && field == null
                    && ref.getReference() instanceof FieldReference f && MATCH.equals(f.getDefiningClass()) && "I".equals(f.getType())) {
                field = f;
                value = ((TwoRegisterInstruction) insn).getRegisterA();
            } else if (insn.getOpcode() == org.jf.dexlib2.Opcode.NEW_INSTANCE && builder < 0
                    && ref.getReference().toString().equals("Ljava/lang/StringBuilder;")) {
                builder = ((org.jf.dexlib2.iface.instruction.OneRegisterInstruction) insn).getRegisterA();
            } else if (ref.getReference() instanceof StringReference s && s.getString().equals("mType=")) {
                label = ((org.jf.dexlib2.iface.instruction.OneRegisterInstruction) insn).getRegisterA();
            } else if (ref.getReference() instanceof MethodReference call && call.getDefiningClass().equals("Ljava/lang/StringBuilder;")
                    && insn instanceof org.jf.dexlib2.iface.instruction.FiveRegisterInstruction args
                    && args.getRegisterCount() == 2 && args.getRegisterC() == builder) {
                if (call.getName().equals("<init>") && signature(call, "V", STRING) && args.getRegisterD() == label) {
                    label = -2;
                } else if (label == -2 && call.getName().equals("append") && signature(call, "Ljava/lang/StringBuilder;", "I")
                        && args.getRegisterD() == value && field != null) return field;
                else break;
            } else break;
        }
        throw new IllegalStateException("Unrecognized AutocompleteMatch type description");
    }
    private static final String GURL = "Lorg/chromium/url/GURL;";
    private static final String NAV = "Lorg/chromium/content_public/browser/NavigationHandle;";
    private static final String PROXY = "Lorg/chromium/content/browser/webcontents/WebContentsObserverProxy;";
    private static final String RFH = "Lorg/chromium/content_public/browser/RenderFrameHost;";
    private static final String PREF = "Landroidx/preference/Preference;";
    private static final String SCREEN = "Landroidx/preference/PreferenceScreen;";
    private static final String PROPERTY = "Lorg/chromium/ui/modelutil/PropertyModel;";
    private static final String CONTEXT = "Landroid/content/Context;";
    private static final String STRING = "Ljava/lang/String;";
    private static final String TEXT = "Ljava/lang/CharSequence;";
    private static final String BUNDLE = "Landroid/os/Bundle;";
    private Map<String, List<Method>> stringIndex;

    private void discoverWarmup() {
        try {
            resolved.put("replace_warmup_entry", Member.of(replaceWarmupEntry(), false));
        } catch (RuntimeException unavailable) {
            failures.put("replace_warmup_entry", "Navigation replacement flag unavailable");
        }
        resolve("contents_warm_renderer", () -> unique(methods("Lorg/chromium/content/browser/webcontents/WebContentsImpl;"),
                method -> instance(method) && signature(method, "V", STRING)
                        && references(method).stream().anyMatch(ref -> ref.getName().equals("isDestroyed"))
                        && references(method).stream().anyMatch(ref -> signature(ref, "V", "I", "J",
                                "Ljava/lang/Object;", "Ljava/lang/Object;"))));
    }

    private void discoverTabs() {
        resolve("activity_tab", () -> unique(activityMethods(), method -> instance(method) && signature(method, TAB)
                && references(method).stream().anyMatch(ref -> ref.getReturnType().equals(MODEL))));
        resolve("activity_from_contents", () -> unique(activityMethods(), method -> !instance(method)
                && signature(method, method.getDefiningClass(), CONTENTS)
                && references(method).stream().anyMatch(ref -> signature(ref, "Landroid/app/Activity;", CONTENTS))));
        resolve("tab_selector", () -> unique(activityMethods(), method -> instance(method)
                && method.getParameterTypes().isEmpty() && method.getReturnType().startsWith("L")
                && strings(method).contains("Attempting to access TabModelSelector before initialization")));
        resolve("selector_model", () -> unique(methods(require("tab_selector").result()),
                method -> instance(method) && signature(method, MODEL, "Z")));
        resolve("tab_creator", () -> unique(activityMethods(), method -> instance(method)
                && method.getParameterTypes().equals(List.of("Z")) && method.getReturnType().startsWith("L")
                && strings(method).contains("Attempting to access TabCreator before initialization")));
        discoverPlusButtons();
        resolve("resume_created_contents", this::resumeCreatedContents);
        resolve("create_tab", () -> unique(methods(require("tab_creator").result()), method -> instance(method)
                && signature(method, TAB, "Lorg/chromium/content_public/browser/LoadUrlParams;", "I", TAB, "I")));
    }

    private void discoverFrameIdentity() {
        resolve("frame_id", () -> {
            Method factory = unique(methods(FRAME), method -> !instance(method) && method.getName().equals("create")
                    && signature(method, FRAME, "J", "Lorg/chromium/content/browser/framehost/RenderFrameHostDelegate;", "Z", "I", "I"));
            List<MethodReference> constructors = references(factory).stream()
                    .filter(ref -> ref.getName().equals("<init>") && signature(ref, "V", "I", "I")).collect(java.util.stream.Collectors.toList());
            if (constructors.size() != 1) throw new IllegalStateException("Frame ID constructor is not unique");
            String id = constructors.get(0).getDefiningClass();
            ClassDef definition = definition(id);
            long fields = 0;
            for (var field : definition.getInstanceFields()) {
                if (!field.getType().equals("I")) throw new IllegalStateException("Frame ID has an unexpected field");
                fields++;
            }
            if (fields != 2) throw new IllegalStateException("Frame ID must contain two integers");
            unique(methods(id), method -> method.getName().equals("equals") && signature(method, "Z", "Ljava/lang/Object;"));
            return unique(methods(FRAME), method -> instance(method) && signature(method, id));
        });
        resolve("frame_url", () -> unique(methods(FRAME), method -> instance(method)
                && signature(method, "Lorg/chromium/url/GURL;")));
    }

    private void discoverSettingsHost() {
        resolve("settings_title", () -> unique(methods(EMPTY), method -> instance(method)
                && method.getParameterTypes().isEmpty() && method.getReturnType().startsWith("L")
                && !method.getName().equals("toString")));
        resolve("settings_title_factory", () -> {
            Member title = require("settings_title");
            Method impl = unique(methods(EMPTY), method -> method.getName().equals(title.name())
                    && signature(method, title.result()));
            List<MethodReference> factories = references(impl).stream()
                    .filter(ref -> signature(ref, title.result()) && !ref.getDefiningClass().equals(EMPTY)).collect(java.util.stream.Collectors.toList());
            if (factories.size() != 1) throw new IllegalStateException("Title factory is not unique");
            MethodReference ref = factories.get(0);
            return unique(methods(ref.getDefiningClass()), method -> !instance(method)
                    && method.getName().equals(ref.getName()) && signature(method, title.result()));
        });
        if (!resolved.containsKey("settings_title_factory")) resolve("settings_title_inline", () -> {
            // R8 may inline the supplier factory. Never mutate the cached Chrome search title.
            Member title = require("settings_title");
            Method getter = implementation(title);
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
            unique(methods(type), m -> instance(m) && m.getName().equals("<init>") && signature(m, "V"));
            return unique(methods(type), m -> instance(m) && m.getName().equals("set")
                    && signature(m, "V", "Ljava/lang/Object;") && calls.contains(m));
        });
        resolve("settings_view", () -> unique(methods(EMPTY), method -> instance(method) && signature(method,
                "Landroid/view/View;", "Landroid/view/LayoutInflater;", "Landroid/view/ViewGroup;", "Landroid/os/Bundle;")));
        resolve("settings_created", () -> unique(methods(EMPTY), method -> instance(method)
                && signature(method, "V", "Landroid/view/View;", "Landroid/os/Bundle;")));
        resolve("settings_save", () -> unique(methods(EMPTY), method -> instance(method)
                && signature(method, "V", "Landroid/os/Bundle;") && strings(method).contains("ImageSrc")));
        resolve("settings_main", () -> unique(methods("Lorg/chromium/chrome/browser/settings/MainSettings;"),
                method -> instance(method) && signature(method, "V", "Ljava/lang/String;", "Landroid/os/Bundle;")));
        resolve("settings_navigation", () -> unique(methods("Lorg/chromium/chrome/browser/settings/SettingsNavigationFactory;"),
                method -> !instance(method) && method.getParameterTypes().equals(List.of("Landroid/content/Context;"))
                        && method.getReturnType().startsWith("L")));
        resolve("settings_open", () -> unique(methods(require("settings_navigation").result()), method -> instance(method)
                && signature(method, "V", "Landroid/content/Context;", "Ljava/lang/Class;", "Landroid/os/Bundle;", "Z")));
        resolve("settings_close", () -> unique(methods(require("settings_navigation").result()), method -> instance(method)
                && signature(method, "V", definition(EMPTY).getSuperclass())));
        resolve("fragment_activity", () -> {
            String base = definition(EMPTY).getSuperclass();
            Method required = unique(methods(base), method -> instance(method)
                    && signature(method, "Landroidx/fragment/app/FragmentActivity;")
                    && strings(method).stream().anyMatch(text -> text.contains("not attached to an activity")));
            Set<Member> calls = new HashSet<>();
            for (MethodReference ref : references(required)) if (ref.getDefiningClass().equals(base)
                    && signature(ref, "Landroidx/fragment/app/FragmentActivity;")) calls.add(Member.of(ref, false));
            if (calls.size() != 1) throw new IllegalStateException("Nullable activity getter is not unique");
            Member ref = calls.iterator().next();
            return unique(methods(base), method -> method.getName().equals(ref.name()) && signature(method, ref.result()));
        });
    }

    private void discoverNavigation() {
        // @CalledByNative contracts retain names and full signatures. Trace parameter stores;
        // neither field names nor declaration order are part of the selection criteria.
        String[] start = {GURL,"I",GURL,"Z","Z","Lorg/chromium/url/Origin;","I","Z","Z","Z","Z","J","Z","Z",STRING,"J",CONTENTS};
        String[] finish = {GURL,"Z","Z","Z","Z","Z","I","I",STRING,"I","Z","Z",STRING,"Lorg/chromium/content_public/browser/Page;","Z","Ljava/util/Map;","I"};
        for (var entry : Map.of("nav_primary",3,"nav_same_document",4,"nav_transition",6,"nav_gesture",8,"nav_contents",16).entrySet())
            resolveField(entry.getKey(), () -> parameterStore(named(NAV,"didStart","V",start),entry.getValue()));
        resolveField("nav_url", () -> parameterStore(named(NAV,"didFinish","V",finish),0));
        resolveField("nav_renderer", () -> parameterStore(named(NAV,"<init>","V","J",GURL,"Z","Z","Z","Z","Z","Z"),2));
        for (var entry : Map.of("nav_error",1,"nav_committed",2,"nav_page",13).entrySet())
            resolveField(entry.getKey(), () -> parameterStore(named(NAV,"didFinish","V",finish),entry.getValue()));
        resolveField("url_spec", () -> uniqueField(fields(GURL), field -> !staticField(field) && field.getType().equals(STRING)));
        resolveField("url_valid", () -> uniqueField(fields(GURL), field -> !staticField(field) && field.getType().equals("Z")));
        resolveField("download_tab", () -> uniqueField(fields("Lorg/chromium/chrome/browser/tab/TabWebContentsDelegateAndroidImpl;"),
                field -> !staticField(field) && implementsType(field.getType(),TAB)));
    }

    private void discoverFrameObservers() {
        resolveField("observer_list", () -> uniqueField(fields(PROXY), field -> !staticField(field) && implementsType(field.getType(),"Ljava/lang/Iterable;")));
        resolveField("observer_contents", () -> uniqueField(fields(definition(PROXY).getSuperclass()), field -> !staticField(field) && field.getType().equals(CONTENTS)));
        resolve("observer_proxy", () -> named(PROXY,"getFromWebContents",PROXY,CONTENTS));
        resolve("main_frame", () -> referenced(anchor("PageContentProviderImpl.queryGetVisibleUrl"), ref -> ref.getDefiningClass().equals(CONTENTS) && signature(ref,RFH)));
        resolve("frame_lifecycle", () -> unique(methods(FRAME), method -> instance(method) && signature(method,"I")
                && references(method).stream().anyMatch(ref -> signature(ref,"I","I","J"))));
        resolve("frame_evaluate", () -> unique(methods(FRAME), method -> instance(method)
                && signature(method,"V",STRING,"Lorg/chromium/content_public/browser/JavaScriptCallback;")
                && isolatedWorldCall(method)));
    }

    private void discoverScriptInstallation() {
        resolve("install_intercept", () -> {
            String base = "Lorg/chromium/components/navigation_interception/InterceptNavigationDelegate;";
            List<Method> candidates = new ArrayList<>();
            for (ClassDef type : classes.values()) if (base.equals(type.getSuperclass()) && methods(type.getType()).stream().anyMatch(method -> strings(method).contains("Android.TabNavigationInterceptResult."))) candidates.addAll(methods(type.getType()));
            return unique(candidates, method -> instance(method) && method.getReturnType().equals("V")
                    && method.getParameterTypes().size()==6 && method.getParameterTypes().subList(0,5).equals(List.of(NAV,GURL,"Z","Z","Z"))
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals(method.getParameterTypes().get(5).toString())
                        && ref.getName().equals("onResult") && signature(ref,"V","Ljava/lang/Object;")));
        });
        resolve("install_result", () -> named(require("install_intercept").parameters().get(5),"onResult","V","Ljava/lang/Object;"));
    }

    private void discoverSettingsLifecycle() {
        resolve("fragment_context", () -> {
            String base=definition(EMPTY).getSuperclass();
            Method required=unique(methods(base), method -> signature(method,CONTEXT) && strings(method).stream().anyMatch(value -> value.contains("not attached to a context")));
            return referenced(required, ref -> ref.getDefiningClass().equals(base) && signature(ref,CONTEXT));
        });
        resolve("settings_screen", () -> unique(hierarchyMethods("Lorg/chromium/chrome/browser/settings/MainSettings;"), method -> instance(method) && signature(method,SCREEN)));
        for (var entry : Map.of("lifecycle_resume","onResume","lifecycle_pause","onPause","lifecycle_destroy","onDestroyView").entrySet())
            resolve(entry.getKey(), () -> unique(anchored(" did not call through to super."+entry.getValue()+"()"), method -> instance(method) && signature(method,"V")
                    && strings(method).contains("Fragment#"+entry.getValue())));
        resolveField("lifecycle_fragment", () -> {
            String owner=require("lifecycle_resume").owner();
            if (!owner.equals(require("lifecycle_pause").owner()) || !owner.equals(require("lifecycle_destroy").owner()))
                throw new IllegalStateException("Fragment lifecycle owners disagree");
            return uniqueField(fields(owner), field -> !staticField(field) && field.getType().equals(definition(EMPTY).getSuperclass()));
        });
        resolve("settings_back_activity", () -> unique(methods("Lorg/chromium/chrome/browser/settings/SettingsActivity;"), method -> instance(method)
                && signature(method, "V", definition(EMPTY).getSuperclass())
                && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/lang/ref/WeakReference;") && ref.getName().equals("<init>"))));
        resolve("settings_back_host", () -> unique(methods("Lorg/chromium/chrome/browser/settings/SettingsHostFragment;"), method -> instance(method)
                && signature(method, "V", definition(EMPTY).getSuperclass())
                && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/lang/ref/WeakReference;") && ref.getName().equals("<init>"))));
    }

    private void discoverPreferences() {
        resolve("preference_find", () -> unique(methods(definition(SCREEN).getSuperclass()), method -> instance(method) && signature(method,PREF,TEXT)));
        resolve("preference_add", () -> unique(methods(definition(SCREEN).getSuperclass()), method -> instance(method) && signature(method,"V",PREF)
                && strings(method).stream().anyMatch(value -> value.startsWith("Found duplicated key:"))));
        resolve("preference_key", () -> unique(methods(PREF), method -> signature(method,"V",STRING) && strings(method).contains("Preference does not have a key assigned.")));
        resolve("preference_summary", () -> unique(methods(PREF), method -> signature(method,"V",TEXT) && strings(method).contains("Preference already has a SummaryProvider set.")));
        resolve("preference_title", () -> unique(methods(PREF), method -> signature(method,"V",TEXT)
                && !method.getName().equals(require("preference_summary").name()) && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Landroid/text/TextUtils;") && ref.getName().equals("equals"))));
        resolveField("preference_order_value", () -> {
            Method compare=referenced(named(PREF,"compareTo","I","Ljava/lang/Object;"), ref -> ref.getDefiningClass().equals(PREF) && signature(ref,"I",PREF));
            return uniqueField(fieldReferences(compare,"iget"), field -> field.getDefiningClass().equals(PREF) && field.getType().equals("I"));
        });
        resolve("preference_order", () -> unique(methods(PREF), method -> signature(method,"V","I")
                && fieldReferences(method,"iput").stream().anyMatch(field -> fieldMatches(field,require("preference_order_value")))));
        resolveField("preference_children", () -> uniqueField(fields(definition(SCREEN).getSuperclass()), field -> !staticField(field) && field.getType().equals("Ljava/util/ArrayList;")));
        resolve("preference_extras", () -> unique(methods(PREF), method -> instance(method) && signature(method,BUNDLE)));
        resolveField("preference_fragment", () -> {
            Method getter=unique(methods(PREF), method -> instance(method) && signature(method,STRING) && !method.getName().equals("toString"));
            return uniqueField(fieldReferences(getter,"iget"), field -> field.getDefiningClass().equals(PREF) && field.getType().equals(STRING));
        });
    }

    private void discoverAppMenu() {
        resolve("menu_build", () -> unique(anchored("MobileMenuDefaultBrowserPromoShown"), method -> instance(method) && method.getParameterTypes().isEmpty() && method.getReturnType().startsWith("L")));
        resolve("menu_group", () -> referenced(implementation(require("menu_build")), ref -> ref.getDefiningClass().equals(definition(require("menu_build").owner()).getSuperclass()) && signature(ref,"I")));
        resolveField("menu_context", () -> uniqueField(hierarchyFields(require("menu_build").owner()), field -> !staticField(field) && field.getType().equals(CONTEXT)));
        resolveField("menu_items", () -> uniqueField(hierarchyFields(require("menu_build").result()), field -> !staticField(field) && field.getType().equals("Ljava/util/ArrayList;")));
        resolve("menu_template", () -> referenced(implementation(require("menu_build")), ref -> signature(ref,PROPERTY,CONTEXT,"I","I","I","I")));
        resolve("menu_builder", () -> unique(methods(require("menu_template").owner()), method -> !instance(method) && method.getParameterTypes().size()==3
                && method.getParameterTypes().get(0).toString().startsWith("L") && method.getParameterTypes().subList(1,3).equals(List.of("I","Z")) && method.getReturnType().startsWith("L")));
        resolve("menu_model", () -> unique(methods(require("menu_builder").result()), method -> instance(method) && signature(method,PROPERTY)));
        resolveField("menu_handler", () -> uniqueField(hierarchyFields(require("menu_build").owner()), field -> !staticField(field) && field.getType().equals(require("menu_builder").parameters().get(0))));
        resolveField("menu_model_values", () -> uniqueField(fields(PROPERTY), field -> !staticField(field) && field.getType().equals("Ljava/util/Map;")));
        resolveField("menu_row_model", () -> {
            Set<String> owners=new HashSet<>();
            for (MethodReference ref : references(implementation(require("menu_build")))) if (ref.getName().equals("<init>") && signature(ref,"V",PROPERTY,"I")) owners.add(ref.getDefiningClass());
            if (owners.size()!=1) throw new IllegalStateException("Menu row constructor is not unique");
            return uniqueField(fields(owners.iterator().next()), field -> !staticField(field) && field.getType().equals(PROPERTY));
        });
        for (var entry : Map.of("menu_key_id",1,"menu_key_title",2,"menu_key_description",3,"menu_key_icon",4).entrySet())
            resolveField(entry.getKey(), () -> menuKey(implementation(require("menu_template")),entry.getValue()));
        resolve("menu_set", () -> unique(methods(PROPERTY), method -> instance(method) && signature(method,"V",require("menu_key_title").result(),"Ljava/lang/Object;")));
        resolve("menu_click", () -> {
            Method base=unique(activityMethods(), method -> strings(method).contains("MobileMenuSettings") && method.getReturnType().equals("Z")
                    && method.getParameterTypes().size()==4 && method.getParameterTypes().subList(0,3).equals(List.of("I","Z",BUNDLE)));
            return unique(methods("Lorg/chromium/chrome/browser/ChromeTabbedActivity;"), method -> method.getName().equals(base.getName()) && method.getParameterTypes().equals(base.getParameterTypes()) && method.getReturnType().equals("Z"));
        });
    }

    private void discoverDownloads() {
        resolve("download_in_chrome", () -> {
            indexMethods();
            return unique(downloadDelegates, this::tabDownloadDelegate);
        });
        resolve("download_home", () -> {
            Method menu = implementation(require("menu_click"));
            if (!strings(menu).contains("MobileMenuDownloadManager"))
                throw new IllegalStateException("Download menu evidence missing");
            Method target = referenced(menu, ref -> ref.getDefiningClass().equals("Lorg/chromium/chrome/browser/download/DownloadUtils;")
                    && signature(ref, "Z", "Landroid/app/Activity;", TAB,
                            "Lorg/chromium/chrome/browser/profiles/OtrProfileId;", "I"));
            if (instance(target)) throw new IllegalStateException("Download manager must be static");
            return target;
        });
    }

    private void discoverPageInfo() {
        resolve("page_info_update", () -> unique(methods(PAGE_INFO),
                method -> instance(method) && method.getName().equals("updatePermissionDisplay") && signature(method, "V")));
        resolveField("page_info_view", () -> uniqueField(fields(PAGE_INFO),
                field -> !staticField(field) && classes.containsKey(field.getType())
                        && "Landroid/widget/FrameLayout;".equals(definition(field.getType()).getSuperclass())
                        && methods(field.getType()).stream().anyMatch(m -> strings(m).contains("Unable to find click callback for view: "))));
        resolveField("page_info_row", () -> uniqueField(fields(require("page_info_view").result()),
                field -> !staticField(field) && field.getType().equals(PAGE_INFO_ROW)));
        resolveField("page_info_contents", () -> uniqueField(fields(PAGE_INFO),
                field -> !staticField(field) && field.getType().equals(CONTENTS)));
        resolve("page_info_dismiss", () -> {
            FieldReference dialogField = uniqueField(fields(PAGE_INFO), field -> !staticField(field)
                    && classes.containsKey(field.getType())
                    && fields(field.getType()).stream().anyMatch(f -> !staticField(f) && f.getType().equals("Landroid/app/Dialog;")));
            String dialogType = dialogField.getType();
            return unique(methods(PAGE_INFO), method -> instance(method) && signature(method, "V")
                    && references(method).size() == 1
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals(dialogType) && signature(ref, "V", "Z")));
        });
        resolve("page_info_launch", () -> unique(methods(PAGE_INFO), method -> instance(method)
                && method.getReturnType().equals("V") && method.getParameterTypes().size() == 1
                && classes.containsKey(method.getParameterTypes().get(0).toString())
                && (definition(method.getParameterTypes().get(0).toString()).getAccessFlags() & 0x200) != 0
                && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/util/ArrayDeque;")
                        && ref.getName().equals("addFirst"))));
        resolve("page_info_subpage_removed", () -> {
            String iface = require("page_info_launch").parameters().get(0);
            Method onDismiss = unique(methods(PAGE_INFO), method -> instance(method)
                    && signature(method, "V", PROPERTY, "I")
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals("Ljava/util/ArrayDeque;")
                            && ref.getName().equals("removeFirst"))
                    && references(method).stream().anyMatch(ref -> ref.getDefiningClass().equals(iface)
                            && signature(ref, "V")));
            return referenced(onDismiss, ref -> ref.getDefiningClass().equals(iface) && signature(ref, "V"));
        });
        resolveField("page_info_row_icon", () -> uniqueField(fields(PAGE_INFO_ROW),
                field -> !staticField(field) && field.getType().equals("Landroid/widget/ImageView;")));
        resolveField("page_info_row_title", () -> pageInfoRowTextField(true));
        resolveField("page_info_row_subtitle", () -> pageInfoRowTextField(false));
    }

    private void discoverProfilePreferences() {
        resolve("profile_manager_regular", () -> unique(methods(PROFILE_MANAGER), method -> !instance(method)
                && signature(method, PROFILE)
                && strings(method).contains("Browser hasn't finished initialization yet!")));
        resolveField("profile_manager_initialized", () -> uniqueField(
                fieldReferences(implementation(require("profile_manager_regular")), "sget"),
                field -> field.getDefiningClass().equals(PROFILE_MANAGER) && field.getType().equals("Z")));
        resolve("user_prefs_get", () -> {
            List<Method> candidates = new ArrayList<>();
            for (ClassDef type : classes.values()) {
                for (Method method : type.getMethods()) {
                    if (!instance(method) && signature(method, PREF_SERVICE, BROWSER_CONTEXT)) candidates.add(method);
                }
            }
            return unique(candidates, method -> true);
        });
        resolve("pref_service_get_string", () -> unique(methods(PREF_SERVICE),
                method -> instance(method) && signature(method, STRING, STRING)));
        resolve("pref_service_set_string", () -> unique(methods(PREF_SERVICE),
                method -> instance(method) && signature(method, "V", STRING, STRING)));
        resolve("pref_service_get_boolean", () -> {
            Method reader = unique(methods(DO_NOT_TRACK_SETTINGS),
                    method -> strings(method).contains("enable_do_not_track"));
            return referenced(reader, ref -> ref.getDefiningClass().equals(PREF_SERVICE) && signature(ref, "Z", STRING));
        });
        resolve("pref_service_set_boolean", () -> unique(methods(PREF_SERVICE),
                method -> instance(method) && signature(method, "V", STRING, "Z")));
        resolve("pref_service_clear", () -> unique(methods(PREF_SERVICE),
                method -> instance(method) && signature(method, "V", STRING)));
    }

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
    private List<FieldReference> cachedPageInfoRowTextFields;
    private List<Method> cachedActivityMethods;
    private final List<Method> downloadDelegates = new ArrayList<>();

    // NativePageHost.downloadUrl uses only the tab. Accept a standalone delegate only
    // when its constructor merely stores arguments and downloadUrl reads only that tab.
    private boolean tabDownloadDelegate(Method method) {
        String owner = method.getDefiningClass();
        List<FieldReference> reads = fieldReferences(method, "iget");
        if (reads.isEmpty() || reads.stream().anyMatch(f -> !owner.equals(f.getDefiningClass()) || !TAB.equals(f.getType()))
                || references(method).stream().noneMatch(m -> m.getName().equals("getWebContents") && signature(m, CONTENTS))) return false;
        Method init = unique(methods(owner), m -> m.getName().equals("<init>"));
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
            Method setParams = unique(methods(PAGE_INFO_ROW), method -> instance(method)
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
    private List<Method> anchored(String text) {
        indexMethods();
        return stringIndex.getOrDefault(text, List.of());
    }
    private void indexMethods() {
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
    private static boolean plusClick(Method m) {
        return instance(m) && m.getName().equals("onClick") && signature(m, "V", "Landroid/view/View;");
    }

    private void discoverPlusButtons() {
        // The address-bar shortcut has a different click listener from the tab switcher.
        resolve("plus_address_bar", () -> {
            String creator = require("tab_creator").result();
            return unique(anchored("MobileTopToolbarOptionalButtonNewTab"), m -> plusClick(m)
                    && references(m).stream().anyMatch(r -> signature(r, creator, "Z"))
                    && references(m).stream().anyMatch(r -> creator.equals(r.getDefiningClass())
                            && signature(r, "V", "I")));
        });
        resolve("plus_toolbar", () -> unique(anchored("MobileTopToolbarNewTabButton"), m -> plusClick(m)
                && strings(m).contains("MobileToolbarStackViewNewIncognitoTab")
                && references(m).stream().anyMatch(r -> TABBED.equals(r.getDefiningClass())
                        && signature(r, require("tab_creator").result(), "Z"))));
        resolve("plus_ntp_url", () -> {
            Method launch = anchor("TabCreator.launchNtp");
            if (!strings(launch).contains("chrome-native://newtab/")) throw new IllegalStateException("Missing NTP URL");
            List<MethodReference> urls = references(launch).stream().filter(r -> signature(r, STRING, STRING))
                    .collect(java.util.stream.Collectors.toList());
            if (urls.size() != 1) throw new IllegalStateException("Ambiguous NTP resolver");
            MethodReference url = urls.get(0);
            return unique(methods(url.getDefiningClass()), m -> m.equals(url) && instance(m)
                    && m.getImplementation() != null && strings(m).contains("chrome://newtab/"));
        });
        for (boolean dialog : new boolean[]{true, false}) {
            resolve(dialog ? "plus_group_dialog" : "plus_group_strip", () -> unique(anchored("MobileNewTabOpened."),
                    m -> plusClick(m) && strings(m).contains("chrome-native://newtab/")
                    && references(m).stream().anyMatch(r -> r.getDefiningClass().equals(require("plus_ntp_url").owner())
                            && signature(r, STRING, STRING))
                    && (dialog ? strings(m).contains("TabGridDialog.Exit") : references(m).stream().anyMatch(r ->
                            TAB.equals(r.getDefiningClass()) && r.getName().equals("isIncognito") && signature(r, "Z")))));
        }
    }

    private Method homepageGetter() {
        // R8 may keep the two preference reads in separate boolean getters on HomepageManager.
        Set<Method> candidates = new LinkedHashSet<>();
        for (Method anchor : anchored("Chrome.Homepage.UseNTP")) {
            if (!instance(anchor)) continue;
            String owner = anchor.getDefiningClass();
            if (signature(anchor, GURL, "Z", "Z") && strings(anchor).contains("homepage_partner_enabled")) {
                candidates.add(anchor);
            } else if (signature(anchor, "Z")) {
                List<Method> methods = methods(owner);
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

    private void discoverStartup() {
        resolve("homepage_url", this::homepageGetter);
        resolve("homepage_manager", () -> {
            String manager = require("homepage_url").owner();
            return unique(methods(manager), method -> !instance(method) && signature(method, manager)
                    && fieldReferences(method, "sget-object").stream().anyMatch(f -> manager.equals(f.getType())));
        });
        try {
            List<Method> activity = methods(TABBED);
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
            resolved.put("startup_ntp", Member.of(decision, false));
            resolved.put("startup_selector", Member.of(selector, false));
            resolved.put("startup_private", Member.of(guard, false));
            discoverLastActiveUrl(init, decision);
        } catch (RuntimeException unavailable) {
            for (String key : List.of("startup_ntp", "startup_selector", "startup_private", "startup_orchestrator", "startup_load_state", "startup_last_url"))
                failures.put(key, "Startup decision unavailable");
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
        if (cleared.size() == 1) resolved.put("startup_last_url", Member.of(cleared.iterator().next(), false));
        else failures.put("startup_last_url", "Startup active URL unavailable");
    }

    private void discoverStartupLoad() {
        try {
            Method init = unique(methods(TABBED), method -> instance(method)
                    && strings(method).containsAll(List.of("ChromeTabbedActivity.initializeState", "no-restore-state")));
            MethodReference load = uniqueReference(references(init));
            Method method = unique(methods(load.getDefiningClass()), m -> instance(m) && m.equals(load));
            // The two restoration flags are passed on to the tab store. Only the second is regular tabs.
            if (references(method).stream().noneMatch(ref -> signature(ref, "V", "Z", "Z")))
                throw new IllegalStateException("Tab store call");
            Instruction previous = null;
            boolean afterDecision = false;
            for (Instruction ins : init.getImplementation().getInstructions()) {
                if (ins instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call) {
                    if (Member.of(call, false).equals(require("startup_ntp"))) afterDecision = true;
                    if (call.equals(load) && afterDecision && ins.getOpcode() == Opcode.INVOKE_VIRTUAL
                            && ins instanceof FiveRegisterInstruction invoke && previous instanceof TwoRegisterInstruction get
                            && previous.getOpcode() == Opcode.IGET_OBJECT && get.getRegisterA() == invoke.getRegisterC()
                            && ((ReferenceInstruction) previous).getReference() instanceof FieldReference field
                            && TABBED.equals(field.getDefiningClass())
                            && load.getDefiningClass().equals(definition(field.getType()).getSuperclass())) {
                        resolved.put("startup_orchestrator", Member.of(field, false));
                        resolved.put("startup_load_state", Member.of(load, false));
                        discoverPendingTabs(method);
                        return;
                    }
                }
                previous = ins;
            }
            throw new IllegalStateException("Startup tab orchestrator");
        } catch (RuntimeException unavailable) {
            failures.put("startup_load_state", "Startup state unavailable");
            failures.put("startup_orchestrator", "Startup state unavailable");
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
            for (ClassDef type : classes.values()) {
                if (!type.getInterfaces().contains(store.getType())) continue;
                for (Method m : type.getMethods()) if (instance(m) && signature(m, "V", "Z")
                        && strings(m).contains("LoadFirstTabState")) candidates.add(m);
            }
            Method restore = unique(candidates, m -> references(m).stream().anyMatch(ref ->
                    "Ljava/util/ArrayDeque;".equals(ref.getDefiningClass()) && "removeFirst".equals(ref.getName())));
            FieldReference queue = uniqueField(fieldReferences(restore, "iget-object"), field ->
                    "Ljava/util/ArrayDeque;".equals(field.getType()) && restore.getDefiningClass().equals(field.getDefiningClass()));
            Method restoreTab = unique(methods(restore.getDefiningClass()), m -> instance(m)
                    && m.getParameterTypes().size() == 3 && "Z".contentEquals(m.getParameterTypes().get(2))
                    && strings(m).stream().anyMatch(text -> text.startsWith("Incognito state mismatch.")));
            String details = restoreTab.getParameterTypes().get(0).toString();
            if (references(restore).stream().noneMatch(ref -> signature(ref, "V", details, "Z")))
                throw new IllegalStateException("Unknown first tab type");
            FieldReference url = uniqueField(fields(details), f -> !staticField(f) && "Ljava/lang/String;".equals(f.getType()));
            FieldReference merge = uniqueField(fields(details), f -> !staticField(f) && "Z".equals(f.getType()));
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
            resolved.put("startup_store", Member.of(store, false));
            resolved.put("startup_pending", Member.of(queue, false));
            resolved.put("startup_url", Member.of(url, false));
            resolved.put("startup_privacy", Member.of(privacy, false));
            resolved.put("startup_merge", Member.of(merge, false));
        } catch (RuntimeException unavailable) {
            for (String key : StartupTabQueue.KEYS)
                failures.put(key, "Startup tab queue unavailable");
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
    static boolean branchesOnResult(Iterator<? extends Instruction> code) {
        if (!code.hasNext() || !(code.next() instanceof OneRegisterInstruction result)
                || result.getOpcode() != Opcode.MOVE_RESULT || !code.hasNext()) return false;
        Instruction next = code.next();
        if (next.getOpcode() == Opcode.CONST_4 && next instanceof OneRegisterInstruction constant
                && constant.getRegisterA() != result.getRegisterA() && code.hasNext()) next = code.next();
        return next.getOpcode() == Opcode.IF_NEZ && next instanceof OneRegisterInstruction branch
                && branch.getRegisterA() == result.getRegisterA();
    }
    private Method anchor(String text) { return unique(anchored(text), method -> true); }
    private Method named(String owner,String name,String result,String... parameters) {
        return unique(methods(owner), method -> method.getName().equals(name) && signature(method,result,parameters));
    }
    private Method implementation(Member member) { return named(member.owner(),member.name(),member.result(),member.parameters().toArray(new String[0])); }
    private Method referenced(Method method,Predicate<MethodReference> predicate) {
        Map<String,MethodReference> matches=new HashMap<>();
        for (MethodReference ref : references(method)) if (predicate.test(ref)) matches.put(Member.of(ref,false).encode(),ref);
        if (matches.size()!=1) throw new IllegalStateException("Expected one referenced method, found "+matches.size());
        MethodReference ref=matches.values().iterator().next();
        return named(ref.getDefiningClass(),ref.getName(),ref.getReturnType(),ref.getParameterTypes().stream().map(CharSequence::toString).toArray(String[]::new));
    }
    private List<Method> hierarchyMethods(String type) {
        List<Method> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
        while (type!=null && classes.containsKey(type) && seen.add(type)) { result.addAll(methods(type)); type=definition(type).getSuperclass(); }
        return result;
    }
    private List<FieldReference> hierarchyFields(String type) {
        List<FieldReference> result=new ArrayList<>(); Set<String> seen=new HashSet<>();
        while (type!=null && classes.containsKey(type) && seen.add(type)) { result.addAll(fields(type)); type=definition(type).getSuperclass(); }
        return result;
    }
    private List<FieldReference> fields(String type) {
        List<FieldReference> result=new ArrayList<>(); for (Field field : definition(type).getFields()) result.add(field); return result;
    }
    private static boolean staticField(FieldReference field) { return field instanceof Field && ((((Field)field).getAccessFlags() & 8)!=0); }
    private static boolean fieldMatches(FieldReference field,Member member) { return field.getDefiningClass().equals(member.owner()) && field.getName().equals(member.name()) && field.getType().equals(member.result()); }
    private static FieldReference uniqueField(Collection<? extends FieldReference> fields,Predicate<FieldReference> predicate) {
        Map<String,FieldReference> found=new LinkedHashMap<>();
        for (FieldReference field : fields) if (predicate.test(field)) found.put(Member.of(field,false).encode(),field);
        if (found.size()!=1) throw new IllegalStateException("Expected one field, found "+found.size());
        return found.values().iterator().next();
    }
    private interface FieldDiscovery { FieldReference find(); }
    private void resolveField(String key, FieldDiscovery discovery) {
        resolveMember(key, () -> {
            FieldReference ref = discovery.find();
            FieldReference actual = uniqueField(fields(ref.getDefiningClass()), field ->
                    field.getName().equals(ref.getName()) && field.getType().equals(ref.getType()));
            return Member.of(actual, staticField(actual));
        });
    }

    private boolean implementsType(String type,String target) { return implementsType(type,target,new HashSet<>()); }
    private boolean implementsType(String type,String target,Set<String> seen) {
        if (target.equals(type)) return true;
        if (type==null || !seen.add(type) || !classes.containsKey(type)) return false;
        ClassDef def=definition(type);
        for (String iface : def.getInterfaces()) if (implementsType(iface,target,seen)) return true;
        return implementsType(def.getSuperclass(),target,seen);
    }
    // ChromeTabCreator.createNewTab resumes the WebContents transferred via an Intent.
    // Select the sole WebContents.()V call, never a version-specific obfuscated name.
    private Method resumeCreatedContents() {
        String creator = require("tab_creator").result();
        List<Method> candidates = new ArrayList<>();
        for (ClassDef type : classes.values()) {
            if (!type.getInterfaces().contains(creator) && !creator.equals(type.getSuperclass())
                    && !creator.equals(type.getType())) continue;
            for (Method method : type.getMethods()) {
                if (!instance(method) || !signature(method, TAB, "Lorg/chromium/content_public/browser/LoadUrlParams;",
                        STRING, "I", TAB, "I", "Landroid/content/Intent;", "Z")) continue;
                Set<String> markers = strings(method);
                if (!markers.contains("ChromeTabCreator.createNewTab") || !markers.contains("com.android.chrome.parent_intent")) continue;
                for (MethodReference ref : references(method)) {
                    if (ref.getDefiningClass().equals(CONTENTS) && signature(ref, "V")) {
                        candidates.add(unique(methods(CONTENTS), m -> instance(m) && m.getName().equals(ref.getName()) && signature(m, "V")));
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
        if (!verifiedWarmupDex) throw new IllegalStateException("Unverified navigation controller");
        String params = "Lorg/chromium/content_public/browser/LoadUrlParams;";
        Method load = unique(methods(NAVIGATION_CONTROLLER),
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

    private static List<FieldReference> fieldReferences(Method method,String opcodePrefix) {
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
    private boolean isolatedWorldCall(Method method) {
        int[] found={0};
        ChromeDexFlow.visit(method,(instruction,origins,regs) -> {
            if (!(instruction instanceof ReferenceInstruction ref) || !(ref.getReference() instanceof MethodReference call)) return;
            // Multiplexed JNI: dispatcher selector is intentionally unconstrained. Validate
            // world ID, script and callback argument positions, and that the callee is native.
            if (signature(call,"V","I","I","J","Ljava/lang/Object;","Ljava/lang/Object;") && regs.length==6
                    && Long.valueOf(4).equals(origins.get(regs[1])) && Integer.valueOf(0).equals(origins.get(regs[4])) && Integer.valueOf(1).equals(origins.get(regs[5]))) {
                Method nativeMethod=named(call.getDefiningClass(),call.getName(),call.getReturnType(),call.getParameterTypes().stream().map(CharSequence::toString).toArray(String[]::new));
                if ((nativeMethod.getAccessFlags() & 0x100)!=0) found[0]++;
            }
        });
        return found[0]==1;
    }

    private interface Discovery { Method find(); }
    private void resolve(String key, Discovery discovery) {
        resolveMember(key, () -> {
            Method method = discovery.find();
            return Member.of(method, !instance(method));
        });
    }

    private void resolveMember(String key, java.util.function.Supplier<Member> discovery) {
        try {
            resolved.put(key, discovery.get());
        } catch (RuntimeException unavailable) {
            String reason = unavailable.getMessage();
            failures.put(key, reason == null ? unavailable.getClass().getSimpleName() : reason);
        }
    }

    private Member require(String key) {
        Member result = resolved.get(key);
        if (result == null) throw new IllegalStateException("Dependency unavailable: " + key);
        return result;
    }
    private ClassDef definition(String type) {
        ClassDef value = classes.get(type);
        if (value == null) throw new IllegalStateException("Missing definition: " + type);
        return value;
    }
    private List<Method> methods(String type) {
        List<Method> result = new ArrayList<>();
        for (Method method : definition(type).getMethods()) result.add(method);
        return result;
    }
    private List<Method> activityMethods() {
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
    private static boolean instance(Method method) { return (method.getAccessFlags() & 8) == 0; }
    private static boolean signature(MethodReference method, String result, String... parameters) {
        return method.getReturnType().equals(result) && method.getParameterTypes().equals(List.of(parameters));
    }
    private static List<MethodReference> references(Method method) {
        List<MethodReference> result = new ArrayList<>();
        if (method.getImplementation() != null) for (Instruction instruction : method.getImplementation().getInstructions()) {
            if (instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof MethodReference call) result.add(call);
        }
        return result;
    }
    private static Set<String> strings(Method method) {
        Set<String> result = new HashSet<>();
        if (method.getImplementation() != null) for (Instruction instruction : method.getImplementation().getInstructions()) {
            if (instruction instanceof ReferenceInstruction ref && ref.getReference() instanceof StringReference text) result.add(text.getString());
        }
        return result;
    }
}
