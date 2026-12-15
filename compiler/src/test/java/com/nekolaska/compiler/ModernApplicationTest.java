package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;
import static org.junit.Assert.*;

public class ModernApplicationTest {
    private static void evaluate(String source, String... expected) {
        var result = LuaCompiler.compile("modern.lua", source, Dialect.APPLICATION);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> g.set("tostring", new org.luajvm.lib.BaseLib.ToStringFn()));
            var fn = (LuaFunction) g.loadBytes(((LuaCompiler.Compiled) result).bytecode(), "@modern.lua", "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(expected.length, out.narg());
            for (int i=0; i<expected.length; i++) assertEquals(expected[i], out.arg(i+1).toJavaString());
        } finally { g.close(); }
    }

    @Test public void interpolationUsesLuaValuesAndLexicalHoles() {
        evaluate("""
                --!nelua
                local count = 0
                local function nextValue() count += 1 return count, 44 end
                local tostring = x => "wrong"
                local s: String = $"😃 {{ok}} {nextValue()}:{nextValue()} {false} {nil} {({key="}"}).key}"
                return s, $"nested { $"number {1+2}" }", count
                """, "😃 {ok} 1:2 false nil }", "nested number 3", "2");
    }

    @Test public void destructureAndBranchEvaluateOnlyDemandedValues() {
        evaluate("""
                --!nelua
                local hits = 0
                local function fetch() hits+=1 return {name="Neko",score=42} end
                local {name=title, score} = fetch()
                local [a,b] = {false,7}
                local label = when score case 1 then fetch() case 41,42 then $"Hi {title}" default fetch() end
                local answer = if a then fetch() else b
                return hits, label, answer, if true then false else 0
                """, "1", "Hi Neko", "7", "false");
    }

    @Test public void nestedPatternsReadOneSourceAndRespectLexicalBindings() {
        evaluate("""
                --!nelua
                local count = 0
                local x = 21
                local function fetch(n)
                    count += 1
                    return {user={id=n,location={n+1,{name="Neko"}}}, active=false}
                end
                local {user={id=x,location=[__field0,{name=title,},]},active} = fetch(x)
                return count,x,__field0,title,active
                """, "1", "21", "22", "Neko", "false");
    }

    @Test public void optionalCallsShortCircuitAndPreserveResults() {
        evaluate("""
                --!nelua
                local calls = 0
                local function arg() calls += 1 return calls end
                local t = {f=function(n) return n,false end}
                local function get() calls += 1 return t end
                local empty = nil
                empty?.f(arg())
                local fallback = empty?.f(arg()) ?? 7
                local a,b = get()?.f(arg())
                return calls, fallback, a, b
                """, "2", "7", "2", "false");
    }

    @Test public void defaultsAndArrowsRemainLexicalAndLazy() {
        evaluate("""
                --!nelua
                local count = 0
                local tick = () => do count += 1 return count end
                local function make(a: Int = tick(), b: Int = a+1, enabled = true)
                    return x => do
                        if enabled then return a+b+x end
                        return 0
                    end
                end
                local f = make(nil)
                local g = make(4,nil,false)
                local add = (a,b=3) => a+b
                return f(1), g(3), count, add(4)
                """, "4","0","1","7");
    }

    @Test public void aliasImportIsLoweredToTrustedBridgeWithoutLoadingAtCompileTime() {
        var result = LuaCompiler.compile("modern.lua", """
                --!nelua
                import "missing.pkg.NoClass" as Example
                return () => Example
                """, Dialect.APPLICATION);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        assertTrue(LuaCompiler.compile("bad.lua", "--!nelua\nlocal function f(x: Int = false) end",
                Dialect.APPLICATION) instanceof LuaCompiler.Failure);
    }
}
