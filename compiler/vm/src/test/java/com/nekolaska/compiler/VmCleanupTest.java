package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.host.LuaControl;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class VmCleanupTest {
    private static void compare(String body, String... expected) {
        String source = "--!nelua\n" + body;
        for (var result : new LuaCompiler.Result[]{
                LuaCompiler.compile("cleanup.lua", source, Dialect.APPLICATION),
                DirectVmBackend.compile("cleanup.lua", source)}) {
            assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
            var g = LuaPlatform.bareGlobals();
            try {
                g.runGuarded(() -> LuaControl.install(g));
                var bytes = ((LuaCompiler.Compiled) result).bytecode();
                var fn = (LuaFunction) g.loadBytes(bytes, "@cleanup.lua", "b", g).arg1();
                var values = g.invoke(fn, LuaValue.NONE);
                assertEquals(expected.length, values.narg());
                for (int i = 0; i < expected.length; i++)
                    assertEquals(expected[i], values.arg(i + 1).toJavaString());
            } finally {
                g.close();
            }
        }
    }

    @Test public void forwardedReturnsFreezeTheOpenTupleBeforeCleanup() {
        compare("""
                local log = ""
                local function results() return log, nil, false, 7, nil end
                local function run()
                    defer do log ..= "D" end
                    try
                        try
                            defer do log ..= "A" end
                            log = "X"
                            return results()
                        finally log ..= "B" end
                    finally log ..= "C" end
                end
                local a,b,c,d,e = run()
                return log,a,b,c,d,e
                """, "XABCD", "X", "nil", "false", "7", "nil");
        compare("try return nil, false, nil finally end", "nil", "false", "nil");
        compare("try return finally end return 1");
    }

    @Test public void catchCapturesOriginalErrorAndPropagatesHandlerFailures() {
        compare("""
                local e, original, replacement = 9, {}, {}
                local read
                local log = ""
                try
                    try
                        defer do log ..= "A" end
                        error(original)
                    catch(e)
                        read = function() return e end
                        error(replacement)
                    finally log ..= "B" end
                catch(reason)
                    if reason == replacement then log ..= "C" end
                end
                return log,read() == original,e
                """, "ABC", "true", "9");
        compare("try error('ignored') catch(e) end return 42", "42");
    }

    @Test public void cleanupRunsInLifoOrderOnFallthroughWithoutCapturingOuterShadows() {
        compare("""
                local output = ""
                local function append(x) output ..= x end
                do
                    local x = "before"
                    defer append(x)
                    defer append("B")
                    x = "A"
                    local x = "C"
                    append(x)
                end
                return output
                """, "CBA");
    }

    @Test(timeout = 10000) public void nestedTransfersCloseOnlyExitedScopes() {
        compare("""
                local log = ""
                for i = 1, 4 do
                    defer do log ..= "D" end
                    try
                        try
                            while true do log ..= "A" break end
                            if i == 1 then continue end
                            if i == 3 then error("stop") end
                        catch(e)
                            log ..= "C"
                            break
                        finally log ..= "B" end
                    finally log ..= "F" end
                    log ..= "X"
                end
                return log
                """, "ABFDABFXDACBFD");
    }

    @Test public void cleanupCannotEscapeOrSuspend() {
        for (String body : new String[]{"defer do return 1 end", "try return 1 finally await('x') end",
                "while true do try break finally continue end end"}) {
            assertTrue(body, DirectVmBackend.compile("bad.lua", "--!nelua\n" + body) instanceof LuaCompiler.Failure);
        }
    }
}
