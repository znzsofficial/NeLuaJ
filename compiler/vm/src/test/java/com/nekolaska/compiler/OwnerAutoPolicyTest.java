package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.*;

public class OwnerAutoPolicyTest {
    private static String rejection(String source) {
        var input = Preparation.prepare(source, Dialect.APPLICATION).getInput();
        assertTrue(source, input instanceof CompilerInput.Locals);
        return AutoClassPolicy.ownerRejection((CompilerInput.Locals) input);
    }

    private static void sameData(LuaValue expected, LuaValue actual) {
        if (!expected.istable()) {
            assertTrue(expected.raweq(actual));
            return;
        }
        var keys = expected.checktable().keys();
        assertEquals(keys.length, actual.checktable().keys().length);
        for (var key : keys) sameData(expected.rawget(key), actual.rawget(key));
    }

    @Test public void releasesLayoutsMatchTheVm() throws Exception {
        var g = LuaPlatform.bareGlobals();
        try {
            for (var file : new String[]{"main.lua", "detail.lua"}) {
                var source = Files.readString(Path.of("../../samples/lua-releases/phone/res/layout", file));
                assertNull(file, rejection(source));
                var actual = new DynamicClassTest.Loader().run(g, source).arg1();
                g.runGuarded(() -> sameData(g.execute(source).arg1(), actual));
            }
        } finally { g.close(); }
    }

    @Test public void namedLeafFunctionsShareTheSameBoundedModule() {
        var source = """
            return {
                label = function(reason)
                    return when reason case "network", "timeout" then "retry" default "other" end
                end,
                valid = function(name)
                    return if name ~= nil and name ~= "" then true else false
                end
            }
            """;
        assertNull(rejection(source));
        var g = LuaPlatform.bareGlobals();
        try {
            var module = new DynamicClassTest.Loader().run(g, source).arg1();
            g.runGuarded(() -> {
                var label = module.get("label").checkfunction();
                assertEquals("retry", g.invoke(label, LuaValue.valueOf("timeout")).arg1().checkJavaString());
                var value = new LuaTable();
                value.setmetatable(g.execute("return {__eq=function() error('unexpected') end}").arg1());
                assertEquals("other", g.invoke(label, value).arg1().checkJavaString());
                var valid = module.get("valid").checkfunction();
                assertFalse(g.invoke(valid, LuaValue.valueOf("")).arg1().toboolean());
                assertTrue(g.invoke(valid, value).arg1().toboolean());
            });
        } finally { g.close(); }
    }

    @Test public void dataAndAllFunctionBodiesShareTheLimitAndRejectUnknownWork() {
        for (var source : new String[]{
                "return {" + "1,".repeat(64) + "}",
                "return {a={" + "1,".repeat(32) + "}, b={" + "2,".repeat(32) + "}}",
                "return {a=function() " + "local x=1 ".repeat(16) + "end,b=function() " + "local x=1 ".repeat(16) + "end}",
                "return {[1]=false}",
                "return {" + "a".repeat(65) + "=true}",
                "return {a={b=string.rep('a',10)}}",
                "return {a=function(f) return false and f() end}",
                "return function(a,b) return when a case b then true default false end end",
                "return function(a) return if true then 1 else a end",
                "return function(a) return a ?? 1 end",
                "return function() return -'text' end"
        }) assertNotNull(source, rejection(source));
    }
}
