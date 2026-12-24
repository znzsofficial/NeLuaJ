package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.editor.LuaLocalLowering.Status;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.lib.BaseLib;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class DirectVmInterpolationTest {
    private static final String NAME = "template.lua";

    private static void check(String source, String... expected) {
        for (var result : new LuaCompiler.Result[] {
                DirectVmBackend.compile(NAME, source), LuaCompiler.compile(NAME, source, Dialect.APPLICATION)}) {
            assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
            var chunk = (LuaCompiler.Compiled) result;
            var globals = LuaPlatform.bareGlobals();
            try {
                globals.runGuarded(() -> globals.set("tostring", new BaseLib.ToStringFn()));
                var fn = (LuaFunction) globals.loadBytes(chunk.bytecode(), "@" + NAME, "b", globals).arg1();
                var values = globals.invoke(fn, LuaValue.NONE);
                assertEquals(expected.length, values.narg());
                for (int i = 0; i < expected.length; i++)
                    assertEquals(expected[i], values.arg(i + 1).toJavaString());
            } finally {
                globals.close();
            }
        }
    }

    @Test public void holesUseEnvironmentAndAdjustEveryResultToOneValue() {
        check("""
                --!nelua
                local n = 0
                local function inc() n += 1 return n, 99 end
                local function empty() end
                local tostring = x => 'wrong'
                local s = $"{inc()}{inc()} {false} {nil} {empty()}"
                return s, $"outer { $"inner {inc()}" }", n
                """, "12 false nil nil", "outer inner 3", "3");
    }

    @Test public void fragmentsUseVmByteEscapesAndLiteralBraces() {
        check("""
                --!nelua
                local function show(...) return $"{{{...}}}\\n\\x41{2}\\066😀" end
                return $"", $"{{}}\\t", show('first', 'second')
                """, "", "{}\t", "{first}\nA2B😀");
    }

    @Test public void wideTemplatesRejectInsteadOfWrappingConcatOperands() {
        var result = DirectVmBackend.compile(NAME, "--!nelua\nreturn $\"" + "{1}".repeat(128) + "\"");
        assertTrue(result.toString(), result instanceof LuaCompiler.Failure);
        assertEquals(LuaCompiler.Stage.TARGET, ((LuaCompiler.Failure) result).stage());
        assertEquals(Status.LIMIT, ((LuaCompiler.Failure) result).status());
    }
}
