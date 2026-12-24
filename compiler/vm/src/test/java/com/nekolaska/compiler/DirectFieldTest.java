package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;
import static org.luajvm.compiler.Opcodes.*;

public class DirectFieldTest {
    private static LuaClosure compile(Globals g, String source) {
        var result = DirectVmBackend.compile("fields.lua", source);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var bytes = ((LuaCompiler.Compiled) result).bytecode();
        return (LuaClosure) g.loadBytes(bytes, "@fields.lua", "b", g).arg1();
    }

    private static int count(Prototype p, int opcode) {
        int n = 0;
        for (int instruction : p.code) if (GET_OPCODE(instruction) == opcode) n++;
        return n;
    }

    @Test public void shortNamesUseFieldOpcodesAndLongNamesStayOnRegisters() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (int length : new int[]{40,41}) {
                String key = "k".repeat(length);
                var fn = compile(g, "local t={" + key + "=40} t." + key + "+=2 return t?." + key);
                assertEquals(length == 40 ? 2 : 0, count(fn.p, OP_SETFIELD));
                assertEquals(length == 40 ? 2 : 0, count(fn.p, OP_GETFIELD));
                assertEquals(length == 41 ? 2 : 0, count(fn.p, OP_SETTABLE));
                assertEquals(length == 41 ? 2 : 0, count(fn.p, OP_GETTABLE));
                assertEquals(42L, g.invoke(fn, LuaValue.NONE).arg1().tolong());
            }
        } finally { g.close(); }
    }

    @Test public void lastByteIndexFitsAndNextNameCannotWrap() {
        var source = new StringBuilder("local t={");
        for (int i = 0; i <= 256; i++) source.append("k").append(i).append('=').append(i).append(',');
        source.append("} t.k256=t.k255+2 return t.k0,t.k256");
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = compile(g, source.toString());
            assertEquals(256, count(fn.p, OP_SETFIELD));
            assertEquals(2, count(fn.p, OP_GETFIELD));
            assertEquals(2, count(fn.p, OP_SETTABLE));
            assertEquals(1, count(fn.p, OP_GETTABLE));
            var values = g.invoke(fn, LuaValue.NONE);
            assertEquals(0L, values.arg1().tolong());
            assertEquals(257L, values.arg(2).tolong());
        } finally { g.close(); }
    }

    @Test public void unsignedIndicesUseExactByteRangeWithoutCoercion() {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = compile(g, """
                local t={[0]=10,[255]=20,[256]=30,[-1]=40,[1.0]=50,[0x100000000]=60}
                t[255]+=2
                return t[0],t[255],t[256],t[-1],t[1.0],t[0x100000000]
                """);
            assertEquals(3, count(fn.p, OP_SETI));
            assertEquals(3, count(fn.p, OP_GETI));
            assertEquals(4, count(fn.p, OP_SETTABLE));
            assertEquals(4, count(fn.p, OP_GETTABLE));
            var out = g.invoke(fn, LuaValue.NONE);
            long[] expected = {10,22,30,40,50,60};
            for (int i = 0; i < expected.length; i++) assertEquals(expected[i], out.arg(i+1).tolong());
        } finally { g.close(); }
    }

    @Test public void fieldsAndLiteralsShareDecodedBytesWithoutMergingInvalidUtf8() {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = compile(g, """
                local t={a=4,['\\255']=5,['\\254']=6}
                t["a"]+=3
                return t.a,t['\\097'],t['\\255'],t['\\254'],[[a]]
                """);
            assertEquals(3, fn.p.sizek);
            assertEquals(4, count(fn.p, OP_SETFIELD));
            assertEquals(5, count(fn.p, OP_GETFIELD));
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(7L, out.arg1().tolong());
            assertEquals(7L, out.arg(2).tolong());
            assertEquals(5L, out.arg(3).tolong());
            assertEquals(6L, out.arg(4).tolong());
            assertEquals("a", out.arg(5).checkJavaString());
        } finally { g.close(); }
    }

    @Test public void mixedKeysFreezeBeforeAssignmentAndRespectPendingListItems() {
        BackendParity.compare("mixed.lua", """
            local t={1,[1]=9,2,[3]=8,3}
            local n=0
            local function key() n=n+1 return 2 end
            local old=t
            t[1],t[key()],t['a'],t=7,8,9,{}
            local [a,b,c]=old
            return a,b,c,old.a,n,t[1]
            """, BackendParity.DIRECT);
    }

    @Test public void immediateIndicesPassIntegerKeysToMetamethods() {
        var g = LuaPlatform.bareGlobals();
        try {
            var target = new LuaTable();
            g.runGuarded(() -> {
                target.setmetatable(g.execute("""
                    return {__index=function(t,k) return k end,
                        __newindex=function(t,k,v) t.key=k t.value=v end}
                    """).arg1());
                target.rawset("key", LuaValue.ZERO);
                target.rawset("value", LuaValue.ZERO);
                g.set("java", target);
            });
            var out = g.invoke(compile(g, "local t=java t[255]+=2 return t.key,t.value,t[0],t[2.0]"), LuaValue.NONE);
            assertEquals(255L, out.arg(1).tolong());
            assertEquals(257L, out.arg(2).tolong());
            assertTrue(out.arg(3) instanceof LuaInteger);
            assertTrue(out.arg(4) instanceof LuaFloat);
        } finally { g.close(); }
    }

    @Test public void oldReceiversSurviveParallelAssignmentAndCompoundEffects() {
        BackendParity.compare("fields.lua", """
            local t={a=1,b=2}
            local key="b"
            local old=t
            t.a,t[key],t=3,4,{a=5,b=6}
            local now=t
            local function swap() t=old return 7 end
            t.a+=swap()
            local {a,b}=now
            return t.a,t.b,a,b
            """, BackendParity.DIRECT);
    }

    @Test public void fieldMetamethodsRunExactlyOnceAndNilSkipsLookup() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var target = new LuaTable();
                target.setmetatable(g.execute("""
                    return {__index=function(t,k) t.reads=t.reads+1 return 40 end,
                        __newindex=function(t,k,v) t.writes=t.writes+1 t.result=v end}
                    """).arg1());
                target.rawset("reads", LuaValue.ZERO);
                target.rawset("writes", LuaValue.ZERO);
                target.rawset("result", LuaValue.ZERO);
                g.set("java", target);
            });
            var fn = compile(g, """
                local t=java
                t.value+=2
                local n=nil
                return t.result,t.reads,t.writes,n?.value
                """);
            var values = g.invoke(fn, LuaValue.NONE);
            assertEquals(42L, values.arg1().tolong());
            assertEquals(1L, values.arg(2).tolong());
            assertEquals(1L, values.arg(3).tolong());
            assertTrue(values.arg(4).isnil());
        } finally { g.close(); }
    }
}
