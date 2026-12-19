// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.immutable.*;
import org.jf.dexlib2.immutable.instruction.*;
import org.jf.dexlib2.immutable.reference.*;
import org.junit.Test;

import static io.github.chromix.host.ChromeDexIndex.*;
import static org.jf.dexlib2.Opcode.*;
import static org.junit.Assert.*;

public class ChromeDexWarmupTest {
    private static final String PARAMS = "Lorg/chromium/content_public/browser/LoadUrlParams;";
    private static final String INFO = "Lorg/chromium/chrome/browser/download/DownloadInfo;";
    private static final String OBJECT = "Ljava/lang/Object;";
    private static final String PDF = "Lorg/chromium/chrome/browser/download/DownloadController;";
    private static final String RESULT = "Lorg/chromium/content_public/browser/NavigationResult;";
    private final List<Instruction> load = new ArrayList<>();
    private final List<Instruction> pdf = new ArrayList<>();
    private final ImmutableMethod jni;

    private static ImmutableFieldReference flag(String name) {
        return new ImmutableFieldReference(PARAMS, name, "Z");
    }

    private static ImmutableMethod method(String owner, String name, int access, List<String> params, String result,
                                          int count, List<Instruction> code) {
        return new ImmutableMethod(owner, name, params.stream().map(type ->
                new ImmutableMethodParameter(type, Set.of(), null)).toList(), result, access, Set.of(), Set.of(),
                code == null ? null : new ImmutableMethodImplementation(count, code, List.of(), List.of()));
    }

    public ChromeDexWarmupTest() {
        var params = new ArrayList<>(List.of("I", "I", "I", "I", "J", "J", "J"));
        params.addAll(Collections.nCopies(10, OBJECT));
        params.addAll(Collections.nCopies(7, "Z"));
        jni = method("LRenamed;", "navigate", 0x109, params, OBJECT, 0, null);
        load.add(new ImmutableInstruction22x(MOVE_OBJECT_FROM16, 0, 28));
        int dest = 21;
        for (String name : List.of("renderer", "replace", "gesture", "clear", "pdf", "redirect")) {
            load.add(new ImmutableInstruction22c(IGET_BOOLEAN, 1, 0, flag(name)));
            load.add(new ImmutableInstruction22x(MOVE_FROM16, dest++, 1));
        }
        load.add(new ImmutableInstruction3rc(INVOKE_STATIC_RANGE, 0, 27, jni));

        var spec = new ImmutableMethodReference(GURL, "spec", List.of(), STRING);
        pdf.add(new ImmutableInstruction21c(NEW_INSTANCE, 2, new ImmutableTypeReference(PARAMS)));
        pdf.add(new ImmutableInstruction11n(CONST_4, 1, 1));
        pdf.add(new ImmutableInstruction22c(IPUT_BOOLEAN, 1, 2, flag("pdf")));
        pdf.add(new ImmutableInstruction22c(IGET_OBJECT, 0, 5, new ImmutableFieldReference(INFO, "url", GURL)));
        pdf.add(new ImmutableInstruction35c(INVOKE_VIRTUAL, 1, 0, 0, 0, 0, 0, spec));
        pdf.add(new ImmutableInstruction11x(MOVE_RESULT_OBJECT, 0));
        pdf.add(new ImmutableInstruction35c(INVOKE_INTERFACE, 1, 4, 0, 0, 0, 0,
                new ImmutableMethodReference(TAB, "getUrl", List.of(), GURL)));
        pdf.add(new ImmutableInstruction11x(MOVE_RESULT_OBJECT, 6));
        pdf.add(new ImmutableInstruction35c(INVOKE_VIRTUAL, 1, 6, 0, 0, 0, 0, spec));
        pdf.add(new ImmutableInstruction11x(MOVE_RESULT_OBJECT, 6));
        pdf.add(new ImmutableInstruction35c(INVOKE_VIRTUAL, 2, 0, 6, 0, 0, 0,
                new ImmutableMethodReference(STRING, "equals", List.of(OBJECT), "Z")));
        pdf.add(new ImmutableInstruction11x(MOVE_RESULT, 6));
        pdf.add(new ImmutableInstruction22c(IPUT_BOOLEAN, 6, 2, flag("replace")));
    }

    private ChromeDexIndex discover() {
        var index = new ChromeDexIndex();
        for (var method : List.of(jni, method(NAVIGATION_CONTROLLER, "load", 1, List.of(PARAMS), RESULT, 29, load),
                method(PDF, "onPdfDownloadStarted", 9, List.of(TAB, INFO, "Lorg/chromium/url/Origin;"), "V", 7, pdf))) {
            String owner = method.getDefiningClass();
            index.classes.put(owner, new ImmutableClassDef(owner, 1, OBJECT, List.of(), null, Set.of(),
                    List.of(), List.of(method)));
        }
        new ChromeDexNavigation(index).discoverWarmup();
        return index;
    }

    private void rejected() {
        var index = discover();
        assertFalse(index.resolved.containsKey("replace_warmup_entry"));
        assertTrue(index.failures.containsKey("replace_warmup_entry"));
    }

    @Test public void renamedNativeCallAgreesWithPdfNavigation() {
        assertEquals("replace", discover().require("replace_warmup_entry").name());
    }

    @Test public void swappingReplaceAndClearHistoryDespiteSameJniShapeIsRejected() {
        Collections.swap(load, 3, 7);
        rejected();
    }

    @Test public void clobberedJniArgumentIsRejected() {
        load.add(load.size() - 1, new ImmutableInstruction22x(MOVE_FROM16, 22, 24));
        rejected();
    }

    @Test public void wrongComparisonSourceOrOverwrittenResultIsRejected() {
        var original = pdf.set(3, new ImmutableInstruction22c(IGET_OBJECT, 0, 5,
                new ImmutableFieldReference("LOther;", "url", GURL)));
        rejected();
        pdf.set(3, original);
        pdf.add(pdf.size() - 1, new ImmutableInstruction11n(CONST_4, 6, 1));
        rejected();
    }

    @Test public void bothFlagsMustBelongToTheSameParams() {
        pdf.add(pdf.size() - 1, new ImmutableInstruction21c(NEW_INSTANCE, 2, new ImmutableTypeReference(PARAMS)));
        rejected();
    }

    @Test public void ambiguousOrMissingEvidenceIsRejected() {
        load.add(load.get(load.size() - 1));
        rejected();
        load.remove(load.size() - 1);
        pdf.add(pdf.get(pdf.size() - 1));
        rejected();
        pdf.clear();
        rejected();
    }
}
