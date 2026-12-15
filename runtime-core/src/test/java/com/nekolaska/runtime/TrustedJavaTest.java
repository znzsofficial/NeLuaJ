package com.nekolaska.runtime;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.luajvm.bind.JavaLib;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class TrustedJavaTest {
    public static final class Sample {
        public int count;
        public final String kind;
        public Sample(int n) { count = n; kind = "int"; }
        public Sample(long n) { count = (int) n; kind = "long"; }
        public String pick(int n) { return "int"; }
        public String pick(long n) { return "long"; }
        public static int size(int[] items) { return items.length; }
    }

    private Globals g;
    private PageJavaContext context;
    private final AtomicInteger events = new AtomicInteger();
    private static final String SAMPLE = "local T=java.bind('" + Sample.class.getName() + "')\n";

    @Before public void setup() {
        g = LuaPlatform.bareGlobals();
        context = new PageJavaContext(getClass().getClassLoader(), (fn, method, args) -> events.incrementAndGet());
        g.runGuarded(() -> context.install(g));
    }

    @After public void close() {
        g.runGuarded(context::close);
        g.close();
    }

    @Test public void optInPreservesExistingContextAndDoesNotPolluteOtherStates() {
        assertTrue(g.get("java").isnil());
        g.runGuarded(() -> TrustedJava.install(g));
        assertSame(context, JavaLib.forGlobals(g).getLuaContext());
        var proxy = (Runnable) g.execute("return java.proxy('java.lang.Runnable', function() end)").arg1().touserdata();
        proxy.run();
        assertEquals(1, events.get());
        g.runGuarded(context::close);
        proxy.run();
        assertEquals(1, events.get());
        var other = LuaPlatform.bareGlobals();
        try {
            assertTrue(other.get("java").isnil());
            assertThrows(IllegalStateException.class, () -> TrustedJava.install(other));
        } finally { other.close(); }
    }

    @Test public void automaticAndExplicitCallsFieldsAndArrays() {
        g.runGuarded(() -> TrustedJava.install(g));
        var out = g.execute(SAMPLE + """
            local t = java.new(T, "(long)", 2)
            t.count = t.count + 3
            local Integer = java.bind("java.lang.Integer")
            local b = java.new("java.lang.StringBuilder", "()")
            java.call(b, "append(long)", 4294967297)
            return t.kind, t.count, t.pick(1), java.call(t,"pick(long)",1),
                java.call(Integer, "parseInt(java.lang.String, int)", "ff", 16),
                Integer.MAX_VALUE, b.toString(), java.call(T, "size(int[])", {1,2,3})
            """);
        assertEquals("long", out.arg1().toJavaString());
        assertEquals(5L, out.arg(2).tolong());
        assertEquals("int", out.arg(3).toJavaString());
        assertEquals("long", out.arg(4).toJavaString());
        assertEquals(255L, out.arg(5).tolong());
        assertEquals(Integer.MAX_VALUE, out.arg(6).tolong());
        assertEquals("4294967297", out.arg(7).toJavaString());
        assertEquals(3L, out.arg(8).tolong());
    }

    @Test public void exactSignaturesRejectMismatchWithoutOverloadFallback() {
        g.runGuarded(() -> TrustedJava.install(g));
        for (String expr : new String[]{
                "java.new(T,'(short)',1)", "java.new(T,'(int)',4294967297)",
                "java.call(T,'pick(int)',1)", "java.call(T,'size(',1)",
                "java.call(java.new(T,'(int)',1),'pick(int)',4294967297)",
                "java.call(java.new(T,'(int)',1),'pick(int)')",
                "java.proxy(T,function() end)"}) {
            assertThrows(expr, LuaError.class, () -> g.execute(SAMPLE + "return " + expr));
        }
    }
}
