package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.host.LuaControl;
import com.nekolaska.host.LuaPage;
import com.nekolaska.async.TaskScope;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

/** Run the emitted bytecode with the same control helpers as the restricted host. */
public class CleanupApplicationTest {
    private static LuaCompiler.Result compile(String body) {
        return LuaCompiler.compile("cleanup.lua", "--!nelua\n" + body, Dialect.APPLICATION);
    }

    private static void evaluate(String body, String... expected) {
        var result = compile(body);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> LuaControl.install(g));
            var fn = (LuaFunction) g.loadBytes(((LuaCompiler.Compiled) result).bytecode(), "@cleanup.lua", "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            assertEquals(expected.length, out.narg());
            for (int i = 0; i < expected.length; i++) assertEquals(expected[i], out.arg(i+1).toJavaString());
        } finally {
            g.close();
        }
    }

    @Test public void deferReadsCapturedCellsAtBlockExitInReverseOrder() {
        evaluate("""
                local trace = ""
                local function append(s) trace ..= s end
                do
                    local name = "old"
                    defer append(name)
                    defer do append("B") end
                    name = "A"
                    local name = "shadow"
                    append("C")
                end
                return trace
                """, "CBA");
    }

    @Test public void nestedReturnFreezesOpenResultsBeforeCleanup() {
        evaluate("""
                local trace = ""
                local function values() return trace, nil, false, 7, nil end
                local function run()
                    defer do trace ..= "D" end
                    try
                        try
                            defer do trace ..= "A" end
                            trace = "X"
                            return values()
                        finally trace ..= "B" end
                    finally trace ..= "C" end
                    trace = "wrong"
                end
                local a,b,c,d,e = run()
                return trace,a,b,c,d,e
                """, "XABCD", "X", "nil", "false", "7", "nil");
    }

    @Test public void bareReturnIsDistinctFromFallthrough() {
        evaluate("""
                local count = 0
                local function run(early)
                    try
                        if early then return end
                    finally count += 1 end
                    count += 10
                end
                run(true)
                run(false)
                return count
                """, "12");
        evaluate("try return nil, false, nil finally end", "nil", "false", "nil");
    }

    @Test public void catchReceivesErrorObjectAndReturnsThroughFinally() {
        evaluate("""
                local reason = {}
                local e = "outer"
                local trace = ""
                local function run()
                    try
                        defer do trace ..= "A" end
                        error(reason)
                    catch(e)
                        defer do trace ..= "C" end
                        trace ..= "B"
                        return e == reason, trace
                    finally trace ..= e end
                end
                local ok,s = run()
                return ok,s,trace
                """, "true", "AB", "ABCouter");
    }

    @Test public void failingCleanupStillRunsEarlierDefersAndUnwindsOuterTry() {
        evaluate("""
                local trace = ""
                try
                    try
                        defer do trace ..= "B" end
                        defer do trace ..= "A" error("failure") end
                    finally trace ..= "C" end
                catch(e)
                    trace ..= "D"
                finally trace ..= "E" end
                return trace
                """, "ABCDE");
    }

    @Test public void handlerFailureEscapesToOuterCatchAfterFinally() {
        evaluate("""
                local trace = ""
                local replacement = {}
                try
                    try error("first")
                    catch(e)
                        trace ..= "A"
                        error(replacement)
                    finally trace ..= "B" end
                catch(e)
                    if e == replacement then trace ..= "C" end
                end
                return trace
                """, "ABC");
    }

    @Test public void loopTransfersUnwindOnlyExitedScopes() {
        evaluate("""
                local trace = ""
                for i = 1, 4 do
                    defer do trace ..= "D" end
                    try
                        for j = 1, 2 do trace ..= "A" break end
                        if i == 1 then continue end
                        if i == 3 then error("stop") end
                    catch(e)
                        trace ..= "C"
                        break
                    finally trace ..= "F" end
                    trace ..= "X"
                end
                return trace
                """, "AFDAFXDACFD");
    }

    @Test public void nestedProtectionForwardsOnlyJumpsThatLeaveIt() {
        evaluate("""
                local trace = ""
                for i = 1, 3 do
                    try
                        try
                            if i == 1 then continue end
                            break
                        finally trace ..= "I" end
                    finally
                        while true do
                            try break finally trace ..= "O" end
                        end
                    end
                    trace ..= "X"
                end
                return trace
                """, "IOIO");
    }

    @Test public void compiledPageSuspendsInBothProtectedBodyAndHandler() throws Exception {
        var result = compile("""
                local state = {trace = ""}
                local function request()
                    try
                        defer do state.trace ..= "D" end
                        local key = await("request")
                        error({key = key})
                    catch(e)
                        return await(e.key)
                    finally
                        state.trace ..= "F"
                    end
                end
                local a,b = request()
                return a,b,state.trace
                """);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        var bytes = ((LuaCompiler.Compiled) result).bytecode();
        var completed = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        var failures = new LinkedBlockingQueue<Throwable>();
        try (var page = new LuaPage(1, 1, failures::add,
                g -> g.set("entry", g.loadBytes(bytes, "@cleanup.lua", "b", g).arg1()),
                (key, reply) -> {
                    if ("request".equals(key)) reply.success("recover");
                    else reply.success(key, false);
                    return null;
                })) {
            page.call("entry", new Object[0], 0, completed::add);
            var out = completed.poll(5, TimeUnit.SECONDS);
            assertNotNull(out);
            assertTrue(failures.toString(), failures.isEmpty());
            assertArrayEquals(new Object[]{"recover", false, "DF"}, out.value);
        }
    }

    @Test public void illegalCleanupTransfersFailBeforeExecution() {
        for (String body : new String[] {
                "try local n = 1 end",
                "defer local x = 1",
                "defer do return 42 end",
                "try return 1 finally return 2 end",
                "while true do try break finally continue end end",
                "while true do defer do break end end"
        }) {
            assertTrue(body, compile(body) instanceof LuaCompiler.Failure);
        }
    }
}
