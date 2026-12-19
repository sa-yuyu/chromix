package io.github.chromix.host;

import org.jf.dexlib2.iface.Method;
import org.jf.dexlib2.iface.instruction.*;
import org.jf.dexlib2.iface.reference.FieldReference;
import org.jf.dexlib2.iface.reference.MethodReference;

import java.util.*;

/** Conservative register provenance for small DEX adapters, without executing host code. */
final class ChromeDexFlow {
    private static final int RESULT = -2;
    private static final String CONTEXT = "Landroid/content/Context;";

    interface Visitor {
        void visit(Instruction instruction, Map<Integer, Object> origins, int[] arguments);
    }

    // Optional method-specific provenance for field reads, allocations and calls.
    interface Source {
        Object origin(ReferenceInstruction instruction, Map<Integer, Object> values, int[] arguments);
    }

    // Origins: Integer = parameter index (-1 = this), Long = literal, FieldReference = static key.
    static void visit(Method method, Visitor visitor) {
        visit(method, null, visitor);
    }

    static void visit(Method method, Source source, Visitor visitor) {
        var body = method.getImplementation();
        if (body == null || !body.getTryBlocks().isEmpty())
            throw new IllegalStateException("Unsupported provenance body or exception edges");
        List<Instruction> code = new ArrayList<>();
        Map<Integer, Integer> indexes = new HashMap<>();
        List<Integer> addresses = new ArrayList<>();
        int address = 0;
        for (Instruction instruction : body.getInstructions()) {
            indexes.put(address, code.size());
            addresses.add(address);
            code.add(instruction);
            address += instruction.getCodeUnits();
        }
        if (code.isEmpty() || code.size() > 10000) throw new IllegalStateException("Unexpected provenance body size");
        Map<Integer, Object> entry = new HashMap<>();
        boolean instance = (method.getAccessFlags() & 8) == 0;
        int words = instance ? 1 : 0;
        for (CharSequence parameter : method.getParameterTypes()) words += width(parameter.toString());
        int register = body.getRegisterCount() - words;
        if (instance) entry.put(register++, -1);
        for (int i = 0; i < method.getParameterTypes().size(); i++) {
            entry.put(register, i);
            register += width(method.getParameterTypes().get(i).toString());
        }
        List<Map<Integer, Object>> incoming = new ArrayList<>(Collections.nCopies(code.size(), null));
        incoming.set(0, entry);
        ArrayDeque<Integer> pending = new ArrayDeque<>();
        pending.add(0);
        int steps = 0;
        while (!pending.isEmpty()) {
            if (++steps > 100000) throw new IllegalStateException("Provenance graph did not converge");
            int index = pending.removeFirst();
            Instruction instruction = code.get(index);
            Map<Integer, Object> outgoing = new HashMap<>(incoming.get(index));
            transfer(instruction, outgoing, source);
            String op = instruction.getOpcode().name;
            if (instruction instanceof OffsetInstruction branch) {
                if (!op.startsWith("if-") && !op.startsWith("goto"))
                    throw new IllegalStateException("Unsupported provenance branch: " + op);
                Integer target = indexes.get(addresses.get(index) + branch.getCodeOffset());
                if (target == null) throw new IllegalStateException("Invalid provenance branch target");
                merge(incoming, pending, target, outgoing);
                if (op.startsWith("goto")) continue;
            }
            if (!op.startsWith("return") && !op.equals("throw") && index + 1 < code.size())
                merge(incoming, pending, index + 1, outgoing);
        }
        // Observe only after the meet has converged. Never emit a candidate from one branch
        // before a conflicting predecessor has been processed.
        for (int i = 0; i < code.size(); i++) if (incoming.get(i) != null)
            visitor.visit(code.get(i), Collections.unmodifiableMap(incoming.get(i)), arguments(code.get(i)));
    }

    private static void merge(List<Map<Integer, Object>> states, ArrayDeque<Integer> pending,
            int index, Map<Integer, Object> incoming) {
        Map<Integer, Object> current = states.get(index);
        if (current == null) {
            states.set(index, new HashMap<>(incoming));
            pending.add(index);
        } else if (current.entrySet().removeIf(entry -> !Objects.equals(entry.getValue(), incoming.get(entry.getKey())))) {
            pending.add(index);
        }
    }

    private static int width(String type) { return type.equals("J") || type.equals("D") ? 2 : 1; }
    private static void put(Map<Integer, Object> values, int register, Object value) {
        if (value == null) values.remove(register); else values.put(register, value);
    }

    private static void transfer(Instruction instruction, Map<Integer, Object> values, Source source) {
        String op = instruction.getOpcode().name;
        Object result = values.remove(RESULT);
        if (op.startsWith("move-result") && instruction instanceof OneRegisterInstruction one) {
            put(values, one.getRegisterA(), result);
            return;
        }
        if (op.startsWith("move") && instruction instanceof TwoRegisterInstruction two) {
            put(values, two.getRegisterA(), values.get(two.getRegisterB()));
            if (op.startsWith("move-wide")) values.remove(two.getRegisterA() + 1);
            return;
        }
        if (instruction instanceof ReferenceInstruction reference) {
            if (source != null && (op.startsWith("invoke") || op.equals("new-instance")
                    || op.equals("iget-object") || op.equals("iget-boolean"))) {
                int destination = op.startsWith("invoke") ? RESULT : ((OneRegisterInstruction) instruction).getRegisterA();
                put(values, destination, source.origin(reference, values, arguments(instruction)));
                return;
            }
            if (op.startsWith("sget") && reference.getReference() instanceof FieldReference field
                    && instruction instanceof OneRegisterInstruction one) {
                values.put(one.getRegisterA(), field);
                if (op.startsWith("sget-wide")) values.remove(one.getRegisterA() + 1);
                return;
            }
            if (op.startsWith("invoke") && reference.getReference() instanceof MethodReference call) {
                int[] args = arguments(instruction);
                if (call.getDefiningClass().equals("Ljava/lang/Integer;") && call.getName().equals("valueOf")
                        && signature(call, "Ljava/lang/Integer;", "I") && args.length == 1)
                    put(values, RESULT, values.get(args[0]));
                else if (call.getDefiningClass().equals(CONTEXT) && call.getName().equals("getString")
                        && signature(call, "Ljava/lang/String;", "I") && args.length == 2)
                    put(values, RESULT, values.get(args[1]));
                else if (op.startsWith("invoke-static") && signature(call, "Landroid/graphics/drawable/Drawable;", CONTEXT, "I") && args.length == 2)
                    put(values, RESULT, values.get(args[1]));
                return;
            }
        }
        if (op.startsWith("const") && !op.startsWith("const-wide") && instruction instanceof NarrowLiteralInstruction literal
                && instruction instanceof OneRegisterInstruction one) {
            values.put(one.getRegisterA(), Long.valueOf(literal.getNarrowLiteral()));
            return;
        }
        // Casting preserves the value; every unsupported register write removes provenance.
        if (!op.equals("check-cast") && instruction.getOpcode().setsRegister() && instruction instanceof OneRegisterInstruction one) {
            values.remove(one.getRegisterA());
            if (instruction.getOpcode().setsWideRegister()) values.remove(one.getRegisterA() + 1);
        }
    }

    private static boolean signature(MethodReference method, String result, String... parameters) {
        return method.getReturnType().equals(result) && method.getParameterTypes().equals(List.of(parameters));
    }

    private static int[] arguments(Instruction instruction) {
        if (instruction instanceof FiveRegisterInstruction five)
            return Arrays.copyOf(new int[]{five.getRegisterC(), five.getRegisterD(), five.getRegisterE(),
                    five.getRegisterF(), five.getRegisterG()}, five.getRegisterCount());
        if (instruction instanceof RegisterRangeInstruction range) {
            int[] result = new int[range.getRegisterCount()];
            for (int i = 0; i < result.length; i++) result[i] = range.getStartRegister() + i;
            return result;
        }
        return new int[0];
    }
}
