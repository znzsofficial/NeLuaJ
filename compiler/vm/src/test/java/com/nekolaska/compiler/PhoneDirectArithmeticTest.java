package com.nekolaska.compiler;

import com.nekolaska.language.ApplicationGraph;
import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.io.IOException;
import java.util.List;

import static org.junit.Assert.*;
import static org.luajvm.compiler.Opcodes.*;

/** Inspect the serialized phone artifact, including the bodies of nested functions. */
public class PhoneDirectArithmeticTest {
    private static LuaClosure load(Globals g, String source) throws IOException {
        byte[] bytes = PhoneDirect.compile("main.lua", source, new ApplicationGraph(List.of("main.lua")));
        return (LuaClosure) g.loadBytes(bytes, "@main.lua", "b", g).arg1();
    }

    private static void checkFallbacks(Prototype p) {
        for (int i = 0; i < p.code.length; i++) {
            int opcode = GET_OPCODE(p.code[i]);
            int fallback = switch (opcode) {
                case OP_ADDI -> OP_MMBINI;
                case OP_ADD -> OP_MMBIN;
                case OP_ADDK -> OP_MMBINK;
                default -> -1;
            };
            if (fallback < 0) continue;
            String site = opName(opcode) + " at pc " + i;
            assertTrue(site, i + 1 < p.code.length);
            assertEquals(site, fallback, GET_OPCODE(p.code[i + 1]));
        }
        for (var child : p.p) checkFallbacks(child);
    }

    private static boolean contains(Prototype p, int opcode, int operand) {
        for (int instruction : p.code) {
            if (GET_OPCODE(instruction) != opcode) continue;
            if (opcode == OP_LOADI && GETARG_sBx(instruction) != operand) continue;
            if (opcode == OP_ADDI && GETARG_C(instruction) != int2sC(operand)) continue;
            return true;
        }
        return false;
    }

    private static Prototype execute(String source, long... expected) throws IOException {
        var g = LuaPlatform.bareGlobals();
        try {
            var chunk = load(g, source);
            checkFallbacks(chunk.p);
            var result = g.invoke(chunk, LuaValue.NONE);
            assertEquals(source, expected.length, result.narg());
            for (int i = 0; i < expected.length; i++) {
                assertTrue(source, result.arg(i + 1).isinteger());
                assertEquals(source, expected[i], result.arg(i + 1).tolong());
            }
            return chunk.p;
        } finally { g.close(); }
    }

    @Test public void numericLoopsKeepImmediateAndRegisterAdditionsDistinct() throws Exception {
        var increment = execute("local s=0 for i=1,500 do s=s+1 end return s", 500);
        assertTrue(contains(increment, OP_LOADI, 0));
        assertTrue(contains(increment, OP_LOADI, 500));
        assertTrue(contains(increment, OP_ADDI, 1));
        var sum = execute("local s=0 for i=1,500 do s=s+i end return s", 125250);
        assertTrue(contains(sum, OP_ADD, 0));
        var calls = execute("local function inc(x) return x+1 end " +
                "local s=0 for i=1,500 do s=s+inc(i) end return s", 125750);
        assertTrue(contains(calls, OP_CALL, 0));
        assertTrue(contains(calls, OP_ADD, 0));
        assertTrue(contains(calls.p[0], OP_ADDI, 1));
    }

    @Test public void fieldAndConditionalResultsDoNotDependOnInstructionLayout() throws Exception {
        execute("local t={count=0} t.count=t.count+1 return t.count", 1);
        execute("local x=3 if x<5 then return x end return 0", 3);
        execute("local x=5 if x<5 then return x end return 0", 0);
    }

    @Test public void signedImmediateEdgesPreserveSubtractionAndFloatNegativeZero() throws Exception {
        execute("local n=7 return n+127,n+128,n+129,n-127,n-128,n-129", 134,135,136,-120,-121,-122);
        var g = LuaPlatform.bareGlobals();
        try {
            var chunk = load(g, "local n=... return n-0");
            var result = g.invoke(chunk, LuaValue.valueOf(-0.0)).arg1();
            assertEquals(Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits(result.todouble()));
        } finally { g.close(); }
    }

    @Test public void flippedAdditionAndSubtractionPreserveMetamethodOrder() throws Exception {
        var g = LuaPlatform.bareGlobals();
        try {
            var chunk = load(g, "local t=... return 3+t,t-4");
            checkFallbacks(chunk.p);
            var table = new LuaTable();
            g.runGuarded(() -> table.setmetatable(g.execute("""
                return {
                    __add=function(n,self) self.saved=n return n+10 end,
                    __sub=function(self,n) return self.saved-n end
                }
                """).arg1()));
            var result = g.invoke(chunk, table);
            assertEquals(13L, result.arg1().tolong());
            assertEquals(-1L, result.arg(2).tolong());
        } finally { g.close(); }
    }

    @Test public void readOnlyAndWrittenCapturesObserveTheCorrectOperandOrder() throws Exception {
        execute("""
            local base, s, calls = 3, 10, 0
            local function read(x) return x+base end
            local function change()
                calls=calls+1
                s=100
                return read(calls)
            end
            local function update() s=s+1 end
            local before=s+change()
            local after=change()+s
            update()
            return before, after, s, calls, base
            """, 14, 105, 101, 2, 3);
    }

    @Test public void immediateFallbackUsesOriginalOperandsOnceAndOnlyFirstResult() throws Exception {
        var g = LuaPlatform.bareGlobals();
        try {
            var chunk = load(g, "local t=... local n=t+1 return n,t.count");
            assertTrue(contains(chunk.p, OP_ADDI, 1));
            checkFallbacks(chunk.p);
            var table = new LuaTable();
            g.runGuarded(() -> table.setmetatable(g.execute("""
                return {__add=function(self,n)
                    self.count=(self.count or 0)+1
                    return n+41,99
                end}
                """).arg1()));
            var result = g.invoke(chunk, table);
            assertEquals(2, result.narg());
            assertEquals(42L, result.arg1().tolong());
            assertEquals(1L, result.arg(2).tolong());
        } finally { g.close(); }
    }
}
