package com.nekolaska.compiler;

import com.nekolaska.runtime.PageJavaContext;
import org.junit.Test;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;
import static org.luajvm.compiler.Opcodes.*;

public class DirectMethodTargetTest {
    private static LuaClosure compile(Globals g, String source) {
        var compiled = DirectVmBackend.compile("method.lua", source);
        assertTrue(compiled.toString(), compiled instanceof LuaCompiler.Compiled);
        return (LuaClosure) g.loadBytes(((LuaCompiler.Compiled) compiled).bytecode(), "@method.lua", "b", g).arg1();
    }

    @Test public void javaSequencesAndNestedCallsAgreeAcrossBackends() {
        String source = """
                local function inc(x) return x + 1 end
                local function twice(x) return x * 2 end
                local list = java.new("java.util.ArrayList", "()")
                local ints = java.bind("java.lang.Integer").TYPE[4]
                local doubles = java.bind("java.lang.Double").TYPE[4]
                for i = 0,3 do
                    ints[i] = twice(inc(i))
                    doubles[i] = ints[i] + 0.5
                    list.add(doubles[i])
                end
                local copy = list.clone()
                copy[0] = 99
                local lua = {list.get(0), copy[3]}
                return lua[1], list[0], copy.get(0), lua[2], list.size(), ints[3]
                """;
        for (boolean compiled : new boolean[]{false, true}) {
            var g = LuaPlatform.bareGlobals();
            var context = new PageJavaContext(getClass().getClassLoader(), event -> fail());
            try {
                g.runGuarded(() -> { context.install(g); TrustedJava.install(g); });
                var result = compiled ? new DynamicClassTest.Loader().run(g, source)
                        : g.invoke(compile(g, source), LuaValue.NONE);
                double[] expected = {2.5, 2.5, 99, 8.5, 4, 8};
                assertEquals(expected.length, result.narg());
                for (int i = 0; i < expected.length; i++)
                    assertEquals("compiled=" + compiled + " result " + i,
                            expected[i], result.arg(i + 1).checkdouble(), 0);
            } finally { g.runGuarded(context::close); g.close(); }
        }
    }

    @Test public void dotPassesReceiverAsAnExplicitArgumentAndColonAddsOnlyOneSelf() {
        var g = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> fail());
        try {
            g.runGuarded(() -> { context.install(g); TrustedJava.install(g); });
            var chunk = compile(g, """
                local list=java.new('java.util.ArrayList','()')
                local sb=java.new('java.lang.StringBuilder','(java.lang.String)','ab')
                list.add(list)
                list:add(list)
                sb.append(sb)
                sb:append(sb)
                local function size() return list:size() end
                return list.size(),size(),sb.toString(),sb:toString()
                """);
            var values = g.invoke(chunk, LuaValue.NONE);
            assertEquals(2, values.arg1().tolong());
            assertEquals(2, values.arg(2).tolong());
            assertEquals("abababab", values.arg(3).checkJavaString());
            assertEquals("abababab", values.arg(4).checkJavaString());
        } finally { g.runGuarded(context::close); g.close(); }
    }

    @Test public void bothSelfEncodingsPreserveOpenArgumentsAndLuaReceiver() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (int length : new int[]{1, 40, 41}) {
                var name = "f".repeat(length);
                var fn = compile(g, """
                    local t={}
                    function t:%s(other,...) return self==other,... end
                    local function pair() return nil,42 end
                    return t:%s(t,pair())
                    """.formatted(name, name));
                int count = 0;
                for (int instruction : fn.p.code) if (GET_OPCODE(instruction) == OP_SELF) {
                    count++;
                    assertEquals(length > 40 ? 1 : 0, GETARG_k(instruction));
                }
                assertEquals(1, count);
                var out = g.invoke(fn, LuaValue.NONE);
                assertEquals(3, out.narg());
                assertTrue(out.arg1().checkboolean());
                assertTrue(out.arg(2).isnil());
                assertEquals(42L, out.arg(3).tolong());
            }
        } finally { g.close(); }
    }

    @Test public void lateShortKeyUsesRegisterAndLookupPrecedesArgumentEffects() {
        var source = new StringBuilder("local t={");
        for (int i=0; i<256; i++) source.append("k").append(i).append("=0,");
        source.append("""
                }
                function t:read(x) return self==x end
                local function change() t.read=nil return t end
                return t:read(change())
                """);
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = compile(g, source.toString());
            assertTrue(java.util.Arrays.stream(fn.p.code).anyMatch(op -> GET_OPCODE(op)==OP_SELF && GETARG_k(op)==1));
            assertTrue(g.invoke(fn, LuaValue.NONE).arg1().checkboolean());
        } finally { g.close(); }
    }
}
