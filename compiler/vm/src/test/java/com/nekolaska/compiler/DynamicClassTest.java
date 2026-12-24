package com.nekolaska.compiler;

import com.nekolaska.runtime.PageJavaContext;
import com.nekolaska.editor.LuaLocalLowering.Dialect;
import org.junit.Test;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import static org.junit.Assert.*;

public class DynamicClassTest {
    static final class Loader extends ClassLoader {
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

    @Test public void onlyInternedLiteralsAreSharedAcrossCalls() {
        var g = LuaPlatform.bareGlobals();
        try {
            String longText = "界".repeat(41);
            var f = new Loader().run(g, "return function() return '网络', '\\255\\0', '" + longText + "' end")
                    .arg1().checkfunction();
            var a = g.invoke(f, LuaValue.NONE);
            var b = g.invoke(f, LuaValue.NONE);
            assertEquals("网络", a.arg1().checkJavaString());
            assertSame(a.arg1(), b.arg1());
            assertArrayEquals(new byte[]{-1, 0}, b.arg(2).checkstring().bytes());
            assertEquals(longText, b.arg(3).checkJavaString());
            assertNotSame(a.arg(3), b.arg(3));
        } finally { g.close(); }
    }

    @Test public void compareMixedValuesWithRuntime() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (String code : List.of(
                    "return ...",
                    "local x=3 local function f() x=x+1 return x end local function read() return x end x=9 return f(),read(),f()",
                    "local function f(n) if n<2 then return 1 end return n*f(n-1) end return f(5)",
                    "local even,odd function even(n) return n==0 or odd(n-1) end function odd(n) return n~=0 and even(n-1) end return odd(5),even(6)",
                    "local function make(n) return function() return function(i) n=n+i return n end end end local a=make(2) local b=make(9) return a()(3),b()(4),a()(1)",
                    "local a,b=1,2 local function swap() a,b=b,a end swap() return a,b",
                    "local x=5 local x=function() return x end return x()",
                    "local i,t=0,{} while i<3 do i=i+1 local n=i t[i]=function() n=n+1 return n end end return t[1](),t[3](),t[1]()",
                    "local i,t=0,{} repeat local n=i i=i+1 t[i]=function() return n,i end until i==3 return t[1](),t[3]()",
                    "local a = 9 return ~a, ~0, ~(-1), ~3.0, ~(a << 2), a ~ ~a",
                    "local t={n=0} function t:add(x) self.n=self.n+x return self.n,nil end t:add(2) return t:add(3)",
                    "local t={x=7} function t:get() return self.x,4 end return (t:get()),t:get()",
                    """
                    local t={trace=''}
                    function t:read(...) return self.trace,... end
                    local function receiver(x) x.trace=x.trace..'r' return x end
                    local function args(x) x.trace=x.trace..'a' x.read=nil return false,3,nil end
                    return receiver(t):read(args(t))
                    """,
                    "local function f() return 1,nil,3 end local t={42,f()} return t[1],t[2],t[3],t[4]",
                    "local function f(a,...) local t={flag=a,...} return t.flag,t[1],t[2],t[3] end return f(9,false,nil,4)",
                    "local function f(...) local t={1,...} return t[1],t[2] end return f()",
                    "local function f() return 1,2 end local t={(f())} return t[1],t[2]",
                    "local function f(a,...) return a,(...),... end return f(1,2,nil,false,nil)",
                    "local function f(...) return ... end return f()",
                    "local f=function(a,b,...) return ...,a,b end return f(1)",
                    "local function f(a,...) local x,y=... return x,y,... end return f(1,2,3)",
                    "local x = 1.5 local a,b = '中文😀',3 x = -x * b return a .. x, x, nil",
                    "local x,y = 1,2 while x < 4 do x,y=x+1,y+0.5 end return x,y,x>=y,not false",
                    "local a = false if a then a=1 else a='ok' end return a, false or a, 0 and false",
                    "local t={name='a',n=2} return t.name, t['n']/4, 'a\\255\\000', nil",
                    "local t={1,2,name='old'} local k=1 k,t[k],t.name=2,4,'new' return k,t[1],t[2],t.name",
                    "local t={} t.x,t['x']=1,2 local a=0 a,a=3,4 return t.x,a",
                    "local t={a=7} local old=t t,t.a={},8 return old.a,t.a",
                    "local k='b' local t={[k]=5,a=8} t.a,t[k]=t[k] return t.a,t.b",
                    "local function pair() return 3,4 end local t={} t.x,t[1]=pair() return t.x,t[1]",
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

    @Test(timeout = 10000) public void loopTransfersMatchVmAndPreserveLexicalTargets() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (String code : List.of(
                    """
                    local n,done,sum = 0,99,0
                    repeat
                        n = n+1
                        local done = n >= 3
                        if n > 4 then break end
                        do
                            local done = n == 2
                            if not done then continue end
                        end
                        sum = sum+n
                    until done
                    return n,done,sum
                    """,
                    """
                    local n,total = 0,0
                    while n < 4 do
                        n = n+1
                        if n == 2 then continue end
                        local i = 0
                        repeat
                            i = i+1
                            if i == 1 then continue end
                            if i == 3 then break end
                            total = total+n
                        until false
                        if n == 3 then break end
                        total = total+10
                    end
                    return n,total
                    """,
                    """
                    local function f(n)
                        repeat
                            if n == 0 then break end
                            n = n-1
                            if n == 1 then return n end
                        until n == 0
                        return 0
                    end
                    return f(3), f(0)
                    """,
                    "local t=nil repeat break until t.invalid return 7")) {
                var result = LuaCompiler.compile("loops.lua", code, Dialect.APPLICATION);
                assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
                var fn = (LuaFunction) g.loadBytes(((LuaCompiler.Compiled) result).bytecode(), "@loops.lua", "b", g).arg1();
                Varargs expected = g.invoke(fn, LuaValue.NONE);
                Varargs actual = new Loader().run(g, code);
                assertEquals(code, expected.narg(), actual.narg());
                for (int i = 1; i <= expected.narg(); i++) assertEquals(code, expected.arg(i), actual.arg(i));
            }
        } finally { g.close(); }
    }

    @Test public void expressionsEvaluateOnlyTheSelectedPathAndKeepOneValue() {
        var g = LuaPlatform.bareGlobals();
        try {
            var out = new Loader().run(g, """
                    --!nelua
                    local state={hits=0}
                    local function tick(t, n) t.hits=t.hits+1 return n,99 end
                    local hit = when tick(state, 2)
                        case tick(state, 1), tick(state, 2), tick(state, 3) then tick(state, false)
                        default tick(state, 4)
                    end
                    local miss = when false case nil then 1 default 17 end
                    return hit, miss, state.hits, if hit then tick(state, 8) else tick(state, 5)
                    """);
            assertEquals(4, out.narg());
            assertEquals(LuaValue.FALSE, out.arg1());
            assertEquals(17L, out.arg(2).tolong());
            assertEquals(4L, out.arg(3).tolong());
            assertEquals(5L, out.arg(4).tolong());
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

    @Test public void guardedCallsSkipArgumentsAndPreserveResultCount() {
        var g = LuaPlatform.bareGlobals();
        try {
            var out = new Loader().run(g, """
                    --!nelua
                    local n = nil
                    local t = {pair=function(x) return x,false,nil end}
                    n?.missing(java.bind("skip"))
                    return n?.missing(java.bind("skip")), (t?.pair(7)), t?.pair(8)
                    """);
            assertEquals(5, out.narg());
            assertTrue(out.arg1().isnil());
            assertEquals(7, out.arg(2).tolong());
            assertEquals(8, out.arg(3).tolong());
            assertEquals(LuaValue.FALSE, out.arg(4));
            assertTrue(out.arg(5).isnil());
            var nil = new Loader().run(g, "--!nelua\nlocal n=nil return n?.missing()");
            assertEquals(1, nil.narg());
            assertTrue(nil.arg1().isnil());
        } finally { g.close(); }
    }

    @Test public void unaryFallbackInvokesMetamethodWithRepeatedOperand() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var operand = new LuaTable();
                operand.setmetatable(g.execute("return {__bnot=function(a,b) return a==b,2 end, __unm=function() return 17 end}").arg1());
                g.set("java", operand);
            });
            var out = new Loader().run(g, "return ~java, -java");
            assertEquals(2, out.narg());
            assertEquals(LuaValue.TRUE, out.arg1());
            assertEquals(17L, out.arg(2).tolong());
        } finally { g.close(); }
    }

    @Test public void invalidMethodAndUnaryOperandFailAtRuntime() {
        var g = LuaPlatform.bareGlobals();
        try {
            for (String code : List.of("local t={} return t:missing()", "return ~false", "return ~1.5")) {
                assertThrows(code, LuaError.class, () -> g.execute(code));
                assertThrows(code, LuaError.class, () -> new Loader().run(g, code));
            }
        } finally { g.close(); }
    }

    @Test public void bridgeUsesCallerContextAndExactSignatures() {
        var g = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> fail());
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
        for (String text : List.of("return await('tick')", "return require(name)",
                "local function f() return 1,2 end return {[1]=3,f()}", "return {1,[1]=3}",
                "local a=1 return function() return outside+a end", "return ui"))
            assertTrue(text, JvmClassBackend.compileDynamic("bad.lua", text) instanceof LuaCompiler.Failure);
        assertTrue(JvmClassBackend.compile("old.lua", "return 1.5") instanceof LuaCompiler.Failure);
    }

    @Test public void exportedClosuresShareCellsAfterCreatorReturns() {
        var g = LuaPlatform.bareGlobals();
        try {
            var out = new Loader().run(g, "local x return function(v) x=v end,function() return x end");
            var set = out.arg1().checkfunction();
            var get = out.arg(2).checkfunction();
            assertEquals(1, get.gcRefs().length);
            assertSame(set.gcRefs()[0], get.gcRefs()[0]);
            assertTrue(g.invoke(get, LuaValue.NONE).arg1().isnil());
            var table = new LuaTable();
            g.invoke(set, table);
            assertSame(table, g.invoke(get, LuaValue.NONE).arg1());
        } finally { g.close(); }
    }

    @Test public void compoundEvaluatesAddressAndOldValueOnceBeforeRhs() {
        var g = LuaPlatform.bareGlobals();
        try {
            var result = new Loader().run(g, """
                    --!nelua
                    local function receiver(t) t.trace = t.trace .. 'r' return t end
                    local function key(t) t.trace = t.trace .. 'k' return 'x' end
                    local function rhs(t) t.trace = t.trace .. 'v' t.x=99 return 5 end
                    local t={x=4,trace=''}
                    receiver(t)[key(t)] += rhs(t)
                    t.x <<= 1
                    t.x //= 4
                    return t.trace,t.x
                    """);
            assertEquals("rkv", result.arg1().toJavaString());
            assertEquals(4L, result.arg(2).tolong());
        } finally { g.close(); }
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
