// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.List;
import java.util.Set;
import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.immutable.*;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction35c;
import org.jf.dexlib2.immutable.reference.ImmutableMethodReference;
import org.junit.Test;

import static org.junit.Assert.*;

public final class ChromeDexCandidatesTest {
    private static final int STATIC = AccessFlags.STATIC.getValue();

    private static ImmutableClassDef factory(String owner, int flags) {
        var profile = new ImmutableMethodParameter(ChromeDexIndex.PROFILE, Set.of(), null);
        var method = new ImmutableMethod(owner, "create", List.of(profile), ChromeDexSearchEngines.TURL_SERVICE,
                flags | AccessFlags.NATIVE.getValue(), Set.of(), Set.of(), null);
        return new ImmutableClassDef(owner, 1, "Ljava/lang/Object;", List.of(), null, Set.of(),
                List.of(), List.of(method));
    }

    @Test public void signatureOnlyMatchIncludesNativeButRejectsAmbiguousFactories() {
        var first = factory("LA;", STATIC);
        var result = ChromeDexIndex.scanClasses(List.of(first, factory("LB;", 0)));
        assertEquals("LA;", result.members().get("turl_factory_get").owner());
        var ambiguous = ChromeDexIndex.scanClasses(List.of(first, factory("LB;", STATIC)));
        assertFalse(ambiguous.members().containsKey("turl_factory_get"));
        assertEquals("Expected one candidate, found 2", ambiguous.failures().get("turl_factory_get"));
    }

    @Test public void failedTraversalCannotTurnPartialCandidatesIntoUniqueMatches() {
        var profile = new ImmutableMethodParameter(ChromeDexIndex.PROFILE, Set.of(), null);
        var broken = new ImmutableMethod("LA;", "create", List.of(profile), ChromeDexSearchEngines.TURL_SERVICE,
                STATIC, Set.of(), Set.of(), null) {
            @Override public ImmutableMethodImplementation getImplementation() {
                throw new IllegalArgumentException("Unreadable method body");
            }
        };
        var owner = new ImmutableClassDef("LA;", 1, "Ljava/lang/Object;", List.of(), null,
                Set.of(), List.of(), List.of(broken));
        var result = ChromeDexIndex.scanClasses(List.of(owner));
        assertFalse(result.members().containsKey("turl_factory_get"));
        assertEquals("Unreadable method body", result.failures().get("turl_factory_get"));
    }

    private static ImmutableField field(String name, String type, int flags) {
        return new ImmutableField("LA;", name, type, flags, null, Set.of(), Set.of());
    }

    @Test public void mediatorWithoutCookieBridgeRequiresAllThreeInstanceFields() {
        for (int flags : List.of(0, STATIC)) {
            var fields = List.of(field("svc", ChromeDexSearchEngines.SEARCH_ENGINE_SERVICE, 0),
                    field("model", ChromeDexIndex.PROPERTY, 0), field("context", ChromeDexIndex.CONTEXT, 0),
                    field("click", ChromeDexSearchEngines.ON_CLICK, flags));
            var index = new ChromeDexIndex();
            index.classes.put("LA;", new ImmutableClassDef("LA;", 1, "Ljava/lang/Object;", List.of(),
                    null, Set.of(), fields, List.of()));
            index.indexMethods();
            assertEquals(flags == 0 ? List.of("LA;") : List.of(), index.search().statusMediators);
        }
    }

    @Test public void menuHelperAndHandlerMustForwardMatchingFlags() {
        String view = "Landroid/view/View;";
        var one = new ImmutableMethodReference("LA;", "a", List.of(view, "Z"), "Z");
        var two = new ImmutableMethodReference("LB;", "b", List.of(view, "Z", "Z"), "Z");
        var three = new ImmutableMethodReference("LC;", "c", List.of(view, "Z", "Z", "Z"), "Z");
        assertTrue(ChromeDexBottomBar.menuSignatures(one, two));
        assertTrue(ChromeDexBottomBar.menuSignatures(two, three));
        assertFalse(ChromeDexBottomBar.menuSignatures(one, three));
        assertFalse(ChromeDexBottomBar.menuSignatures(two, two));
    }

    @Test public void classCandidatesIgnoreStaticFieldsAndDoNotCountTheSameOwnerTwice() {
        for (int flags : List.of(0, STATIC)) {
            var fields = List.of(field("svc", ChromeDexSearchEngines.SEARCH_ENGINE_SERVICE, 0),
                    field("svc2", ChromeDexSearchEngines.SEARCH_ENGINE_SERVICE, 0),
                    field("controls", ChromeDexSearchEngines.COOKIE_CONTROLS, flags),
                    field("url", ChromeDexSearchEngines.TURL, flags),
                    field("bar", ChromeDexBottomBar.BOTTOM_BAR_VIEW, flags),
                    field("bar2", ChromeDexBottomBar.BOTTOM_BAR_VIEW, flags));
            var index = new ChromeDexIndex();
            index.classes.put("LA;", new ImmutableClassDef("LA;", 1, "Ljava/lang/Object;", List.of(),
                    null, Set.of(), fields, List.of()));
            index.indexMethods();
            index.indexMethods();
            int expected = flags == STATIC ? 0 : 1;
            assertEquals(expected, index.search().statusMediators.size());
            assertEquals(expected, index.search().urlOwners.size());
            assertEquals(expected, index.bottomBarOwners.size());
        }
    }

    @Test public void multipleJniInvocationsRetainOneCallerAndExcludeWrongOwnerAndStaticCaller() {
        var index = new ChromeDexIndex();
        var methods = List.of(caller("a", "LJ/N;", 0), caller("b", "LOther;", 0), caller("c", "LJ/N;", STATIC));
        index.classes.put("LA;", new ImmutableClassDef("LA;", 1, "Ljava/lang/Object;", List.of(),
                null, Set.of(), List.of(), methods));
        index.indexMethods();
        assertEquals(List.of(methods.get(0)), index.search().categoryCallers);
    }

    private static ImmutableMethod caller(String name, String owner, int flags) {
        var target = new ImmutableMethodReference(owner, "OIJ", List.of("I", "I", "J"), "Ljava/lang/Object;");
        var call = new ImmutableInstruction35c(Opcode.INVOKE_STATIC, 4, 0, 1, 2, 3, 0, target);
        var body = new ImmutableMethodImplementation(5, List.of(call, call), List.of(), List.of());
        return new ImmutableMethod("LA;", name, List.of(), "V", flags, Set.of(), Set.of(), body);
    }
}
