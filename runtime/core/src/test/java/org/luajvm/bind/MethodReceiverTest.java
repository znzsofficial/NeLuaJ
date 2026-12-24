package org.luajvm.bind;

import org.junit.Test;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class MethodReceiverTest {
    public static final class Target {
        public String f() { return "empty"; }
        public String f(Target t) { return this == t ? "same" : "other"; }
        public String f(String text) { return "[" + text + "]"; }
        public String f(Target t, int n) { return f(t) + n; }
        public boolean only(Target t) { return this == t; }
        public int many(Target... targets) { return targets.length; }
        public boolean table(LuaTable t) { return t.get("ok").toboolean(); }
        public String methodNameLongerThanTheShortStringLimitForLua() { return "empty"; }
        public String methodNameLongerThanTheShortStringLimitForLua(Target t) { return f(t); }
    }

    @Test public void sameObjectIsAnArgumentUnlessColonSuppliedTheReceiver() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.set("x", new JavaObject(new Target()));
            g.set("y", new JavaObject(new Target()));
            var out = g.execute("""
                    local f = x.f
                    assert(x.f(x)=='same' and x:f()=='empty' and x.f()=='empty')
                    assert(x:f(x)=='same' and x.f(y)=='other' and f(x)=='same')
                    assert(x.f(x, 7)=='same7' and x:f(x, 8)=='same8')
                    assert(x:f(x.f(x))=='[same]' and x.f(x:f())=='[empty]')
                    assert(x.only(x) and x:only(x) and not pcall(function() x:only() end))
                    assert(x.many(x)==1 and x:many()==0 and x:many(x,x)==2)
                    local t = {ok=true, bound=x.table}
                    assert(t:bound())
                    function t:lua(a) return self==t and a==x end
                    assert(t:lua(x))
                    return x:f()
                    """);
            assertEquals("empty", out.arg1().checkJavaString());
        } finally { g.close(); }
    }

    @Test public void longKeyUsesTheSameProtocolAfterChunkRoundTrip() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.set("x", new JavaObject(new Target()));
            var bytes = LuaPlatform.compileToChunk("""
                    local a = x.methodNameLongerThanTheShortStringLimitForLua(x)
                    local b = x:methodNameLongerThanTheShortStringLimitForLua()
                    return a,b,x:methodNameLongerThanTheShortStringLimitForLua(x)
                    """, false);
            var chunk = g.loadBytes(bytes, "@receiver.lua", "b", g).arg1().checkfunction();
            var out = g.invoke(chunk, LuaValue.NONE);
            assertEquals("same", out.arg1().checkJavaString());
            assertEquals("empty", out.arg(2).checkJavaString());
            assertEquals("same", out.arg(3).checkJavaString());
        } finally { g.close(); }
    }

    @Test public void markedAndUnmarkedVarargsCanBeInterleaved() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.runGuarded(() -> {
                var x = new JavaObject(new Target());
                var dot = x.getJavaMethod("f").checkfunction();
                var colon = LuaCall.methodTarget(x, dot).checkfunction();
                assertSame(colon, LuaCall.methodTarget(x, dot));
                assertSame(dot, LuaCall.methodTarget(new LuaTable(), dot));
                assertEquals("same", dot.call(x).arg1().checkJavaString());
                assertEquals("empty", colon.call(x).arg1().checkJavaString());
                assertEquals("same", colon.call(Varargs.of(x, x)).arg1().checkJavaString());
                assertEquals("same", dot.call(x).arg1().checkJavaString());
            });
        } finally { g.close(); }
    }
}
