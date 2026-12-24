package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaClosure;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;
import static org.luajvm.compiler.Opcodes.*;

public class DirectVmConditionTest {
    private static final String NAME = "conditions.lua";

    private static int[] code(String source) {
        var result = DirectVmBackend.compile(NAME, source);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            var bytes = ((LuaCompiler.Compiled) result).bytecode();
            return ((LuaClosure) g.loadBytes(bytes, "@" + NAME, "b", g).arg1()).p.code;
        } finally { g.close(); }
    }

    private static void fused(String source, int expected) {
        int[] code = code(source);
        int count = 0;
        for (int i = 0; i < code.length; i++) {
            int op = GET_OPCODE(code[i]);
            assertFalse(source, op == OP_TEST || op == OP_LFALSESKIP || op == OP_LOADTRUE || op == OP_NOT);
            if (op == OP_EQ || op == OP_LT || op == OP_LE) {
                assertEquals(source, OP_JMP, GET_OPCODE(code[i + 1]));
                count++;
            }
        }
        assertEquals(source, expected, count);
        BackendParity.compare(NAME, source, BackendParity.DIRECT);
    }

    @Test public void allComparisonsBranchWithoutBooleanTemporaries() {
        for (String op : new String[]{"==", "~=", "<", "<=", ">", ">="}) {
            String source = """
                    local score = 0
                    if 1 OP 2 then score = score + 1 end
                    if not (2 OP 1) then score = score + 2 end
                    if not not (2 OP 2) then score = score + 4 end
                    return score
                    """.replace(" OP ", " " + op + " ");
            fused(source, 3);
        }
    }

    @Test public void loopsAndExpressionBranchesKeepPatchSitesAndOperandOrder() {
        fused("""
                local n = 0
                while n < 4 do n = n + 1 end
                repeat n = n - 1 until n <= 2
                local result = if n >= 2 then 10 else 20
                return result, n
                """, 3);
        fused("""
                local sequence = 0
                local function tick(n) sequence = sequence * 10 + n return n end
                if tick(2) > tick(1) then return sequence end
                return -1
                """, 1);
    }

    @Test public void valueComparisonsAndPerIterationClosuresKeepTheirValues() {
        String source = """
                local t = {}
                local i = 0
                repeat
                    i = i + 1
                    local n = i
                    t[i] = function() return n end
                until n == 2
                return t[1](), t[2](), i ~= 2, i >= 1
                """;
        BackendParity.compare(NAME, source, BackendParity.DIRECT);
        int materialized = 0;
        for (int instruction : code(source))
            if (GET_OPCODE(instruction) == OP_LFALSESKIP) materialized++;
        assertTrue(materialized >= 2);
    }
}
