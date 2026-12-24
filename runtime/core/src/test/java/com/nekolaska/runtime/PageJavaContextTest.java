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
    public interface Actions {
        void change(int value);
        boolean accept(int value);
        Object echo(Object value);
        default void reset() {}
    }

    @Test public void preflightSynchronousResultsAndQueuedDetachment() {
        var g = LuaStandard.standardGlobals();
        var other = LuaStandard.standardGlobals();
        var queue = new ArrayList<PageJavaContext.Event>();
        try (var context = new PageJavaContext(getClass().getClassLoader(), queue::add)) {
            context.install(g);
            var types = new Class<?>[]{Actions.class};
            var callbacks = run(g, """
                return {change=function(v) end, accept=function(v) return v>0 end,
                        echo=function(v) return v end}, function() end, {}
                """);
            assertThrows(IllegalArgumentException.class, () -> context.createProxy(types, callbacks.arg(2)));
            assertThrows(IllegalArgumentException.class, () -> context.createProxy(types, callbacks.arg(3)));
            var handler = callbacks.arg1();
            var a = (Actions) context.createProxy(types, handler);
            var b = (Actions) context.createProxy(types, handler);
            assertThrows(IllegalStateException.class, () -> a.accept(1));
            assertThrows(UnsupportedOperationException.class, a::reset);
            g.runGuarded(() -> {
                assertTrue(a.accept(1));
                assertFalse(a.accept(0));
                Widget value = new Widget();
                assertSame(value, a.echo(value));
            });
            a.change(1);
            b.change(2);
            assertThrows(IllegalArgumentException.class, () -> queue.get(0).handler(other));
            assertTrue(context.releaseProxy(a));
            assertNull(queue.get(0).handler(g));
            assertSame(handler, queue.get(1).handler(g));
            assertTrue(PageJavaContext.owns(g, handler));
            a.change(3);
            assertEquals(2, queue.size());
            assertTrue(context.releaseProxy(b));
            assertFalse(PageJavaContext.owns(g, handler));
        } finally { other.close(); g.close(); }
    }

    public static final class Widget {
        java.util.function.Consumer<String> text;
        java.util.function.Consumer<Boolean> checked;
        public void onText(String id, LuaValue callback) { text = PageJavaContext.current().bindLatest(id, callback); }
        public void onChecked(String id, LuaValue callback) { checked = PageJavaContext.current().bindLatest(id, callback); }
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

    @Test public void formCallbacksKeepScalarArgumentsAndRespectRelease() {
        var g = LuaStandard.standardGlobals();
        var widget = new Widget();
        var events = new ArrayList<PageJavaContext.Event>();
        try (var context = new PageJavaContext(getClass().getClassLoader(), events::add)) {
            context.install(g);
            g.set("ui", Coercion.toLua(g, widget));
            run(g, "local function f(v) return v end; ui.onText('a', f); ui.onChecked('b', f)");
            widget.text.accept("你好😀");
            widget.checked.accept(false);
            assertEquals(2, events.size());
            assertEquals("你好😀", events.get(0).arguments()[0]);
            assertEquals(false, events.get(1).arguments()[0]);
            var old = widget.text;
            var shared = events.get(0).handler(g);
            assertEquals("a", events.get(0).latestKey());
            run(g, "ui.onText('a', function(v) return 2 end)");
            old.accept("stale");
            assertEquals(2, events.size());
            assertNull(events.get(0).handler(g));
            assertNotNull(events.get(1).handler(g));
            assertTrue(PageJavaContext.owns(g, shared));
            context.clearLatest("b");
            assertFalse(PageJavaContext.owns(g, shared));
            assertTrue(events.get(1).detached());
            widget.text.accept("next");
            assertNotNull(events.get(2).handler(g));
        } finally { g.close(); }
        widget.checked.accept(true);
        widget.text.accept("closed");
        assertEquals(3, events.size());
    }

    @Test public void callbackRoutesThroughItsPageAndDetaches() {
        var g = LuaStandard.standardGlobals();
        var widget = new Widget();
        var events = new ArrayList<LuaValue>();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> {
            assertEquals("run", event.method());
            assertEquals(0, event.arguments().length);
            events.add(event.handler(g));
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
        try (var context = new PageJavaContext(getClass().getClassLoader(), event -> fail(event.method()))) {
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
