package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;
import static org.junit.Assert.*;

public class CompoundTest {
    private static void evaluate(String source, String... expected) {
        var result = LuaCompiler.compile("update.lua", source, Dialect.APPLICATION);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = (LuaFunction) g.loadBytes(((LuaCompiler.Compiled) result).bytecode(), "@update.lua", "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(expected.length, out.narg());
            for (int i=0; i<expected.length; i++) assertEquals(expected[i], out.arg(i+1).toJavaString());
        } finally { g.close(); }
    }

    @Test public void evaluateLocationAndOldValueOnceBeforeRhs() {
        evaluate("""
                --!nelua
                type Counter = { n: Int }
                local t: Counter = {n=4}
                local __nl0 = "!"
                local trace = ""
                local function get() trace ..= "r" return t end
                local function key() trace ..= "k" return "n" end
                local function rhs() trace ..= "v" t.n=100 return 2,3 end
                get()[ -- key
                    key()] *= rhs()
                get() -- receiver
                    .n -= 1+2
                return trace .. __nl0, t.n
                """, "rkvr!", "5");
    }

    @Test public void nestedUpdatesAndContinueComposeWithModernProjection() {
        evaluate("""
                --!nelua
                local t = {n=1}
                for i=1,4 do
                    if i==2 then continue end
                    t.n += (function() local n=i n*=2 return n end)()
                end
                local v = t?.n ?? 0
                v //= 2
                v %= 7
                return v
                """, "1");
    }

    @Test public void sequentialAndComputedFieldsPreserveTupleAndKeySemantics() {
        evaluate("""
                local function pair() return 2,3 end
                local t = {1, ["name"]="test", pair()}
                local sum = 0
                for i=1,#t do sum += t[i] end
                return sum, t.name, #t, (sum // 2) << 1
                """, "6", "test", "3", "6");
    }

    @Test public void continueSkipsATerminalReturnButRetainsRepeatLocals() {
        evaluate("""
                --!nelua
                local n = 0
                repeat
                    n += 1
                    local done = n == 2
                    if n <= 2 then continue end
                    return 0
                until done
                return n
                """, "2");
    }

    @Test public void divisionAndPower() {
        evaluate("local t={x=2} t.x ^= 1+2 local n=9 n/=3 return t.x==8, n==3", "true","true");
    }
}
