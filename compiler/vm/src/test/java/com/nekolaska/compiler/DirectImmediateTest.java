package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;
import static org.luajvm.compiler.Opcodes.*;

public class DirectImmediateTest {
    private static LuaClosure compile(Globals g, String source) {
        var result = DirectVmBackend.compile("counter.lua", source);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var bytes = ((LuaCompiler.Compiled) result).bytecode();
        return (LuaClosure) g.loadBytes(bytes, "@counter.lua", "b", g).arg1();
    }

    @Test public void loopUpdatesOneRegisterWithPairedMetamethod() {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = compile(g, "local s=41 for i=1,500 do s=s+1 end return s");
            int[] ops = fn.p.code;
            int prep = 0;
            while (prep < ops.length && GET_OPCODE(ops[prep]) != OP_FORPREP) prep++;
            assertTrue(prep + 3 < ops.length);
            int add = ops[prep + 1], mm = ops[prep + 2];
            assertEquals(OP_ADDI, GET_OPCODE(add));
            assertEquals(GETARG_A(add), GETARG_B(add));
            assertEquals(int2sC(1), GETARG_C(add));
            assertEquals(OP_MMBINI, GET_OPCODE(mm));
            assertEquals(GETARG_B(add), GETARG_A(mm));
            assertEquals(TM_ADD, GETARG_C(mm));
            assertEquals(OP_FORLOOP, GET_OPCODE(ops[prep + 3]));
            assertEquals(541L, g.invoke(fn, LuaValue.NONE).arg1().tolong());
        } finally { g.close(); }
    }

    @Test public void signedFieldsNeverTruncateAndFloatingZeroKeepsItsSign() {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = compile(g, "return -65535,65536");
            int seen = 0;
            for (int insn : fn.p.code) if (GET_OPCODE(insn) == OP_LOADI) {
                assertEquals(seen == 0 ? -65535 : 65536, GETARG_sBx(insn));
                seen++;
            }
            assertEquals(2, seen);
            var values = g.invoke(compile(g, "return -65536,65537"), LuaValue.NONE);
            assertEquals(-65536L, values.arg1().tolong());
            assertEquals(65537L, values.arg(2).tolong());
            var z = g.invoke(compile(g, "local x=-0.0 return x-0"), LuaValue.NONE).arg1();
            assertEquals(Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits(z.todouble()));
        } finally { g.close(); }
        BackendParity.compare("counter.lua", """
            local x=0x7fffffffffffffff
            return x+128, x+129, x-127, x-128, x+(-127), x+(-128), 128+x, x-(-127)
            """, BackendParity.DIRECT);
    }

    @Test public void missesPreserveOperandOrderAndOnlyCommitAfterSuccess() {
        var g = LuaPlatform.bareGlobals();
        try {
            var target = new LuaTable();
            g.runGuarded(() -> {
                g.set("java", target);
                target.setmetatable(g.execute("""
                    return {__add=function(a,b) if a==java then return b else return a*2 end end,
                            __sub=function(a,b) return b+100 end}
                    """).arg1());
            });
            var result = g.invoke(compile(g, """
                    local x=java
                    local function read() return x end
                    local a,b,c=x+3,3+x,x-7
                    x=x+5
                    return a,b,c,read()
                    """), LuaValue.NONE);
            assertEquals(3, result.arg(1).tolong());
            assertEquals(6, result.arg(2).tolong());
            assertEquals(107, result.arg(3).tolong());
            assertEquals(5, result.arg(4).tolong());
        } finally { g.close(); }
    }

    @Test public void capturesAndParallelAssignmentRetainTheirEvaluationOrder() {
        // The source renderer may defer reading 'a' until after bump(). Direct
        // evaluation freezes the left operand first. Pin that behavior explicitly.
        String source = """
            local a,b=3,5
            local function bump() a=a+1 return a end
            local n=a+bump()
            a,b=b+1,a-1
            return n,a,b,bump(),a
            """;
        var g = LuaPlatform.bareGlobals();
        try {
            var values = g.invoke(compile(g, source), LuaValue.NONE);
            long[] expected = {7,6,3,7,7};
            assertEquals(expected.length, values.narg());
            for (int i = 0; i < expected.length; i++)
                assertEquals(expected[i], values.arg(i+1).tolong());
        } finally { g.close(); }
        BackendParity.compare("counter.lua", source.replace("local n=a+bump()",
                "local snapshot=a local n=snapshot+bump()"), BackendParity.DIRECT);
    }
}
