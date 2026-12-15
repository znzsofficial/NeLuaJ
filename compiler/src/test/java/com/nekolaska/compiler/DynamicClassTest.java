package com.nekolaska.compiler;

import com.nekolaska.runtime.PageJavaContext;
import org.junit.Test;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import static org.junit.Assert.*;

public class DynamicClassTest {
    private static final class Loader extends ClassLoader {
        Loader() { super(DynamicClassTest.class.getClassLoader()); }
        Varargs run(Globals g, String text) {
            var result = JvmClassBackend.compileDynamic("mixed.lua", text);
            assertTrue(result.toString(), result instanceof JvmClassBackend.Compiled);
            var artifact = (JvmClassBackend.Compiled) result;
            byte[] code = artifact.bytecode();
            Class<?> chunk = defineClass(artifact.binaryName(), code, 0, code.length);
            return g.withExecutionLock(() -> {
                try { return (Varargs) chunk.getMethod("run", Globals.class).invoke(null, g); }
                catch (InvocationTargetException failure) {
                    if (failure.getCause() instanceof RuntimeException e) throw e;
                    throw new AssertionError(failure.getCause());
                }
            });
        }
    }

    @Test public void compareMixedValuesWithRuntime() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (String code : List.of(
                    "local x = 1.5 local a,b = '中文😀',3 x = -x * b return a .. x, x, nil",
                    "local x,y = 1,2 while x < 4 do x,y=x+1,y+0.5 end return x,y,x>=y,not false",
                    "local a = false if a then a=1 else a='ok' end return a, false or a, 0 and false",
                    "local t={name='a',n=2} return t.name, t['n']/4, 'a\\255\\000', nil",
                    "local x return x, x == nil, 9 % 4, 2 ^ 3, 'a' < 'b', 1 ~= 1.0")) {
                Varargs actual = new Loader().run(g, code);
                Varargs expected = g.execute(code);
                assertEquals(code, expected.narg(), actual.narg());
                for (int i = 1; i <= expected.narg(); i++) {
                    assertEquals(code, expected.arg(i).getClass(), actual.arg(i).getClass());
                    assertEquals(code, expected.arg(i), actual.arg(i));
                }
            }
        } finally { g.close(); }
    }

    @Test public void guardedFieldsAndLazyFallback() {
        var g = LuaPlatform.bareGlobals();
        try {
            var out = new Loader().run(g, "--!nelua\nlocal t: table? = {ok=false} local n = nil\n"
                    + "return t?.ok ?? java.bind('bad'), n?.ok ?? 3.5");
            assertFalse(out.arg1().toboolean());
            assertEquals(3.5, out.arg(2).todouble(), 0);
        } finally { g.close(); }
    }

    @Test public void bridgeUsesCallerContextAndExactSignatures() {
        var g = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(getClass().getClassLoader(), (fn, method, args) -> fail());
        try {
            String text = """
                    local T = java.bind('java.lang.Math')
                    local sb = java.new('java.lang.StringBuilder', '(java.lang.String)', 'abc')
                    return java.call(T,'max(double,double)',2.5,4.25),java.call(sb,'length()')
                    """;
            assertThrows(RuntimeException.class, () -> new Loader().run(g, text));
            g.runGuarded(() -> { context.install(g); TrustedJava.install(g); });
            var out = new Loader().run(g, text);
            assertEquals(4.25, out.arg1().todouble(), 0);
            assertEquals(3, out.arg(2).tolong());
        } finally { g.runGuarded(context::close); g.close(); }
    }

    @Test public void unsupportedNodesNeverProduceBytecode() {
        for (String text : List.of("return await('tick')", "return require('other')",
                "local t={} t.x=3 return t", "local a=1 return function() return a end", "return ui"))
            assertTrue(text, JvmClassBackend.compileDynamic("bad.lua", text) instanceof LuaCompiler.Failure);
        assertTrue(JvmClassBackend.compile("old.lua", "return 1.5") instanceof LuaCompiler.Failure);
    }

    @Test public void functionsDispatchUsingLuaArgumentAndResultRules() {
        var g = LuaPlatform.bareGlobals();
        try {
            var out = new Loader().run(g, """
                    local function pick(a,b) if a then return a,b end return 9, false end
                    local f = function(x) return x * 2 end
                    local x,y = pick(3)
                    return f(x,99), y, pick(false)
                    """);
            assertEquals(4, out.narg());
            assertEquals(6, out.arg1().tolong());
            assertTrue(out.arg(2).isnil());
            assertEquals(9, out.arg(3).tolong());
            assertFalse(out.arg(4).toboolean());
        } finally { g.close(); }
    }
}
