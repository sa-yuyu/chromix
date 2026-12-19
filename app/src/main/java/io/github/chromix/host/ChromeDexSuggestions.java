// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.chromix.host;

import java.util.*;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.iface.ClassDef;
import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.FiveRegisterInstruction;
import org.jf.dexlib2.iface.instruction.Instruction;
import org.jf.dexlib2.iface.instruction.OffsetInstruction;
import org.jf.dexlib2.iface.instruction.OneRegisterInstruction;
import org.jf.dexlib2.iface.instruction.ReferenceInstruction;
import org.jf.dexlib2.iface.instruction.TwoRegisterInstruction;
import org.jf.dexlib2.iface.instruction.formats.Instruction11n;
import org.jf.dexlib2.iface.instruction.formats.Instruction22c;
import org.jf.dexlib2.iface.instruction.formats.Instruction22t;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;
import org.jf.dexlib2.iface.reference.StringReference;
import static io.github.chromix.host.ChromeDexIndex.*;

final class ChromeDexSuggestions {
    private final ChromeDexIndex index;

    ChromeDexSuggestions(ChromeDexIndex index) {
        this.index = index;
    }

    void discoverNtpShortcuts() {
        index.resolve("ntp_urls_available", () -> unique(index.methods(MOST_VISITED), method ->
                instance(method) && method.getName().equals("onURLsAvailable")
                        && signature(method, "V", "Z", LIST) && method.getImplementation() != null));
        index.resolveField("ntp_suggestion_source", () -> {
            index.require("ntp_urls_available");
            String[] args = {STRING, GURL, "I", "I", "I"};
            Method factory = unique(index.methods(MOST_VISITED), method -> !instance(method)
                    && method.getName().equals("makeSiteSuggestion") && signature(method, SUGGESTION, args));
            Method constructor = unique(index.methods(SUGGESTION), method -> instance(method)
                    && method.getName().equals("<init>") && signature(method, "V", args));
            if (!references(factory).contains(constructor)) throw new IllegalStateException("Missing suggestion constructor");
            // title, url, titleSource, source, section. The adjacent ints must never substitute for source.
            FieldReference source = parameterStore(constructor, 3);
            unique(index.methods(SUGGESTION), method -> customLinkPredicate(method, source));
            return uniqueField(index.fields(SUGGESTION), field -> !staticField(field) && source.equals(field));
        });
        index.resolve("ntp_under_limit", () -> {
            index.indexMethods();
            var source = index.require("ntp_suggestion_source");
            FieldReference field = uniqueField(index.fields(SUGGESTION), f -> f.getName().equals(source.name()));
            Method predicate = unique(index.methods(SUGGESTION), m -> customLinkPredicate(m, field));
            return unique(index.tileLimitCandidates, m -> underLimit(m, predicate));
        });
        index.resolve("ntp_reorder", () -> {
            Method drag = index.anchor("Suggestions.Drag.ReorderItem");
            if (!drag.equals(index.anchor("Suggestions.Keyboard.ReorderItem")) || !instance(drag)
                    || !signature(drag, "V", "I", SUGGESTION, SUGGESTION))
                throw new IllegalStateException("Unknown tile reordering");
            return drag;
        });
        index.resolve("ntp_touch", () -> index.named(index.require("ntp_reorder").owner(),
                "onTouch", "Z", "Landroid/view/View;", "Landroid/view/MotionEvent;"));
        index.resolve("ntp_draggable", () -> index.referenced(index.implementation(index.require("ntp_touch")),
                ref -> ref.getDefiningClass().equals("Lorg/chromium/chrome/browser/suggestions/tile/SuggestionsTileView;")
                        && signature(ref, "Z")));
        index.resolveField("ntp_view_suggestion", () -> uniqueField(index.fields(index.require("ntp_draggable").owner()),
                field -> !staticField(field) && field.getType().equals(SUGGESTION)));
    }

    private static boolean underLimit(Method method, Method predicate) {
        if (!references(method).contains(predicate)) return false;
        var code = new ArrayList<Instruction>();
        method.getImplementation().getInstructions().forEach(code::add);
        return code.size() == 20 && code.get(10).getOpcode() == Opcode.IGET_OBJECT
                && code.get(11) instanceof ReferenceInstruction call && predicate.equals(call.getReference())
                && code.get(13).getOpcode() == Opcode.IF_EQZ
                && code.get(14) instanceof org.jf.dexlib2.iface.instruction.formats.Instruction22b add
                && add.getOpcode() == Opcode.ADD_INT_LIT8 && add.getNarrowLiteral() == 1
                && add.getRegisterA() == add.getRegisterB() && code.get(15).getOpcode() == Opcode.GOTO
                && code.get(16) instanceof org.jf.dexlib2.iface.instruction.formats.Instruction21s limit
                && limit.getNarrowLiteral() == 8 && code.get(17) instanceof Instruction22t test
                && test.getOpcode() == Opcode.IF_GE && test.getRegisterA() == add.getRegisterA()
                && test.getRegisterB() == limit.getRegisterA() && code.get(19).getOpcode() == Opcode.RETURN;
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
    void discoverOmnibox() {
        index.resolve("omnibox_show", () -> index.referenced(index.named(
                "Lorg/chromium/chrome/browser/omnibox/suggestions/AutocompleteController;",
                "onSuggestionsReceived", "V", RESULT, "Z"), ref -> ref.getReturnType().equals("V")
                && ref.getParameterTypes().size() == 3 && ref.getParameterTypes().subList(1, 3).equals(List.of(RESULT, "Z"))));
        index.resolve("omnibox_build", () -> unique(index.methods(index.require("omnibox_show").owner()), method ->
                signature(method, "Z") && references(method).stream().anyMatch(ref -> signature(ref, "V",
                        index.require("omnibox_show").parameters().get(0), MATCH, PROPERTY, "I"))));
        index.resolve("omnibox_publish", () -> index.referenced(index.implementation(index.require("omnibox_build")),
                ref -> signature(ref, "V", LIST)));
        index.resolveField("omnibox_row_model", () -> uniqueField(fieldReferences(index.implementation(index.require("omnibox_build")), "iget"),
                f -> f.getType().equals(PROPERTY)));
        index.resolve("omnibox_basic", () -> {
            String input = index.require("omnibox_show").parameters().get(0);
            Method processor = index.referenced(index.implementation(index.require("omnibox_build")),
                    ref -> signature(ref, "V", input, MATCH, PROPERTY, "I"));
            List<Method> candidates = new ArrayList<>();
            for (ClassDef cls : index.classes.values()) {
                if (!index.implementsType(cls.getType(), processor.getDefiningClass())) continue;
                for (Method method : cls.getMethods()) {
                    if (!signature(method, "Z", MATCH, "I") || method.getImplementation() == null) continue;
                    var code = new ArrayList<Instruction>();
                    method.getImplementation().getInstructions().forEach(code::add);
                    if (code.size() == 2 && code.get(0) instanceof org.jf.dexlib2.iface.instruction.NarrowLiteralInstruction lit
                            && lit.getNarrowLiteral() == 1 && code.get(1).getOpcode() == org.jf.dexlib2.Opcode.RETURN) {
                        candidates.add(index.named(cls.getType(), processor.getName(), "V", input, MATCH, PROPERTY, "I"));
                    }
                }
            }
            return unique(candidates, method -> true);
        });
        index.resolveField("omnibox_type", () -> matchTypeField(index.named(MATCH, "toString", STRING)));
        index.resolveField("omnibox_matches", () -> uniqueField(index.fields(RESULT), f -> f.getType().equals(LIST) && !staticField(f)));
        index.resolveField("omnibox_result", () -> uniqueField(fieldReferences(index.implementation(index.require("omnibox_build")), "iget"),
                f -> f.getDefiningClass().equals(index.require("omnibox_show").owner()) && f.getType().equals(RESULT)));
        index.resolveField("omnibox_source", () -> uniqueField(fieldReferences(index.implementation(index.require("omnibox_build")), "iput-object"),
                f -> f.getType().equals(LIST)));
        index.resolveField("omnibox_manager", () -> uniqueField(fieldReferences(index.implementation(index.require("omnibox_build")), "iget"),
                f -> f.getDefiningClass().equals(index.require("omnibox_show").owner())
                        && f.getType().equals(index.require("omnibox_source").owner())));
        String[] keys = {"omnibox_position", "omnibox_divider", "omnibox_separator", "omnibox_group_index", "omnibox_group_size"};
        for (int i = 0; i < keys.length; i++) {
            int position = i;
            index.resolveField(keys[i], () -> verticalKeys().get(position));
        }
        index.resolveField("omnibox_header", () -> {
            Method build = index.implementation(index.require("omnibox_build"));
            Method setter = index.referenced(build, ref -> ref.getDefiningClass().equals(PROPERTY)
                    && ref.getParameterTypes().size() == 2
                    && ref.getParameterTypes().get(1).equals("Ljava/lang/Object;") && ref.getReturnType().equals("V"));
            Set<String> vertical = new HashSet<>();
            for (String key : keys) vertical.add(index.require(key).name());
            return uniqueField(fieldReferences(build, "sget-object"), field ->
                    field.getDefiningClass().equals(index.require("omnibox_position").owner())
                            && field.getType().equals(setter.getParameterTypes().get(0))
                            && !vertical.contains(field.getName()));
        });
        index.resolveField("omnibox_default_allowed", () -> uniqueField(
                fieldReferences(index.implementation(index.require("omnibox_show")), "iget-boolean"),
                f -> f.getDefiningClass().equals(MATCH)));
        index.resolveField("omnibox_last_text", () -> {
            Method show = index.implementation(index.require("omnibox_show"));
            Method enter = index.anchor("AutocompleteMediator.loadTypedOmniboxText");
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
        for (Instruction insn : index.implementation(index.require("omnibox_build")).getImplementation().getInstructions()) {
            if (insn instanceof ReferenceInstruction instruction && instruction.getReference() instanceof MethodReference m) {
                if (signature(m, "V", index.require("omnibox_show").parameters().get(0), MATCH, PROPERTY, "I")) break;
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
}
