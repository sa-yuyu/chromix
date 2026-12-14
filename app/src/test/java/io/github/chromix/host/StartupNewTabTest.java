package io.github.chromix.host;

import java.util.List;
import org.jf.dexlib2.Opcode;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11n;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction11x;
import org.jf.dexlib2.immutable.instruction.ImmutableInstruction21t;
import org.junit.Test;
import static org.junit.Assert.*;

public class StartupNewTabTest {
    @Test public void privateGuardMustBranchOnUnmodifiedResult() {
        var result = new ImmutableInstruction11x(Opcode.MOVE_RESULT, 1);
        var branch = new ImmutableInstruction21t(Opcode.IF_NEZ, 1, 5);
        var constant = new ImmutableInstruction11n(Opcode.CONST_4, 2, 0);
        assertTrue(ChromeDexIndex.branchesOnResult(List.of(result, branch).iterator()));
        assertTrue(ChromeDexIndex.branchesOnResult(List.of(result, constant, branch).iterator()));
        assertFalse(ChromeDexIndex.branchesOnResult(List.of(result).iterator()));
        assertFalse(ChromeDexIndex.branchesOnResult(List.of(result,
                new ImmutableInstruction11n(Opcode.CONST_4, 1, 0), branch).iterator()));
        assertFalse(ChromeDexIndex.branchesOnResult(List.of(result,
                new ImmutableInstruction21t(Opcode.IF_NEZ, 2, 5)).iterator()));
        assertFalse(ChromeDexIndex.branchesOnResult(List.of(result,
                new ImmutableInstruction21t(Opcode.IF_EQZ, 1, 5)).iterator()));
    }
}
