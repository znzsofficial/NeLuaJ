package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering;
import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.vm.LuaPlatform;

import java.util.List;
import static org.junit.Assert.*;

public class ApplicationLibraryParityTest {
    @Test public void directVmAndClassUseTheSameProtectedCallsAndTablePrimitives() {
        for (String source : List.of("""
                local result = setmetatable({5}, {__index={v=42}, __len=function() return 9 end})
                local raw = rawget(result, 'v')
                local before = result.v
                rawset(result, 'v', 8)
                return raw, before, result.v, rawlen(result), #result, rawequal(result, result)
                """, """
                local t = setmetatable({}, {__metatable='locked'})
                local ok = pcall(setmetatable, t, nil)
                return getmetatable(t), ok, string.rep('中', 3, '-')
                """, """
                local function pair(...) return ... end
                local ok, why = xpcall(function() assert(false, 'bad') end, function(e) return type(e) end)
                return ok, why, pcall(pair, 1, nil, false, nil)
                """)) {
            var g = LuaPlatform.bareGlobals();
            try {
                g.runGuarded(() -> ApplicationLibraries.installPage(g));
                var expected = g.execute(source);
                for (var result : List.of(DirectVmBackend.compile("base.lua", source),
                        LuaCompiler.compile("base.lua", source, LuaLocalLowering.Dialect.APPLICATION))) {
                    assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
                    var bytes = ((LuaCompiler.Compiled) result).bytecode();
                    var chunk = g.loadBytes(bytes, "@base.lua", "b", g).checkfunction(1);
                    compare(source, expected, g.invoke(chunk, LuaValue.NONE));
                }
                compare(source, expected, new DynamicClassTest.Loader().run(g, source));
            } finally { g.close(); }
        }
    }

    private static void compare(String source, Varargs expected, Varargs actual) {
        assertEquals(source, expected.narg(), actual.narg());
        for (int i = 1; i <= actual.narg(); i++) assertEquals(source, expected.arg(i), actual.arg(i));
    }
}
