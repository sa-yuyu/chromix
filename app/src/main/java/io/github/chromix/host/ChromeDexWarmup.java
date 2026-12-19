// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.AccessFlags;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.TypeReference;

import static io.github.chromix.host.ChromeDexIndex.*;

/** Cross-check the navigation JNI arguments against Chrome's independent PDF navigation path. */
final class ChromeDexWarmup {
    private static final String PARAMS = "Lorg/chromium/content_public/browser/LoadUrlParams;";
    private static final String INFO = "Lorg/chromium/chrome/browser/download/DownloadInfo;";
    private static final String OBJECT = "Ljava/lang/Object;";
    private enum Url { DOWNLOAD, CURRENT, EQUAL }
    private record Spec(Url url, MethodReference getter) {}

    static FieldReference replacement(ChromeDexIndex index) {
        Method load = unique(index.methods(NAVIGATION_CONTROLLER),
                m -> instance(m) && signature(m, "Lorg/chromium/content_public/browser/NavigationResult;", PARAMS));
        Method pdf = index.named("Lorg/chromium/chrome/browser/download/DownloadController;",
                "onPdfDownloadStarted", "V", TAB, INFO, "Lorg/chromium/url/Origin;");
        Method jni = index.referenced(load, ChromeDexWarmup::navigationCall);
        if (instance(jni) || !AccessFlags.NATIVE.isSet(jni.getAccessFlags())) throw new IllegalStateException();
        return replacement(load, pdf, jni);
    }

    private static FieldReference replacement(Method load, Method pdf, MethodReference jni) {
        // The last six JNI flags are renderer initiated, replace, gesture, clear history, PDF, redirect.
        List<FieldReference> flags = fieldReferences(load, "iget-boolean").stream()
                .filter(f -> PARAMS.equals(f.getDefiningClass())).collect(java.util.stream.Collectors.toList());
        if (flags.size() != 6 || new HashSet<>(flags).size() != 6) throw new IllegalStateException();
        int[] calls = {0};
        ChromeDexFlow.visit(load, (ins, values, args) ->
                ins.getOpcode() == Opcode.IGET_BOOLEAN && Integer.valueOf(0).equals(
                        values.get(((TwoRegisterInstruction) ins).getRegisterB())) ? ins.getReference() : null,
                (ins, values, args) -> {
                    if (ins.getOpcode() != Opcode.INVOKE_STATIC_RANGE || !(ins instanceof ReferenceInstruction ref)
                            || !jni.equals(ref.getReference())) return;
                    if (++calls[0] != 1 || args.length != 27) throw new IllegalStateException();
                    for (int i = 0; i < flags.size(); i++) {
                        if (!flags.get(i).equals(values.get(args[args.length - flags.size() + i])))
                            throw new IllegalStateException();
                    }
                });
        if (calls[0] != 1) throw new IllegalStateException();
        checkPdfWrites(pdf, flags.get(4), flags.get(1));
        return flags.get(1);
    }

    private static boolean navigationCall(MethodReference call) {
        var types = call.getParameterTypes();
        return OBJECT.equals(call.getReturnType()) && types.size() == 24
                && types.subList(0, 7).equals(List.of("I", "I", "I", "I", "J", "J", "J"))
                && types.subList(7, 17).equals(Collections.nCopies(10, OBJECT))
                && types.subList(17, 24).equals(Collections.nCopies(7, "Z"));
    }

    private static void checkPdfWrites(Method pdf, FieldReference isPdf, FieldReference replace) {
        Map<FieldReference, Object> writes = new HashMap<>();
        Set<Object> receivers = new HashSet<>();
        ChromeDexFlow.visit(pdf, ChromeDexWarmup::pdfSource, (ins, values, args) -> {
            if (ins.getOpcode() != Opcode.IPUT_BOOLEAN || !(ins instanceof ReferenceInstruction ref)
                    || !(ref.getReference() instanceof FieldReference field) || !PARAMS.equals(field.getDefiningClass())) return;
            var store = (TwoRegisterInstruction) ins;
            if (writes.containsKey(field)) throw new IllegalStateException();
            writes.put(field, values.get(store.getRegisterA()));
            receivers.add(values.get(store.getRegisterB()));
        });
        if (receivers.size() != 1 || !(receivers.iterator().next() instanceof ReferenceInstruction)
                || writes.size() != 2 || !Long.valueOf(1).equals(writes.get(isPdf)) || writes.get(replace) != Url.EQUAL)
            throw new IllegalStateException();
    }

    private static Object pdfSource(ReferenceInstruction ins, Map<Integer, Object> values, int[] args) {
        var ref = ins.getReference();
        if (ins.getOpcode() == Opcode.NEW_INSTANCE && ref instanceof TypeReference type
                && PARAMS.equals(type.getType())) return ins;
        if (ins.getOpcode() == Opcode.IGET_OBJECT && ref instanceof FieldReference field
                && INFO.equals(field.getDefiningClass()) && GURL.equals(field.getType())
                && Integer.valueOf(1).equals(values.get(((TwoRegisterInstruction) ins).getRegisterB()))) return Url.DOWNLOAD;
        if (!(ref instanceof MethodReference call) || args.length == 0) return null;
        Object receiver = values.get(args[0]);
        if (ins.getOpcode() == Opcode.INVOKE_INTERFACE && TAB.equals(call.getDefiningClass())
                && call.getName().equals("getUrl") && signature(call, GURL) && Integer.valueOf(0).equals(receiver))
            return Url.CURRENT;
        if (ins.getOpcode() != Opcode.INVOKE_VIRTUAL) return null;
        if (GURL.equals(call.getDefiningClass()) && signature(call, STRING)
                && (receiver == Url.DOWNLOAD || receiver == Url.CURRENT)) return new Spec((Url) receiver, call);
        if (STRING.equals(call.getDefiningClass()) && call.getName().equals("equals") && signature(call, "Z", OBJECT)
                && args.length == 2 && receiver instanceof Spec a && values.get(args[1]) instanceof Spec b
                && a.url != b.url && a.getter.equals(b.getter)) return Url.EQUAL;
        return null;
    }
}
