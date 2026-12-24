package com.nekolaska.compiler;

import com.nekolaska.host.LuaControl;
import com.nekolaska.language.PhoneBundle;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.lib.ApplicationLibraries;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class DynamicClassTryTest {
    private static void compare(String body) {
        BackendParity.compareWithHost("mixed.lua", "--!nelua\n" + body,
                g -> g.runGuarded(() -> {
                    ApplicationLibraries.installPage(g);
                    LuaControl.install(g);
                }), BackendParity.DIRECT,
                (g, name, source) -> new DynamicClassTest.Loader().run(g, source));
    }

    @Test public void fallthroughBareReturnAndNilTupleRemainDistinct() {
        compare("""
                local trace=''
                local function run(early)
                    try
                        if early then return end
                        trace..='T'
                    catch(e) trace..='wrong'
                    finally trace..='F' end
                    trace..='X'
                    return nil
                end
                assert(select('#',run(true))==0 and select('#',run(false))==1)
                assert(trace=='FTFX')
                try return trace,nil,false,nil finally end
                """);
        compare("try return finally end return 1");
        compare("try error('ignored') catch(e) end return 42");
    }

    @Test public void nestedReturnFreezesOpenTupleBeforeAllCleanups() {
        compare("""
                local trace=''
                local function values()
                    trace..='V'
                    return trace,nil,false,7,nil
                end
                local function run()
                    defer do trace..='D' end
                    try
                        try
                            defer do trace..='A' end
                            return values()
                        finally trace..='B' end
                    finally trace..='C' end
                end
                local function check(...)
                    assert(trace=='VABCD' and select('#',...)==5 and (...)=='V')
                    return trace,...
                end
                return check(run())
                """);
    }

    @Test public void catchKeepsOriginalObjectAndFinallySeesOuterBinding() {
        compare("""
                local e,reason,trace='outer',{},''
                local read
                local function run()
                    try
                        defer do trace..='A' end
                        error(reason)
                    catch(e)
                        read=function() return e end
                        defer do trace..='C' end
                        trace..='B'
                        return e==reason,trace,nil
                    finally trace..=e end
                end
                local function check(...)
                    assert(read()==reason and e=='outer' and trace=='ABCouter')
                    assert(select('#',...)==3 and (...) and select(2,...)=='AB')
                    return trace,...
                end
                return check(run())
                """);
    }

    @Test public void deferredFailureReplacesBodyErrorAndHandlerFailureReachesOuterCatch() {
        compare("""
                local body,cleanup,handler={},{},{}
                local trace=''
                try
                    try
                        defer do trace..='B' end
                        defer do trace..='A' error(cleanup) end
                        error(body)
                    catch(e)
                        if e==cleanup then trace..='C' end
                        error(handler)
                    finally trace..='D' end
                catch(e)
                    if e==handler then trace..='E' end
                finally trace..='F' end
                assert(trace=='ABCDEF')
                return trace
                """);
    }

    @Test public void finallyFailureOverridesPendingReturnOrErrorBeforeOuterDefer() {
        compare("""
                local original,replacement,trace={},{},''
                local function run(fail)
                    defer do trace..='D' end
                    try
                        if fail then error(original) end
                        return 42,nil
                    finally
                        trace..='F'
                        error(replacement)
                    end
                end
                local a,x=pcall(run,false)
                local b,y=pcall(run,true)
                assert(not a and not b and x==replacement and y==replacement and trace=='FDFD')
                return a,b,trace
                """);
    }

    @Test(timeout = 10000) public void nestedTransfersUnwindOnlyScopesBetweenJumpAndLoop() {
        compare("""
                local trace=''
                for i=1,4 do
                    defer do trace..='D' end
                    try
                        try
                            while true do trace..='A' break end
                            if i==1 then continue end
                            if i==3 then error('stop') end
                        catch(e)
                            trace..='C'
                            break
                        finally trace..='B' end
                    finally trace..='F' end
                    trace..='X'
                end
                assert(trace=='ABFDABFXDACBFD')
                return trace
                """);
    }

    @Test(timeout = 10000) public void handlerContinueAndBodyBreakKeepEnclosingTryLive() {
        compare("""
                local trace=''
                try
                    for i=1,3 do
                        try
                            if i==1 then error({}) end
                            break
                        catch(e)
                            defer do trace..='C' end
                            continue
                        finally trace..=i end
                        trace..='wrong'
                    end
                    trace..='X'
                finally trace..='F' end
                assert(trace=='C12XF')
                return trace
                """);
    }

    @Test public void genericLoopClosesFourthValueBetweenBodyDeferAndFinally() {
        compare("""
                local trace,reason='',{}
                local guard=setmetatable({},{__close=function(self,err)
                    if err==reason then trace..='G' end
                end})
                try
                    for k,v in next,{a=1},nil,guard do
                        defer do trace..='D' end
                        error(reason)
                    end
                catch(e)
                    if e==reason then trace..='C' end
                finally trace..='F' end
                assert(trace=='DGCF')
                return trace
                """);
    }

    @Test public void closeSignalBypassesCatchAndKeepsItsIdentityThroughCleanup() {
        var g = LuaPlatform.bareGlobals();
        var trace = new StringBuilder();
        var signal = new LuaThread.CloseSelf(null);
        try {
            g.runGuarded(() -> g.set("error", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    String event = args.arg1().checkJavaString();
                    trace.append(event);
                    if (event.equals("X")) throw signal;
                    return LuaValue.NONE;
                }
            }));
            var failure = assertThrows(LuaThread.CloseSelf.class, () -> new DynamicClassTest.Loader().run(g, """
                    defer error('O')
                    try
                        defer error('D')
                        error('X')
                    catch(e) error('C')
                    finally error('F') end
                    """));
            assertSame(signal, failure);
            assertEquals("XDFO", trace.toString());
        } finally { g.close(); }
    }

    @Test public void finallyFailurePointsAtTheThrowingLine() {
        var g = LuaPlatform.bareGlobals();
        try {
            var error = assertThrows(LuaError.class, () -> new DynamicClassTest.Loader().run(g,
                    "-- 😀\r\ntry return 42\r\nfinally\r\n local v=nil+1\r\nend"));
            assertTrue(error.getMessage(), error.getMessage().startsWith("mixed.lua:4: "));
        } finally { g.close(); }
    }

    @Test public void automaticClassRunsProtectedModuleFromVmEntry() throws IOException {
        var files = Map.of("main.lua", "return require('protected')".getBytes(UTF_8),
                "protected.lua", """
                        --!nelua
                        return function(t)
                            defer do t.done=true end
                            try return t.value finally t.closed=true end
                        end
                        """.getBytes(UTF_8));
        var loader = new AutomaticModulesTest.Loader();
        var choices = new HashMap<String, String>();
        var assets = PhoneBundle.compileAuto(files, loader, () -> false, AutoClassPolicy::rejection, choices::put);
        assertEquals(files.keySet(), choices.keySet());
        assertNotNull(choices.get("main.lua"));
        assertNull(choices.get("protected.lua"));
        assertFalse(assets.containsKey("assets/protected.luac"));
        var modules = ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get("assets/" + path)), loader);
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> LuaControl.install(g));
            modules.install(g);
            var result = g.execute("local f=require('main') local t={value=42} return f(t),t.closed,t.done");
            assertEquals(3, result.narg());
            assertEquals(42L, result.arg1().tolong());
            assertTrue(result.arg(2).checkboolean());
            assertTrue(result.arg(3).checkboolean());
        } finally { g.close(); }
    }

    @Test public void pageOwnerKeepsEvenSimpleSynchronousTryOnVm() throws IOException {
        var files = Map.of("main.lua", "return require('data')".getBytes(UTF_8),
                "data.lua", "--!nelua\nreturn function(x) try return x finally end end".getBytes(UTF_8));
        var choices = new HashMap<String, String>();
        var assets = PhoneBundle.compileAuto(files, (path, input) -> { throw new AssertionError(path); },
                () -> false, AutoClassPolicy::ownerRejection, choices::put);
        assertNotNull(choices.get("data.lua"));
        var direct = PhoneBundle.compileDirect(files);
        assertEquals(direct.keySet(), assets.keySet());
        direct.forEach((path, bytes) -> assertArrayEquals(path, bytes, assets.get(path)));
    }
}
