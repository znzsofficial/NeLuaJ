package com.nekolaska.runtime;

import com.nekolaska.rules.JavaArity;
import org.junit.Test;
import org.luajvm.LuaStandard;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.JavaLib;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.function.IntUnaryOperator;

import static org.junit.Assert.*;

public class PageJavaContextTest {
    public static final class Widget {
        Runnable listener;
        public void listen(Runnable listener) { this.listener = listener; }
        public int map(IntUnaryOperator callback) { return callback.applyAsInt(41); }
        public Object echo(Object original) { return original; }
        public String pick(int n) { return "one"; }
        public String pick(int n, int m) { return "two"; }
        public int sum(int start, int... terms) {
            for (int term : terms) start += term;
            return start;
        }
    }

    private static Varargs run(Globals g, String source) {
        var stream = new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
        return g.invoke(g.load(stream, "@page.lua", "t", g).arg1().checkfunction(), LuaValue.NONE);
    }

    @Test public void callbackRoutesThroughItsPageAndDetaches() {
        var g = LuaStandard.standardGlobals();
        var widget = new Widget();
        var events = new ArrayList<LuaValue>();
        var context = new PageJavaContext(getClass().getClassLoader(), (handler, method, args) -> {
            assertEquals("run", method);
            assertEquals(0, args.length);
            events.add(handler);
        });
        try {
            context.install(g);
            g.set("widget", Coercion.toLua(g, widget));
            run(g, "local count = 0; widget.listen(function() count=count+1; return count end)");
            Runnable listener = widget.listener;
            assertEquals(listener, listener);
            assertEquals(System.identityHashCode(listener), listener.hashCode());
            assertTrue(events.isEmpty());
            listener.run();
            LuaValue callback = events.get(0);
            assertTrue(PageJavaContext.owns(g, callback));
            assertEquals(1L, g.invoke(callback.checkfunction(), LuaValue.NONE).arg1().tolong());
            context.close();
            assertFalse(PageJavaContext.owns(g, callback));
            listener.run();
            assertEquals(1, events.size());
        } finally {
            context.close();
            g.close();
        }
    }

    @Test public void synchronousTableCallbackAndJavaReferenceRoundTrip() {
        var g = LuaStandard.standardGlobals();
        var widget = new Widget();
        try (var context = new PageJavaContext(getClass().getClassLoader(), (h, m, a) -> fail(m))) {
            context.install(g);
            g.set("widget", Coercion.toLua(g, widget));
            var result = run(g, """
                local cb = { applyAsInt = function(n) return n + 1 end }
                return widget:map(cb), widget:echo(widget), cb
                """);
            assertEquals(42L, result.arg1().tolong());
            assertSame(widget, result.arg(2).touserdata());
            var proxy = (IntUnaryOperator) context.createProxy(new Class<?>[]{IntUnaryOperator.class}, result.arg(3));
            assertThrows(IllegalStateException.class, () -> proxy.applyAsInt(1));
        } finally {
            g.close();
        }
    }

    @Test public void nestedExecutionRestoresCorrectJavaBridge() {
        var a = LuaStandard.standardGlobalsWithJava();
        var b = LuaStandard.standardGlobalsWithJava();
        try {
            a.runGuarded(() -> {
                assertSame(JavaLib.forGlobals(a), JavaLib.forRunningGlobals());
                b.runGuarded(() -> assertSame(JavaLib.forGlobals(b), JavaLib.forRunningGlobals()));
                assertSame(JavaLib.forGlobals(a), JavaLib.forRunningGlobals());
            });
            assertNull(Globals.currentExecution());
        } finally {
            b.close();
            a.close();
        }
    }

    @Test public void arityRejectsDiscardedArgumentsAndMissingFixedPrefixes() {
        assertFalse(JavaArity.accepts(2, false, 3));
        assertTrue(JavaArity.accepts(2, true, 1));
        assertFalse(JavaArity.accepts(2, true, 0));
        var g = LuaStandard.standardGlobals();
        try {
            g.set("widget", Coercion.toLua(g, new Widget()));
            var result = run(g, """
                local a = pcall(function() widget.pick(1,2,3) end)
                local b = pcall(function() widget.sum() end)
                return a,b,widget.sum(1),widget.sum(1,2,3),widget.pick(1,2)
                """);
            assertFalse(result.arg(1).toboolean());
            assertFalse(result.arg(2).toboolean());
            assertEquals(1, result.arg(3).tolong());
            assertEquals(6, result.arg(4).tolong());
            assertEquals("two", result.arg(5).toJavaString());
        } finally {
            g.close();
        }
    }
}
