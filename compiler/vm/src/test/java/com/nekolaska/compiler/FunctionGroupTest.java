package com.nekolaska.compiler;

import com.nekolaska.editor.LuaLocalLowering.Dialect;
import com.nekolaska.language.PhoneBundle;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Map;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class FunctionGroupTest {
    private static final String INC = "local function inc(x) return x+1 end ";
    private static final String SUM = "(n) local s=0 for i=1,n do s=s+inc(i) end return s end ";

    private static CompilerInput.Locals bind(String source) {
        var input = Preparation.prepare(source, Dialect.APPLICATION).getInput();
        assertTrue(source, input instanceof CompilerInput.Locals);
        return (CompilerInput.Locals) input;
    }

    private static final class Loader extends ClassLoader {
        Loader() { super(FunctionGroupTest.class.getClassLoader()); }
        String emit(String path, CompilerInput.Locals input) {
            var artifact = PhoneClassCompiler.emit(path, input);
            byte[] bytes = artifact.bytecode();
            return defineClass(artifact.binaryName(), bytes, 0, bytes.length).getSimpleName();
        }
        ModuleBundle build(String source) throws Exception {
            var split = FunctionPartition.planGroup("main.lua", bind(source), AutoClassPolicy::rejection);
            assertNotNull(source, split);
            assertEquals(2, split.getCount());
            var name = emit("main.lua", split.getCompanionInput());
            var assets = Map.of("main.luac", PhoneDirect.emit("main.lua", split.getVm()),
                    "modules.list", ("main.lua\t+" + name + "\n").getBytes(UTF_8));
            return ModuleBundle.packaged(path -> new ByteArrayInputStream(assets.get(path)), this);
        }
    }

    @Test public void namedAndAnonymousReducersShareOneGeneratedClass() throws Exception {
        for (String exit : List.of("return function" + SUM, "local function sum" + SUM + "return sum",
                "local sum=function" + SUM + "return sum")) {
            var loader = new Loader();
            var bundle = loader.build(INC + exit);
            var g = LuaPlatform.bareGlobals();
            try {
                bundle.install(g);
                var result = g.execute("local sum=require('main') return sum, sum(500),sum(0),sum==require('main')");
                assertSame(loader, result.arg1().getClass().getClassLoader());
                assertEquals(125750, result.arg(2).tolong());
                assertEquals(0, result.arg(3).tolong());
                assertTrue(result.arg(4).checkboolean());
                assertTrue(g.get("__nl_aot:main.lua").isnil());
            } finally { g.close(); }
        }
    }

    @Test public void groupedScoringChecksEveryInvocationOfTheVmExport() throws Exception {
        var bundle = new Loader().build("""
                local function score(points:Int, weight:Float) return points*weight+0.5 end
                return function(n, weight:Float)
                    local rate=weight
                    local total=0.0
                    for i=1,n do total+=score(i,rate) end
                    return total
                end
                """);
        var g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            var result = g.execute("local f=require('main') return f(500,1.25),f(3,2),f(3,-0.5),f(0,nil)");
            assertEquals(156812.5, result.arg(1).todouble(), 0.0);
            assertEquals(13.5, result.arg(2).todouble(), 0.0);
            assertEquals(-1.5, result.arg(3).todouble(), 0.0);
            assertEquals(0.0, result.arg(4).todouble(), 0.0);
        } finally { g.close(); }
    }

    @Test public void initializationAndEscapesObserveOneClosurePerBinding() throws Exception {
        var bundle = new Loader().build("""
            local name,path=...
            local inc=function(x) return x+1 end
            local alias=inc
            local first=inc(40)
            local function apply(x) return inc,inc(x),nil end
            return {name,path,alias,first,apply}
            """);
        var g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            var out = g.execute("local t=require('main') return t[1],t[2],t[3],t[5](t[4])");
            assertEquals(6, out.narg());
            assertEquals("main", out.arg(1).checkJavaString());
            assertEquals("main.lua", out.arg(2).checkJavaString());
            assertSame(out.arg(3), out.arg(4));
            assertEquals(42, out.arg(5).tolong());
            assertTrue(out.arg(6).isnil());
        } finally { g.close(); }
    }

    @Test public void automaticLoopPrefersCompleteTransitiveChainOverEarlierColdPair() throws Exception {
        String source = INC + """
                local function cold(x) return inc(x) end
                local function left(x) return inc(x)+1 end
                local function right(x) return inc(x)*2 end
                local function sum(n)
                    local s = 0
                    for i=1,n do s=s+left(i)+right(i) end
                    return s,inc,nil
                end
                return {sum,inc,cold}
                """;
        var input = bind(source);
        var split = FunctionPartition.planAuto("main.lua", input, AutoClassPolicy::rejection);
        assertNotNull(split);
        assertEquals(4, split.getCount());
        assertSame(input.getBody().get(1), split.getVm().getBody().get(1));
        var loader = new Loader();
        var snapshot = Map.of("main.lua", source.getBytes(UTF_8));
        var mixed = PhoneBundle.compileAuto(snapshot, loader::emit, () -> false,
                AutoClassPolicy::rejection, (path, reason) -> {});
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(mixed.get("assets/" + path)), loader);
        var g = LuaPlatform.bareGlobals();
        try {
            bundle.install(g);
            var out = g.execute("local t=require('main') return t[1],t[2],t[3],t[1](3)");
            assertSame(loader, out.arg(1).getClass().getClassLoader());
            assertSame(loader, out.arg(2).getClass().getClassLoader());
            assertNotSame(loader, out.arg(3).getClass().getClassLoader());
            assertEquals(30, out.arg(4).tolong());
            assertSame(out.arg(2), out.arg(5));
            assertEquals(6, out.narg());
            assertTrue(out.arg(6).isnil());
        } finally { g.close(); }
    }

    @Test public void automaticGroupingRequiresALoopBodyCallAndNoReassignedDependency() {
        for (String source : List.of(
                INC + "return function(n) return inc(n) end",
                INC + "return function(n) local s=0 for i=1,inc(n) do s+=i end return s end",
                INC + "local function unused" + SUM + "return inc",
                INC + "local function alter() inc=nil end return function" + SUM,
                INC + "local function step(x) return inc(x) end step=inc " +
                        "return function(n) local s=0 for i=1,n do s=s+step(i) end return s end")) {
            var split = FunctionPartition.planAuto("main.lua", bind(source), AutoClassPolicy::rejection);
            assertNotNull(source, split);
            assertEquals(source, 1, split.getCount());
        }
        assertNull(FunctionPartition.planAuto("main.lua", bind(INC + "return function" + SUM),
                AutoClassPolicy::ownerRejection));
    }

    @Test public void unsafeGroupsAreDeclinedBeforeEmission() {
        for (String source : List.of(
                INC + "inc=function(x) return x end return function" + SUM,
                INC + "local function mutate() inc=nil end return function" + SUM,
                INC + "local function sum" + SUM + "sum=nil return sum",
                INC + "local x=1 return function(n) return inc(n)+x end",
                INC + "return function(n) return inc(n),require('other') end",
                INC + "return function(f) return inc(f()) end",
                INC + "local function sum(n) return inc(sum(n)) end return sum",
                INC + "return function(n) inc=nil return inc(n) end")) {
            assertNull(source, FunctionPartition.planGroup("main.lua", bind(source), AutoClassPolicy::rejection));
        }
        assertNull(FunctionPartition.planGroup("main.lua", bind(INC + "return function" + SUM),
                AutoClassPolicy::ownerRejection));
    }
}
