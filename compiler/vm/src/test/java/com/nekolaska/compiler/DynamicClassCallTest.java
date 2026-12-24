package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class DynamicClassCallTest {
    public static final class Receiver {
        public String choose() { return "empty"; }
        public String choose(Receiver value) { return this == value ? "same" : "other"; }
    }

    @Test public void boundJavaMethodsOnlyDropTheImplicitColonArgument() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> g.set("java", Coercion.toLua(g, new Receiver())));
            var result = new DynamicClassTest.Loader().run(g, """
                    local x = java
                    local detached = x.choose
                    local function pass() return x end
                    return x:choose(), x.choose(x), x:choose(x), detached(x), x?.choose(x), x:choose(pass())
                    """);
            assertEquals(6, result.narg());
            assertEquals("empty", result.arg1().checkJavaString());
            for (int i = 2; i <= 6; i++) assertEquals("argument " + i, "same", result.arg(i).checkJavaString());
        } finally { g.close(); }
    }

    @Test public void colonRetainsTheLuaReceiverAcrossArgumentEffectsAndOpenReturns() {
        var g = LuaPlatform.bareGlobals();
        try {
            var result = new DynamicClassTest.Loader().run(g, """
                    local t = {f = function(self, ...) return self.value, ... end, value = 17}
                    local calls = 0
                    local function get() calls += 1 return t end
                    local function args() t.f = nil return calls, nil end
                    return get():f(args())
                    """);
            assertEquals(3, result.narg());
            assertEquals(17, result.arg1().tolong());
            assertEquals(1, result.arg(2).tolong());
            assertTrue(result.arg(3).isnil());
        } finally { g.close(); }
    }

    @Test public void binaryFallbackChecksBothOperandsAndKeepsOnlyFirstReturn() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var target = new LuaTable();
                target.setmetatable(g.execute("return {__add=function(a,b) return 42,99 end}").arg1());
                g.set("java", target);
            });
            var result = new DynamicClassTest.Loader().run(g, "return 1 + java, java + 2");
            assertEquals(2, result.narg());
            assertEquals(42, result.arg1().tolong());
            assertEquals(42, result.arg(2).tolong());
        } finally { g.close(); }
    }

    @Test public void escapedClosureDispatchesChainedCallWithOpenTail() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var target = new LuaTable();
                var proxy = new LuaTable();
                proxy.setmetatable(g.execute("""
                        return {__call=function(proxy, target, f, ...)
                            return proxy~=target, f(...)
                        end}
                        """).arg1());
                var meta = new LuaTable();
                meta.set("__call", proxy);
                target.setmetatable(meta);
                g.set("java", target);
            });
            var factory = new DynamicClassTest.Loader().run(g, """
                    local target,n=java,0
                    local function add(x,...) n=n+x return n,... end
                    return function(...) return target(add,...) end
                    """).arg1().checkfunction();
            for (long n : new long[]{3L, 6L}) {
                var result = g.invoke(factory, LuaValue.varargsOf(LuaInteger.valueOf(3L), LuaValue.NIL));
                assertEquals(3, result.narg());
                assertEquals(LuaValue.TRUE, result.arg1());
                assertEquals(n, result.arg(2).tolong());
                assertTrue(result.arg(3).isnil());
            }
        } finally { g.close(); }
    }

    @Test public void methodAndSafeCallKeepDistinctReceiverRules() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var target = new LuaTable();
                target.setmetatable(g.execute("return {__call=function(self,...) return ... end}").arg1());
                g.set("java", target);
            });
            var result = new DynamicClassTest.Loader().run(g, """
                    --!nelua
                    local t={f=java}
                    local self,x=t:f(42)
                    return self==t,x,t?.f(false,nil)
                    """);
            assertEquals(4, result.narg());
            assertEquals(LuaValue.TRUE, result.arg1());
            assertEquals(42L, result.arg(2).tolong());
            assertEquals(LuaValue.FALSE, result.arg(3));
            assertTrue(result.arg(4).isnil());
        } finally { g.close(); }
    }

    @Test public void callableFailureKeepsArgumentEffectsAndRestoresStack() {
        var g = LuaPlatform.bareGlobals();
        var other = LuaPlatform.bareGlobals();
        try {
            var target = new LuaTable(g, 0, 0);
            g.runGuarded(() -> g.set("java", target));
            assertThrows(LuaError.class, () -> new DynamicClassTest.Loader().run(g,
                    "local function arg() java.x=9 return 0 end return java(arg())"));
            assertEquals(9L, target.get("x").tolong());
            assertEquals(7L, g.execute("return 7").arg1().tolong());
            var failure = assertThrows(LuaError.class, () -> LuaCall.invokeCompiled(other, target, LuaValue.NONE));
            assertTrue(failure.getMessage().contains("another Globals"));
        } finally { g.close(); other.close(); }
    }
}
