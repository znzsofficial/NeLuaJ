package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class VmSafeCallTest {
    private static void verify(String source, Long... expected) {
        var result = DirectVmBackend.compile("safe.lua", "--!nelua\n" + source);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            byte[] bytes = ((LuaCompiler.Compiled) result).bytecode();
            var fn = (LuaFunction) g.loadBytes(bytes, "@safe.lua", "b", g).arg1();
            var values = g.invoke(fn, LuaValue.NONE);
            assertEquals(source, expected.length, values.narg());
            for (int i = 0; i < expected.length; i++) {
                if (expected[i] == null) assertTrue(source, values.arg(i + 1).isnil());
                else assertEquals(source, expected[i].longValue(), values.arg(i + 1).tolong());
            }
        } finally {
            g.close();
        }
    }

    @Test public void openReturnDistinguishesAbsentReceiverFromEmptyResults() {
        verify("local t=nil return t?.f()", (Long) null);
        verify("local t={f=function() end} return t?.f()");
        verify("local t={f=function() return 1,nil,3,nil end} return 9,t?.f()", 9L,1L,null,3L,null);
        verify("local t=nil if false then return t?.f() end return 1", 1L);
    }

    @Test public void openArgumentsKeepNilAndSkipArgumentsOnAbsentReceiver() {
        verify("""
                local calls=0
                local function get() calls=calls+1 return nil end
                local function bad() calls=calls+20 end
                local function pass(...) return calls,... end
                return pass(7,get()?.f(bad()))
                """, 1L,7L,null);
        verify("""
                local t={f=function(...) return ... end}
                local function many() return 1,nil,3,nil end
                return t?.f(7,t?.f(many()))
                """, 7L,1L,null,3L,null);
    }

    @Test public void openTableTailPreservesIndicesAndDoesNotCopyStaleRegisters() {
        verify("""
                local function read(t)
                    local list={9,t?.f()}
                    return list[1],list[2],list[3],list[4]
                end
                local a,b,c,d=read({f=function() return 7,nil,8 end})
                return a,b,c,d,read(nil)
                """, 9L,7L,null,8L,9L,null,null,null);
    }
}
