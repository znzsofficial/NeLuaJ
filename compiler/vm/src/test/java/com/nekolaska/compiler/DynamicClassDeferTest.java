package com.nekolaska.compiler;

import com.nekolaska.host.LuaControl;
import com.nekolaska.language.PhoneBundle;
import org.junit.Test;
import org.luajvm.lib.ApplicationLibraries;

import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class DynamicClassDeferTest {
    private static void compare(String body) {
        BackendParity.compareWithHost("defer.lua", "--!nelua\n" + body,
                g -> g.runGuarded(() -> {
                    ApplicationLibraries.installPage(g);
                    LuaControl.install(g);
                }), BackendParity.DIRECT,
                (g, name, source) -> new DynamicClassTest.Loader().run(g, source));
    }

    @Test public void fallthroughReadsTheCapturedBindingWhenCleanupRuns() {
        compare("""
                local trace=''
                local function add(x) trace=trace..x end
                do
                    local x='old'
                    defer add(x)
                    defer do add('B') x='A' end
                    local x='C'
                    if false then defer add('never') end
                    add(x)
                end
                assert(trace=='CBA')
                return trace
                """);
    }

    @Test(timeout = 10000) public void nestedJumpsCleanOnlyExitedScopesOncePerIteration() {
        compare("""
                local trace=''
                do
                    defer do trace=trace..'Z' end
                    for i=1,4 do
                        defer do trace=trace..i end
                        while true do
                            defer do trace=trace..'W' end
                            break
                        end
                        if i==1 then
                            defer do trace=trace..'C' end
                            continue
                        end
                        if i==3 then
                            defer do trace=trace..'B' end
                            break
                        end
                        trace=trace..'X'
                    end
                    assert(trace=='WC1WX2WB3')
                end
                assert(trace=='WC1WX2WB3Z')
                return trace
                """);
    }

    @Test(timeout = 10000) public void repeatTestsBeforeClosingTheIterationAndCanBeSelectedAutomatically() {
        String body = """
                local trace,n='',0
                local function done()
                    trace=trace..'T'
                    return n==2
                end
                repeat
                    n+=1
                    defer do trace=trace..n end
                    if n==1 then continue end
                until done()
                assert(trace=='T1T2')
                return trace
                """;
        var input = Preparation.prepare(body, com.nekolaska.editor.LuaLocalLowering.Dialect.APPLICATION).getInput();
        assertNull(AutoClassPolicy.rejection((CompilerInput.Locals) input));
        compare(body);
    }

    @Test public void returnFreezesOpenResultsBeforeUnwindingNestedScopes() {
        compare("""
                local trace=''
                local function values()
                    trace=trace..'V'
                    return trace,nil,false,7,nil
                end
                local function run()
                    defer do trace=trace..'O' end
                    do
                        defer do trace=trace..'I' end
                        return values()
                    end
                end
                local function check(...)
                    assert(trace=='VIO' and select('#',...)==5 and (...)=='V')
                    return trace,...
                end
                return check(run())
                """);
    }

    @Test public void failureReplacesReturnOrBodyErrorAndOlderCleanupsStillRun() {
        compare("""
                local trace=''
                local body,inner,outer={},{},{}
                local function run(fail)
                    defer do trace=trace..'A' end
                    defer do trace=trace..'B' error(outer) end
                    do
                        defer do trace=trace..'C' error(inner) end
                        if fail then error(body) end
                        return 42
                    end
                end
                local a,x=pcall(run,false)
                local b,y=pcall(run,true)
                assert(not a and not b and x==outer and y==outer and trace=='CBACBA')
                return a,b,trace
                """);
    }

    private static final String RANGE = """
            local trace,reason='',nil
            local function step(limit,i)
                if i<limit then return i+1 end
            end
            local function range(tag)
                local guard=setmetatable({},{__close=function(self,err)
                    trace=trace..tag
                    reason=err
                end})
                return step,3,0,guard
            end
            """;

    @Test(timeout = 10000) public void continueKeepsFourthValueLiveAndBreakClosesAfterBody() {
        compare(RANGE + """
                do
                    defer do trace=trace..'Z' end
                    for i in range('G') do
                        defer do trace=trace..i end
                        if i==1 then continue end
                        break
                    end
                    assert(trace=='12G' and reason==nil)
                end
                assert(trace=='12GZ')
                return trace
                """);
    }

    @Test(timeout = 10000) public void returnInterleavesFourthValuesAndDefersInRegistrationOrderReversed() {
        compare(RANGE + """
                local function run()
                    defer do trace=trace..'Z' end
                    for i in range('O') do
                        defer do trace=trace..'A' end
                        for j in range('I') do
                            defer do trace=trace..'B' end
                            return trace,i,j
                        end
                    end
                end
                local before,i,j=run()
                assert(before=='' and trace=='BIAOZ' and i==1 and j==1)
                return before,trace,i,j
                """);
    }

    @Test(timeout = 10000) public void failedContinuePassesReplacementToFourthValueAndAbortsLoop() {
        compare(RANGE + """
                local failure={}
                local function run()
                    defer do trace=trace..'Z' end
                    for i in range('G') do
                        defer do trace=trace..i error(failure) end
                        continue
                    end
                end
                local ok,err=pcall(run)
                assert(not ok and err==failure and reason==failure and trace=='1GZ')
                return ok,trace
                """);
    }

    @Test public void suspendingModulesWithAndWithoutTryKeepVmBytecode() throws IOException {
        var files = Map.of("main.lua", "return require('protected')".getBytes(UTF_8),
                "protected.lua", """
                        --!nelua
                        local async function read(t)
                            defer do t.done=true end
                            try return await Task.request('read') finally t.closed=true end
                        end
                        return read
                        """.getBytes(UTF_8),
                "suspended.lua", """
                        --!nelua
                        local async function read(t)
                            defer do t.done=true end
                            return await Task.request('read')
                        end
                        return read
                        """.getBytes(UTF_8));
        var choices = new HashMap<String, String>();
        var assets = PhoneBundle.compileAuto(files, (path, input) -> { throw new AssertionError(path); },
                () -> false, AutoClassPolicy::rejection, choices::put);
        assertEquals(files.keySet(), choices.keySet());
        choices.forEach((path, reason) -> assertNotNull(path, reason));
        var direct = PhoneBundle.compileDirect(files);
        assertEquals(direct.keySet(), assets.keySet());
        direct.forEach((path, bytes) -> assertArrayEquals(path, bytes, assets.get(path)));
    }

    @Test public void pageOwnerKeepsSynchronousDeferOnVm() throws IOException {
        var files = Map.of("main.lua", "return require('data')".getBytes(UTF_8),
                "data.lua", "--!nelua\nreturn function(x) defer do x=0 end return x end".getBytes(UTF_8));
        var choices = new HashMap<String, String>();
        var assets = PhoneBundle.compileAuto(files, (path, input) -> { throw new AssertionError(path); },
                () -> false, AutoClassPolicy::ownerRejection, choices::put);
        assertNotNull(choices.get("data.lua"));
        assertTrue(assets.containsKey("assets/data.luac"));
    }
}
