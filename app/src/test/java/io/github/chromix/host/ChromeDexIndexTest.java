package io.github.chromix.host;

import io.github.chromix.ui.ChromePageInfoHooks;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.immutable.ImmutableClassDef;
import org.jf.dexlib2.immutable.ImmutableField;
import org.jf.dexlib2.immutable.ImmutableMethodParameter;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.immutable.instruction.*;
import org.jf.dexlib2.immutable.reference.ImmutableFieldReference;
import org.jf.dexlib2.immutable.ImmutableMethod;
import org.jf.dexlib2.immutable.ImmutableMethodImplementation;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.jf.dexlib2.immutable.reference.ImmutableStringReference;
import org.junit.Test;

import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.Assert.*;

public class ChromeDexIndexTest {
    private static ImmutableMethod homepageFlag(String name, String key) {
        return new ImmutableMethod("LHome;", name, List.of(), "Z", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction21c(Opcode.CONST_STRING, 0, new ImmutableStringReference(key)),
                        new ImmutableInstruction11n(Opcode.CONST_4, 0, 0),
                        new ImmutableInstruction11x(Opcode.RETURN, 0)), List.of(), List.of()));
    }

    private static ImmutableMethod homepageGetter(String name, String partnerOwner) {
        var flag = new ImmutableMethodParameter("Z", Set.of(), null);
        String gurl = "Lorg/chromium/url/GURL;";
        return new ImmutableMethod("LHome;", name, List.of(flag, flag), gurl, 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(4, List.of(
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 1, 0, 0, 0, 0,
                                new ImmutableMethodReference("LHome;", "ntp", List.of(), "Z")),
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 1, 0, 0, 0, 0,
                                new ImmutableMethodReference(partnerOwner, "partner", List.of(), "Z")),
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 1, 0, 0, 0, 0,
                                new ImmutableMethodReference("LHome;", "custom", List.of(), gurl)),
                        new ImmutableInstruction11x(Opcode.MOVE_RESULT_OBJECT, 0),
                        new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)), List.of(), List.of()));
    }

    @Test public void homepageGetterChecksBothPreferenceCallsOnTheSameManager() {
        var ntp = homepageFlag("ntp", "Chrome.Homepage.UseNTP");
        var partner = homepageFlag("partner", "homepage_partner_enabled");
        var getter = homepageGetter("actual", "LHome;");
        var decoy = homepageGetter("other", "LOther;");
        var result = ChromeDexIndex.scanClasses(List.of(definition("LHome;", "Ljava/lang/Object;",
                ntp, partner, getter, decoy)));
        assertTrue(result.failures().get("homepage_url"), result.members().containsKey("homepage_url"));
        assertEquals("actual", result.members().get("homepage_url").name());
        var ambiguous = ChromeDexIndex.scanClasses(List.of(definition("LHome;", "Ljava/lang/Object;",
                ntp, partner, getter, homepageGetter("second", "LHome;"))));
        assertFalse(ambiguous.members().containsKey("homepage_url"));
    }

    private static ChromeDexIndex.Result inlineTitle(String allocated, List<String> ctorParams) {
        String supplier = "LSupplier;";
        var setter = new ImmutableMethod(supplier, "set", List.of(
                new ImmutableMethodParameter("Ljava/lang/Object;", Set.of(), null)), "V", 1, Set.of(), Set.of(), null);
        var params = ctorParams == null ? List.<ImmutableMethodParameter>of()
                : ctorParams.stream().map(t -> new ImmutableMethodParameter(t, Set.of(), null)).toList();
        var constructor = new ImmutableMethod(supplier, "<init>", params, "V", 0x10001, Set.of(), Set.of(), null);
        var code = new ImmutableMethodImplementation(3, List.of(
                new ImmutableInstruction21c(Opcode.NEW_INSTANCE, 0,
                        new org.jf.dexlib2.immutable.reference.ImmutableTypeReference(allocated)),
                new ImmutableInstruction35c(Opcode.INVOKE_DIRECT, 1, 0, 0, 0, 0, 0,
                        new ImmutableMethodReference("Ljava/lang/Object;", "<init>", List.of(), "V")),
                new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 0, 1, 0, 0, 0, setter),
                new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)), List.of(), List.of());
        var title = new ImmutableMethod(ChromeDexIndex.EMPTY, "c", List.of(), supplier, 1, Set.of(), Set.of(), code);
        return ChromeDexIndex.scanClasses(List.of(definition(ChromeDexIndex.EMPTY, "Ljava/lang/Object;", title),
                ctorParams != null ? definition(supplier, "Ljava/lang/Object;", setter, constructor)
                        : definition(supplier, "Ljava/lang/Object;", setter)));
    }

    @Test public void inlineTitleRequiresMatchingAllocationAndConstructor() {
        assertTrue(inlineTitle("LSupplier;", List.of()).members().containsKey("settings_title_inline"));
        assertTrue(inlineTitle("LSupplier;", List.of("Ljava/lang/Object;")).members().containsKey("settings_title_inline"));
        assertFalse(inlineTitle("LDecoy;", List.of()).members().containsKey("settings_title_inline"));
        assertFalse(inlineTitle("LSupplier;", null).members().containsKey("settings_title_inline"));
        assertFalse(inlineTitle("LSupplier;", List.of("I")).members().containsKey("settings_title_inline"));
    }

    private static ImmutableMethod tabGetter(String owner, String name) {
        var call = new ImmutableMethodReference(owner, "renamedModelGetter", List.of(), ChromeDexIndex.MODEL);
        var code = new ImmutableMethodImplementation(1, List.of(
                new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 0, 0, 0, 0, 0, call),
                new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)), List.of(), List.of());
        return new ImmutableMethod(owner, name, List.of(), ChromeDexIndex.TAB, 1, Set.of(), Set.of(), code);
    }
    private static ImmutableClassDef definition(String name, String parent, ImmutableMethod... methods) {
        return new ImmutableClassDef(name, 1, parent, List.of(), null, Set.of(), List.of(), List.of(methods));
    }
    @Test public void renamedActivityAndMethodResolveThroughStableSubclass() {
        var parent = definition("Lnewname;", "Landroid/app/Activity;", tabGetter("Lnewname;", "newMethod"));
        var tabbed = definition("Lorg/chromium/chrome/browser/ChromeTabbedActivity;", "Lnewname;");
        var decoy = definition("Lyh4;", "Ljava/lang/Object;", tabGetter("Lyh4;", "G2"));
        var result = ChromeDexIndex.scanClasses(List.of(parent, tabbed, decoy));
        assertEquals("Lnewname;", result.members().get("activity_tab").owner());
        assertEquals("newMethod", result.members().get("activity_tab").name());
    }
    @Test public void ambiguousActivityGetterDisablesBinding() {
        var parent = definition("Lnewname;", "Landroid/app/Activity;",
                tabGetter("Lnewname;", "first"), tabGetter("Lnewname;", "second"));
        var tabbed = definition("Lorg/chromium/chrome/browser/ChromeTabbedActivity;", "Lnewname;");
        var result = ChromeDexIndex.scanClasses(List.of(parent, tabbed));
        assertFalse(result.members().containsKey("activity_tab"));
        assertTrue(result.failures().get("activity_tab").contains("found 2"));
    }
    @Test public void matchingReturnTypeWithoutModelEvidenceIsRejected() {
        var method = new ImmutableMethod("Lnewname;", "getActivityTab", List.of(), ChromeDexIndex.TAB,
                1, Set.of(), Set.of(), null);
        var parent = definition("Lnewname;", "Landroid/app/Activity;", method);
        var tabbed = definition("Lorg/chromium/chrome/browser/ChromeTabbedActivity;", "Lnewname;");
        assertFalse(ChromeDexIndex.scanClasses(List.of(parent, tabbed)).members().containsKey("activity_tab"));
    }
    @Test public void fingerprintChangesWhenSameLengthApkBytesChange() throws Exception {
        var apk = Files.createTempFile("chrome-host", ".apk");
        try {
            Files.write(apk, new byte[]{1, 2, 3});
            String first = HookCache.fingerprint(List.of(apk.toFile()));
            Files.write(apk, new byte[]{1, 2, 4});
            assertNotEquals(first, HookCache.fingerprint(List.of(apk.toFile())));
        } finally { Files.deleteIfExists(apk); }
    }
    private static ImmutableMethod stores(List<String> types, int registers, Instruction... code) {
        return new ImmutableMethod("Lrenamed;", "changed", types.stream()
                .map(type -> new ImmutableMethodParameter(type, Set.of(), null)).toList(), "V",
                1, Set.of(), Set.of(), new ImmutableMethodImplementation(registers, List.of(code), List.of(), List.of()));
    }
    private static ImmutableFieldReference flag(String name) {
        return new ImmutableFieldReference("Lrenamed;", name, "Z");
    }
    private static ImmutableMethod predicate(String name, String field, int value, int offset) {
        String owner = ChromeDexIndex.SUGGESTION;
        return new ImmutableMethod(owner, name, List.of(), "Z", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction22c(Opcode.IGET, 1, 1, new ImmutableFieldReference(owner, field, "I")),
                        new ImmutableInstruction11n(Opcode.CONST_4, 0, value),
                        new ImmutableInstruction22t(Opcode.IF_NE, 1, 0, offset),
                        new ImmutableInstruction11n(Opcode.CONST_4, 1, 1),
                        new ImmutableInstruction10t(Opcode.GOTO, 2),
                        new ImmutableInstruction11n(Opcode.CONST_4, 1, 0),
                        new ImmutableInstruction11x(Opcode.RETURN, 1)), List.of(), List.of()));
    }
    private static ChromeDexIndex.Result shortcuts(boolean staticCallback, ImmutableMethod... predicates) {
        String owner = ChromeDexIndex.SUGGESTION;
        String bridge = ChromeDexIndex.MOST_VISITED;
        var args = List.of("Ljava/lang/String;", "Lorg/chromium/url/GURL;", "I", "I", "I").stream()
                .map(type -> new ImmutableMethodParameter(type, Set.of(), null)).toList();
        var source = new ImmutableField(owner, "renamed", "I", 17, null, Set.of(), Set.of());
        var title = new ImmutableField(owner, "decoy", "I", 17, null, Set.of(), Set.of());
        var ctor = new ImmutableMethod(owner, "<init>", args, "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(6, List.of(
                        new ImmutableInstruction22c(Opcode.IPUT, 3, 0, title),
                        new ImmutableInstruction22c(Opcode.IPUT, 4, 0, source),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var factory = new ImmutableMethod(bridge, "makeSiteSuggestion", args, owner, 10, Set.of(), Set.of(),
                new ImmutableMethodImplementation(6, List.of(
                        new ImmutableInstruction3rc(Opcode.INVOKE_DIRECT_RANGE, 0, 6, ctor),
                        new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)), List.of(), List.of()));
        var callback = new ImmutableMethod(bridge, "onURLsAvailable",
                List.of(new ImmutableMethodParameter("Z", Set.of(), null),
                        new ImmutableMethodParameter("Ljava/util/List;", Set.of(), null)),
                "V", staticCallback ? 10 : 2, Set.of(), Set.of(),
                new ImmutableMethodImplementation(3, List.of(new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        List.of(), List.of()));
        var methods = new java.util.ArrayList<>(List.of(predicates));
        methods.add(ctor);
        methods.add(predicate("aiMode", "renamed", 7, 4));
        var suggestion = new ImmutableClassDef(owner, 1, "Ljava/lang/Object;", List.of(), null,
                Set.of(), List.of(source, title), methods);
        return ChromeDexIndex.scanClasses(List.of(suggestion,
                definition(bridge, "Ljava/lang/Object;", factory, callback)));
    }
    @Test public void shortcutsRequireSourceParameterAndUniqueEqualityPredicate() {
        var manual = predicate("changed", "renamed", 3, 4);
        var result = shortcuts(false, manual);
        assertEquals("onURLsAvailable", result.members().get("ntp_urls_available").name());
        assertEquals("renamed", result.members().get("ntp_suggestion_source").name());
        assertFalse(shortcuts(true, manual).members().containsKey("ntp_urls_available"));
        for (var invalid : List.of(shortcuts(false), shortcuts(true, manual),
                shortcuts(false, predicate("wrongField", "decoy", 3, 4)),
                shortcuts(false, predicate("wrongBranch", "renamed", 3, 5)),
                shortcuts(false, manual, predicate("duplicate", "renamed", 3, 4)))) {
            assertFalse(invalid.members().containsKey("ntp_suggestion_source"));
            assertTrue(invalid.failures().containsKey("ntp_suggestion_source"));
        }
    }
    @Test public void wideParameterAndRegisterMovesPreserveFieldIdentity() {
        // locals v0/v1; this v2; long v3/v4; boolean v5. Field and method names are arbitrary.
        var method = stores(List.of("J", "Z"), 6,
                new ImmutableInstruction12x(Opcode.MOVE_OBJECT, 0, 2),
                new ImmutableInstruction12x(Opcode.MOVE, 1, 5),
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 1, 0, flag("newFlag")),
                new ImmutableInstruction10x(Opcode.RETURN_VOID));
        assertEquals("newFlag", ChromeDexIndex.parameterStore(method, 1).getName());
    }
    @Test public void overwrittenParameterIsNotMistakenForStoredArgument() {
        var method = stores(List.of("Z"), 2,
                new ImmutableInstruction11n(Opcode.CONST_4, 1, 1),
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 1, 0, flag("decoy")),
                new ImmutableInstruction10x(Opcode.RETURN_VOID));
        assertThrows(IllegalStateException.class, () -> ChromeDexIndex.parameterStore(method, 0));
    }
    @Test public void conflictingBranchOriginsAreRejectedAfterConvergence() {
        // One branch copies p0; the other replaces it with a constant before the shared store.
        var method = stores(List.of("Z"), 3,
                new ImmutableInstruction21t(Opcode.IF_EQZ, 2, 4),
                new ImmutableInstruction12x(Opcode.MOVE, 0, 2),
                new ImmutableInstruction10t(Opcode.GOTO, 2),
                new ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 0, 1, flag("mixed")),
                new ImmutableInstruction10x(Opcode.RETURN_VOID));
        assertThrows(IllegalStateException.class, () -> ChromeDexIndex.parameterStore(method, 0));
    }
    @Test public void unreachableStoreDoesNotCreateCandidate() {
        var method = stores(List.of("Z"), 2,
                new ImmutableInstruction10t(Opcode.GOTO, 3),
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 1, 0, flag("unreachable")),
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 1, 0, flag("actual")),
                new ImmutableInstruction10x(Opcode.RETURN_VOID));
        assertEquals("actual", ChromeDexIndex.parameterStore(method, 0).getName());
    }
    @Test public void multipleFieldsReceivingArgumentAreAmbiguous() {
        var method = stores(List.of("Z"), 2,
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 1, 0, flag("first")),
                new ImmutableInstruction22c(Opcode.IPUT_BOOLEAN, 1, 0, flag("second")),
                new ImmutableInstruction10x(Opcode.RETURN_VOID));
        assertThrows(IllegalStateException.class, () -> ChromeDexIndex.parameterStore(method, 0));
    }
    @Test public void ambiguousUrlStorageHasNoOldNameFallback() {
        String type = "Lorg/chromium/url/GURL;";
        var first = new ImmutableField(type, "a", "Ljava/lang/String;", 1, null, Set.of(), Set.of());
        var second = new ImmutableField(type, "renamed", "Ljava/lang/String;", 1, null, Set.of(), Set.of());
        var definition = new ImmutableClassDef(type, 1, "Ljava/lang/Object;", List.of(), null,
                Set.of(), List.of(first, second), List.of());
        assertFalse(ChromeDexIndex.scanClasses(List.of(definition)).members().containsKey("url_spec"));
    }
    @Test public void fieldCacheDescriptorRetainsKindTypeAndStaticFlag() {
        var field = ChromeDexIndex.Member.of(flag("changedName"), true);
        var decoded = ChromeDexIndex.Member.decode(field.encode());
        assertEquals(field, decoded);
        assertTrue(decoded.isField());
        assertTrue(decoded.isStatic());
    }

    private static ChromeDexIndex.Result downloadMenu(boolean anchor, boolean ambiguous, boolean staticTarget) {
        String tabbed = "Lorg/chromium/chrome/browser/ChromeTabbedActivity;";
        String owner = "Lorg/chromium/chrome/browser/download/DownloadUtils;";
        List<String> menuParameters = List.of("I", "Z", "Landroid/os/Bundle;", "LrenamedSource;");
        List<String> homeParameters = List.of("Landroid/app/Activity;", ChromeDexIndex.TAB,
                "Lorg/chromium/chrome/browser/profiles/OtrProfileId;", "I");
        var parent = new ImmutableMethod("LrenamedActivity;", "renamedMenu", menuParameters.stream()
                .map(type -> new ImmutableMethodParameter(type, Set.of(), null)).toList(), "Z", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(6, List.of(
                        new ImmutableInstruction21c(Opcode.CONST_STRING, 0, new ImmutableStringReference("MobileMenuSettings")),
                        new ImmutableInstruction11n(Opcode.CONST_4, 0, 1),
                        new ImmutableInstruction11x(Opcode.RETURN, 0)), List.of(), List.of()));
        var body = new java.util.ArrayList<Instruction>();
        body.add(new ImmutableInstruction21c(Opcode.CONST_STRING, 0,
                new ImmutableStringReference(anchor ? "MobileMenuDownloadManager" : "UnrelatedAction")));
        body.add(new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 4, 1, 2, 3, 4, 0,
                new ImmutableMethodReference(owner, "renamedDownloadHome", homeParameters, "Z")));
        if (ambiguous) body.add(new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 4, 1, 2, 3, 4, 0,
                new ImmutableMethodReference(owner, "anotherDownloadHome", homeParameters, "Z")));
        body.add(new ImmutableInstruction11n(Opcode.CONST_4, 0, 1));
        body.add(new ImmutableInstruction11x(Opcode.RETURN, 0));
        var menu = new ImmutableMethod(tabbed, parent.getName(), parent.getParameters(), "Z", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(10, body, List.of(), List.of()));
        var home = new ImmutableMethod(owner, "renamedDownloadHome", homeParameters.stream()
                .map(type -> new ImmutableMethodParameter(type, Set.of(), null)).toList(), "Z",
                staticTarget ? 9 : 1, Set.of(), Set.of(), null);
        var second = new ImmutableMethod(owner, "anotherDownloadHome", home.getParameters(), "Z", 9, Set.of(), Set.of(), null);
        return ChromeDexIndex.scanClasses(List.of(definition("LrenamedActivity;", "Landroid/app/Activity;", parent),
                definition(tabbed, "LrenamedActivity;", menu), definition(owner, "Ljava/lang/Object;", home, second)));
    }
    @Test public void downloadHomeFollowsMenuReferenceDespiteRenamedMethod() {
        var result = downloadMenu(true, false, true);
        assertEquals("renamedDownloadHome", result.members().get("download_home").name());
        assertTrue(result.members().get("download_home").isStatic());
    }
    @Test public void downloadHomeRequiresMenuEvidence() {
        var result = downloadMenu(false, false, true);
        assertFalse(result.members().containsKey("download_home"));
        assertTrue(result.failures().get("download_home").contains("evidence"));
    }
    @Test public void ambiguousDownloadHomeDoesNotGuess() {
        var result = downloadMenu(true, true, true);
        assertFalse(result.members().containsKey("download_home"));
        assertTrue(result.failures().get("download_home").contains("found 2"));
    }
    @Test public void downloadHomeRejectsChangedInstanceContract() {
        assertFalse(downloadMenu(true, false, false).members().containsKey("download_home"));
    }

    @Test public void pageInfoBindingsResolveObfuscatedViewDialogAndDismiss() {
        String pic = ChromeDexIndex.PAGE_INFO;
        String viewType = "LrenamedView;";
        String dialogType = "LrenamedDialog;";
        String subpageIface = "LrenamedSubpage;";
        var onClick = new ImmutableMethod(viewType, "onClick",
                List.of(new ImmutableMethodParameter("Landroid/view/View;", Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction21c(Opcode.CONST_STRING, 0,
                                new ImmutableStringReference("Unable to find click callback for view: ")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var viewDef = new ImmutableClassDef(viewType, 1, "Landroid/widget/FrameLayout;",
                List.of("Landroid/view/View$OnClickListener;"), null, Set.of(),
                List.of(new ImmutableField(viewType, "rowField", ChromeDexIndex.PAGE_INFO_ROW, 1, null, Set.of(), Set.of())),
                List.of(onClick));
        var dialogDismiss = new ImmutableMethod(dialogType, "closeDialog",
                List.of(new ImmutableMethodParameter("Z", Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        List.of(), List.of()));
        var dialogDef = new ImmutableClassDef(dialogType, 1, "Ljava/lang/Object;", List.of(), null, Set.of(),
                List.of(new ImmutableField(dialogType, "dlg", "Landroid/app/Dialog;", 1, null, Set.of(), Set.of())),
                List.of(dialogDismiss));
        var subpageDef = new ImmutableClassDef(subpageIface, 0x0601, "Ljava/lang/Object;", List.of(), null, Set.of(),
                List.of(), List.of(
                        new ImmutableMethod(subpageIface, "titleFn", List.of(), "Ljava/lang/String;", 0x0401, Set.of(), Set.of(), null),
                        new ImmutableMethod(subpageIface, "viewFn", List.of(), "Landroid/view/View;", 0x0401, Set.of(), Set.of(), null),
                        new ImmutableMethod(subpageIface, "removedFn", List.of(), "V", 0x0401, Set.of(), Set.of(), null)));
        var update = new ImmutableMethod(pic, "updatePermissionDisplay", List.of(), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(1, List.of(new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        List.of(), List.of()));
        var dismiss = new ImmutableMethod(pic, "dismissMe", List.of(), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference(dialogType, "closeDialog", List.of("Z"), "V")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var launch = new ImmutableMethod(pic, "launchSub",
                List.of(new ImmutableMethodParameter(subpageIface, Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference("Ljava/util/ArrayDeque;", "addFirst", List.of("Ljava/lang/Object;"), "V")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var onDismiss = new ImmutableMethod(pic, "onDismiss",
                List.of(new ImmutableMethodParameter("Lorg/chromium/ui/modelutil/PropertyModel;", Set.of(), null),
                        new ImmutableMethodParameter("I", Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(3, List.of(
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 1, 0, 0, 0, 0, 0,
                                new ImmutableMethodReference("Ljava/util/ArrayDeque;", "removeFirst", List.of(), "Ljava/lang/Object;")),
                        new ImmutableInstruction35c(Opcode.INVOKE_INTERFACE, 1, 0, 0, 0, 0, 0,
                                new ImmutableMethodReference(subpageIface, "removedFn", List.of(), "V")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var picDef = new ImmutableClassDef(pic, 1, "Ljava/lang/Object;", List.of(), null, Set.of(),
                List.of(new ImmutableField(pic, "v", viewType, 1, null, Set.of(), Set.of()),
                        new ImmutableField(pic, "d", dialogType, 1, null, Set.of(), Set.of()),
                        new ImmutableField(pic, "wc", ChromeDexIndex.CONTENTS, 1, null, Set.of(), Set.of())),
                List.of(update, dismiss, launch, onDismiss));

        var rowSetParams = new ImmutableMethod(ChromeDexIndex.PAGE_INFO_ROW, "applyParams",
                List.of(new ImmutableMethodParameter("LrenamedParams;", Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(3, List.of(
                        new ImmutableInstruction22c(Opcode.IGET_OBJECT, 0, 1,
                                new ImmutableFieldReference(ChromeDexIndex.PAGE_INFO_ROW, "titleView", "Landroid/widget/TextView;")),
                        new ImmutableInstruction22c(Opcode.IGET_OBJECT, 0, 1,
                                new ImmutableFieldReference(ChromeDexIndex.PAGE_INFO_ROW, "subView", "Landroid/widget/TextView;")),
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference("Landroid/widget/TextView;", "setSingleLine", List.of("Z"), "V")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var rowDef = new ImmutableClassDef(ChromeDexIndex.PAGE_INFO_ROW, 1, "Landroid/widget/FrameLayout;",
                List.of(), null, Set.of(),
                List.of(new ImmutableField(ChromeDexIndex.PAGE_INFO_ROW, "iconView", "Landroid/widget/ImageView;", 1, null, Set.of(), Set.of()),
                        new ImmutableField(ChromeDexIndex.PAGE_INFO_ROW, "titleView", "Landroid/widget/TextView;", 1, null, Set.of(), Set.of()),
                        new ImmutableField(ChromeDexIndex.PAGE_INFO_ROW, "subView", "Landroid/widget/TextView;", 1, null, Set.of(), Set.of())),
                List.of(rowSetParams));

        var result = ChromeDexIndex.scanClasses(List.of(viewDef, dialogDef, subpageDef, picDef, rowDef));
        assertEquals("updatePermissionDisplay", result.members().get("page_info_update").name());
        assertEquals("v", result.members().get("page_info_view").name());
        assertEquals("rowField", result.members().get("page_info_row").name());
        assertEquals("wc", result.members().get("page_info_contents").name());
        assertEquals("dismissMe", result.members().get("page_info_dismiss").name());
        assertEquals("launchSub", result.members().get("page_info_launch").name());
        assertEquals("removedFn", result.members().get("page_info_subpage_removed").name());
        assertEquals("iconView", result.members().get("page_info_row_icon").name());
        assertEquals("titleView", result.members().get("page_info_row_title").name());
        assertEquals("subView", result.members().get("page_info_row_subtitle").name());
        assertEquals(io.github.chromix.R.string.matches_label + "2", ChromePageInfoHooks.scriptSummary(String::valueOf, true, true, 2).subtitle());

        assertEquals(ChromePageInfoHooks.Tone.ACCENT, ChromePageInfoHooks.scriptSummary(String::valueOf, true, true, 2).tone());
        assertEquals(io.github.chromix.R.string.matches_label + "2", ChromePageInfoHooks.scriptSummary(String::valueOf, true, true, 2).badge());
        assertEquals(String.valueOf(io.github.chromix.R.string.paused_on_this_site), ChromePageInfoHooks.scriptSummary(String::valueOf, true, false, 2).subtitle());
        assertEquals(ChromePageInfoHooks.Tone.WARNING, ChromePageInfoHooks.scriptSummary(String::valueOf, true, false, 2).tone());
        assertEquals(ChromePageInfoHooks.Tone.MUTED, ChromePageInfoHooks.scriptSummary(String::valueOf, true, true, 0).tone());
        assertEquals(io.github.chromix.R.string.blocked + "14", ChromePageInfoHooks.adblockSummary(String::valueOf, true, true, "正在过滤", "14").badge());
        assertEquals(ChromePageInfoHooks.Tone.SUCCESS, ChromePageInfoHooks.adblockSummary(String::valueOf, true, true, "正在过滤", "14").tone());
        assertEquals(String.valueOf(io.github.chromix.R.string.site_allowed), ChromePageInfoHooks.adblockSummary(String::valueOf, true, false, "本站已暂停", "0").subtitle());
        assertEquals(ChromePageInfoHooks.Tone.WARNING, ChromePageInfoHooks.adblockSummary(String::valueOf, true, false, "本站已暂停", "0").tone());
    }

    @Test public void nativePrefServiceBindingsResolveDespiteObfuscatedNames() {
        String pm = ChromeDexIndex.PROFILE_MANAGER;
        String pref = ChromeDexIndex.PREF_SERVICE;
        var initField = new ImmutableField(pm, "renamedInitFlag", "Z", 9, null, Set.of(), Set.of());
        var regularProfile = new ImmutableMethod(pm, "renamedGetRegular", List.of(), ChromeDexIndex.PROFILE,
                9, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction21c(Opcode.SGET_BOOLEAN, 0,
                                new ImmutableFieldReference(pm, "renamedInitFlag", "Z")),
                        new ImmutableInstruction21c(Opcode.CONST_STRING, 1,
                                new ImmutableStringReference("Browser hasn't finished initialization yet!")),
                        new ImmutableInstruction11x(Opcode.RETURN_OBJECT, 0)), List.of(), List.of()));
        var pmDef = new ImmutableClassDef(pm, 1, "Ljava/lang/Object;", List.of(), null, Set.of(),
                List.of(initField), List.of(regularProfile));

        var userPrefsGet = new ImmutableMethod("LobfUserPrefs;", "x",
                List.of(new ImmutableMethodParameter(ChromeDexIndex.BROWSER_CONTEXT, Set.of(), null)),
                pref, 9, Set.of(), Set.of(), null);
        var userPrefsDef = definition("LobfUserPrefs;", "Ljava/lang/Object;", userPrefsGet);

        var clearPref = new ImmutableMethod(pref, "m1",
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null)), "V",
                17, Set.of(), Set.of(), null);
        var getString = new ImmutableMethod(pref, "m2",
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null)), "Ljava/lang/String;",
                17, Set.of(), Set.of(), null);
        var setString = new ImmutableMethod(pref, "m3",
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null),
                        new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null)), "V",
                17, Set.of(), Set.of(), null);
        var getBoolean = new ImmutableMethod(pref, "m4",
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null)), "Z",
                17, Set.of(), Set.of(), null);
        var isManaged = new ImmutableMethod(pref, "m5",
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null)), "Z",
                17, Set.of(), Set.of(), null);
        var setBoolean = new ImmutableMethod(pref, "m6",
                List.of(new ImmutableMethodParameter("Ljava/lang/String;", Set.of(), null),
                        new ImmutableMethodParameter("Z", Set.of(), null)), "V",
                17, Set.of(), Set.of(), null);
        var prefDef = definition(pref, "Ljava/lang/Object;", clearPref, getString, setString, getBoolean, isManaged, setBoolean);

        var dntReader = new ImmutableMethod(ChromeDexIndex.DO_NOT_TRACK_SETTINGS, "onCreatePrefs",
                List.of(), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction21c(Opcode.CONST_STRING, 1,
                                new ImmutableStringReference("enable_do_not_track")),
                        new ImmutableInstruction35c(Opcode.INVOKE_VIRTUAL, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference(pref, "m4", List.of("Ljava/lang/String;"), "Z")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var dntDef = definition(ChromeDexIndex.DO_NOT_TRACK_SETTINGS, "Ljava/lang/Object;", dntReader);

        var result = ChromeDexIndex.scanClasses(List.of(pmDef, userPrefsDef, prefDef, dntDef));
        assertEquals("renamedGetRegular", result.members().get("profile_manager_regular").name());
        assertTrue(result.members().get("profile_manager_regular").isStatic());
        assertEquals("renamedInitFlag", result.members().get("profile_manager_initialized").name());
        assertTrue(result.members().get("profile_manager_initialized").isField());
        assertTrue(result.members().get("profile_manager_initialized").isStatic());
        assertEquals("LobfUserPrefs;", result.members().get("user_prefs_get").owner());
        assertEquals("x", result.members().get("user_prefs_get").name());
        assertEquals("m2", result.members().get("pref_service_get_string").name());
        assertEquals("m3", result.members().get("pref_service_set_string").name());
        assertEquals("m4", result.members().get("pref_service_get_boolean").name());
        assertEquals("m6", result.members().get("pref_service_set_boolean").name());
        assertEquals("m1", result.members().get("pref_service_clear").name());
    }

    @Test public void ambiguousUserPrefsGetterIsRejected() {
        var first = new ImmutableMethod("La;", "g",
                List.of(new ImmutableMethodParameter(ChromeDexIndex.BROWSER_CONTEXT, Set.of(), null)),
                ChromeDexIndex.PREF_SERVICE, 9, Set.of(), Set.of(), null);
        var second = new ImmutableMethod("Lb;", "h",
                List.of(new ImmutableMethodParameter(ChromeDexIndex.BROWSER_CONTEXT, Set.of(), null)),
                ChromeDexIndex.PREF_SERVICE, 9, Set.of(), Set.of(), null);
        var result = ChromeDexIndex.scanClasses(List.of(
                definition("La;", "Ljava/lang/Object;", first),
                definition("Lb;", "Ljava/lang/Object;", second)));
        assertFalse(result.members().containsKey("user_prefs_get"));
        assertTrue(result.failures().get("user_prefs_get").contains("found 2"));
    }

    @Test public void settingsBackMethodRequiresWeakReferenceTracking() {
        String fragBase = "Landroidx/fragment/app/Fragment;";
        var emptyDef = definition(ChromeDexIndex.EMPTY, fragBase);
        var decoy = new ImmutableMethod("Lorg/chromium/chrome/browser/settings/SettingsActivity;", "decoy",
                List.of(new ImmutableMethodParameter(fragBase, Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(new ImmutableInstruction10x(Opcode.RETURN_VOID)),
                        List.of(), List.of()));
        var actual = new ImmutableMethod("Lorg/chromium/chrome/browser/settings/SettingsActivity;", "c",
                List.of(new ImmutableMethodParameter(fragBase, Set.of(), null)), "V", 1, Set.of(), Set.of(),
                new ImmutableMethodImplementation(2, List.of(
                        new ImmutableInstruction35c(Opcode.INVOKE_DIRECT, 2, 0, 1, 0, 0, 0,
                                new ImmutableMethodReference("Ljava/lang/ref/WeakReference;", "<init>",
                                        List.of("Ljava/lang/Object;"), "V")),
                        new ImmutableInstruction10x(Opcode.RETURN_VOID)), List.of(), List.of()));
        var activityDef = definition("Lorg/chromium/chrome/browser/settings/SettingsActivity;",
                "Landroid/app/Activity;", decoy, actual);
        var result = ChromeDexIndex.scanClasses(List.of(emptyDef, activityDef));
        assertEquals("c", result.members().get("settings_back_activity").name());
    }

    @Test public void independentPageInfoIsResolvedOnlyInTheScanThatContainsIt() {
        String owner = ChromeDexIndex.PAGE_INFO;
        var update = new ImmutableMethod(owner, "updatePermissionDisplay", List.of(), "V",
                1, Set.of(), Set.of(), null);
        var result = ChromeDexIndex.scanClasses(List.of(definition(owner, "Ljava/lang/Object;", update)));
        assertTrue(result.members().containsKey("page_info_update"));
        assertTrue(result.failures().containsKey("menu_click"));
        assertTrue(result.failures().get("download_home").contains("menu_click"));
        for (String key : ChromeDexIndex.KEYS) {
            assertTrue(key, result.members().containsKey(key) ^ result.failures().containsKey(key));
        }
        var members = Map.copyOf(result.members());
        var failures = Map.copyOf(result.failures());
        var empty = ChromeDexIndex.scanClasses(List.of());
        assertTrue(empty.members().isEmpty());
        assertEquals(Set.of(ChromeDexIndex.KEYS), empty.failures().keySet());
        assertTrue(empty.failures().values().stream().allMatch(reason -> !reason.isBlank()));
        assertEquals(members, result.members());
        assertEquals(failures, result.failures());
    }
}
