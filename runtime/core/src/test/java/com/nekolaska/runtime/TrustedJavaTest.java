package com.nekolaska.runtime;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.luajvm.bind.JavaLib;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.TrustedJava;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class TrustedJavaTest {
    private static final AtomicInteger initialized = new AtomicInteger();
    public static final class EditorDependency {
        static { initialized.incrementAndGet(); }
    }
    public interface Click { void onClick(View view); }
    public interface Multi { void onClick(View view); void onFocus(View view); }
    public static final class View {
        Click click;
        public boolean reject;
        public int hits;
        public View() {}
        public View(Click value) { click = value; }
        public View(Runnable task) { throw new AssertionError("ambiguous constructor called"); }
        public void setOnClickListener(Click value) {
            if (reject) throw new IllegalStateException("rejected");
            click = value;
        }
        public void fire() { click.onClick(this); }
        public String choose(Click value) { return "click"; }
        public String choose(Multi value) { return "multi"; }
        public String choose(Object value) { return "object"; }
        public String both(Click value) { return "click"; }
        public String both(Runnable value) { return "run"; }
    }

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
    private static final String VIEW = "local V=java.bind('" + View.class.getName() + "')\n";

    @Before public void setup() {
        g = LuaPlatform.bareGlobals();
        context = new PageJavaContext(getClass().getClassLoader(), event -> events.incrementAndGet());
        g.runGuarded(() -> context.install(g));
    }

    @After public void close() {
        g.runGuarded(context::close);
        g.close();
    }

    @Test public void singleSignatureConvertsWithoutOverloadScoring() {
        g.runGuarded(() -> TrustedJava.install(g));
        var result = g.execute("local B=java.bind('java.lang.Boolean') " +
                "return B.parseBoolean(true), B.logicalAnd(1,true), B.logicalAnd(nil,true)");
        assertTrue(result.arg(1).toboolean());
        assertTrue(result.arg(2).toboolean());
        assertFalse(result.arg(3).toboolean());
    }

    @Test public void exportFilterRunsBeforeLoadingAndForClassTokensAndArrayElements() {
        String denied = EditorDependency.class.getName();
        String iface = Click.class.getName();
        g.runGuarded(() -> {
            g.set("Hidden", Coercion.toLua(g, EditorDependency.class));
            g.set("HiddenListener", Coercion.toLua(g, Click.class));
            TrustedJava.install(g, name -> !name.equals(denied) && !name.equals(iface));
        });
        for (String call : new String[]{
                "java.bind('" + denied + "')", "java.bind('[[L" + denied + ";')",
                "java.bind('" + TrustedJavaTest.class.getName() + "').EditorDependency",
                "java.new('" + denied + "', '()')", "java.new(Hidden, '()')",
                "java.call(Hidden, 'ignored()')",
                "java.proxy('" + iface + "',function() end)", "java.proxy(HiddenListener,function() end)",
                "java.new('java.lang.String', '(" + denied + "[][])', nil)",
                "java.call(java.bind('java.lang.String'),'valueOf(" + denied + "[])', nil)"}) {
            LuaError error = assertThrows(call, LuaError.class, () -> g.execute("return " + call));
            assertTrue(call + ": " + error.getMessage(), error.getMessage().contains("unavailable in exported runtime"));
        }
        assertEquals(0, initialized.get());
        assertSame(int[][].class, g.execute("return java.bind('[[I')").arg1().touserdata());
        assertEquals(2L, g.execute(SAMPLE + "return java.call(T,'size(int[])',{1,2})").arg1().tolong());
        assertEquals("ok", g.execute("return java.new('java.lang.StringBuilder','()').append('ok').toString()")
                .arg1().toJavaString());
    }

    @Test public void compatibilityImportCannotFallThroughToRequireAndDoesNotAffectOtherPages() {
        var other = org.luajvm.LuaStandard.standardGlobalsWithJava();
        try (var page = new PageJavaContext(getClass().getClassLoader(), event -> fail())) {
            other.runGuarded(() -> {
                page.install(other);
                TrustedJava.install(other, name -> !name.equals("java.lang.Integer"));
            });
            other.execute("attempts=0; require=function(n) attempts=attempts+1; return {} end");
            assertThrows(LuaError.class, () -> other.execute("return import('java.lang.Integer')"));
            assertEquals(0L, other.get("attempts").tolong());
            assertThrows(LuaError.class, () -> other.execute("return luajava.bindClass('java.lang.Integer')"));
            g.runGuarded(() -> TrustedJava.install(g));
            assertSame(Integer.class, g.execute("return java.bind('java.lang.Integer')").arg1().touserdata());
        } finally {
            other.close();
        }
    }

    @Test public void releaseIsIdempotentAndDoesNotRemoveSiblingListeners() {
        g.runGuarded(() -> TrustedJava.install(g));
        var result = g.execute("""
            local f = function() end
            local a = java.proxy('java.lang.Runnable', f)
            local b = java.proxy('java.lang.Runnable', f)
            return a,b,java.releaseProxy(a),java.releaseProxy(a)
            """);
        assertTrue(result.arg(3).toboolean());
        assertFalse(result.arg(4).toboolean());
        ((Runnable) result.arg1().touserdata()).run();
        assertEquals(0, events.get());
        ((Runnable) result.arg(2).touserdata()).run();
        assertEquals(1, events.get());
    }

    @Test public void functionPrefersSamAndAmbiguousCallbacksNeedExplicitType() {
        g.runGuarded(() -> TrustedJava.install(g));
        assertEquals("click", g.execute(VIEW + "return V().choose(function() end)").arg1().toJavaString());
        for (String expr : new String[]{"V().both(function() end)", "V(function() end)"}) {
            LuaError error = assertThrows(LuaError.class, () -> g.execute(VIEW + "return " + expr));
            assertTrue(error.getMessage(), error.getMessage().contains("Ambiguous Java callback"));
        }
        assertEquals("run", g.execute(VIEW +
            "return java.call(V(),'both(java.lang.Runnable)',function() end)").arg1().toJavaString());
    }

    @Test public void automaticListenersDetachOnlyAfterSuccessfulReplacementAndNilClearsAlias() {
        g.runGuarded(() -> TrustedJava.install(g));
        var result = g.execute(VIEW + """
            v=V()
            function onTap(widget) widget.hits=widget.hits+1 end
            v.setOnClickListener(onTap)
            v.fire()
            return v,onTap
            """);
        var view = (View) result.arg1().touserdata();
        var handler = result.arg(2);
        var original = view.click;
        assertEquals(1, view.hits);
        assertTrue(PageJavaContext.owns(g, handler));
        view.reject = true;
        assertThrows(LuaError.class, () -> g.execute("v.setOnClickListener(function() end)"));
        original.onClick(view);
        assertEquals(1, events.get());
        view.reject = false;
        g.execute("v.onClick=function(widget) widget.hits=widget.hits+2 end; v.fire()");
        assertEquals(3, view.hits);
        assertFalse(PageJavaContext.owns(g, handler));
        original.onClick(view);
        var replacement = view.click;
        g.execute("v.onClick=nil");
        assertNull(view.click);
        replacement.onClick(view);
        assertEquals(1, events.get());
    }

    @Test public void explicitProxyMayBeReusedAfterSetterRemoval() {
        g.runGuarded(() -> TrustedJava.install(g));
        var result = g.execute(VIEW + "local proxy=java.proxy('" + Click.class.getName() + "',function() end)\n" +
            "local v=V(); v.setOnClickListener(proxy); v.setOnClickListener(nil); return java.releaseProxy(proxy)");
        assertTrue(result.arg1().toboolean());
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

    @Test public void arrayAndListIndexConventions() {
        g.runGuarded(() -> TrustedJava.install(g));
        var out = g.execute("""
            local intType = java.bind("java.lang.Integer").TYPE
            local a = intType[3]
            a[0] = 42
            local b = intType.array({5, 6})
            local list = java.bind("java.util.ArrayList")()
            list.add("first")
            list.add("second")
            local view = list.clone()
            return a, b, list[0], list.get(0), list.size(), view[0], view.get(0), list[1]
            """);
        assertArrayEquals(new int[]{42, 0, 0}, (int[]) out.arg1().touserdata());
        assertArrayEquals(new int[]{5, 6}, (int[]) out.arg(2).touserdata());
        assertEquals("first", out.arg(3).toJavaString());
        assertEquals("first", out.arg(4).toJavaString());
        assertEquals(2, out.arg(5).toint());
        assertEquals("first", out.arg(6).toJavaString());
        assertEquals("first", out.arg(7).toJavaString());
        assertEquals("second", out.arg(8).toJavaString());
    }

    @Test public void returnedAndConstructedListsAndArraysShareZeroBasedAccess() {
        g.runGuarded(() -> TrustedJava.install(g));
        var out = g.execute("""
            local list = java.bind("java.util.ArrayList")()
            list.add("a")
            list.add("b")
            local view = list.clone()
            list[0] = "updated"
            view[1] = "changed"
            local a = java.bind("java.lang.Integer").TYPE.array({11,22})
            a[1] = 33
            return list.get(0), list[1], view[0], view.get(1), a[0], a[1], #list, #view, #a
            """);
        assertEquals("updated", out.arg1().toJavaString());
        assertEquals("b", out.arg(2).toJavaString());
        assertEquals("a", out.arg(3).toJavaString());
        assertEquals("changed", out.arg(4).toJavaString());
        assertEquals(11, out.arg(5).toint());
        assertEquals(33, out.arg(6).toint());
        for (int i = 7; i <= 9; i++) assertEquals(2, out.arg(i).toint());
    }

    @Test public void sequenceBoundsCheckLongBeforeNarrowingAndNeverAppend() {
        g.runGuarded(() -> TrustedJava.install(g));
        g.execute("""
            list = java.bind("java.util.ArrayList")()
            list.add("original")
            view = list.clone()
            array = java.bind("java.lang.Integer").TYPE.array({42})
            """);
        for (String receiver : new String[]{"list", "view", "array"}) {
            for (String key : new String[]{"-1", "1", "4294967296", "-4294967296"}) {
                String slot = receiver + "[" + key + "]";
                assertTrue(slot, g.execute("return " + slot).arg1().isnil());
                assertThrows(slot, LuaError.class, () -> g.execute(slot + " = 7"));
            }
        }
        assertEquals("original", g.execute("return list[0]").arg1().toJavaString());
        assertEquals("original", g.execute("return view[0]").arg1().toJavaString());
        assertEquals(42, g.execute("return array[0]").arg1().toint());
    }

    @Test public void pairsYieldsActualIndicesWithoutSkippingNullElements() {
        g.runGuarded(() -> {
            TrustedJava.install(g);
            org.luajvm.vm.LuaCall.callLua(new org.luajvm.lib.BaseLib(),
                    org.luajvm.core.Varargs.of(org.luajvm.core.LuaValue.valueOf(""), g));
        });
        var out = g.execute("""
            local list = java.bind("java.util.ArrayList")()
            list.add("first")
            list.add(nil)
            list.add("last")
            local a = java.bind("java.lang.Integer").TYPE.array({11,22,33})
            local function check(t)
                local n=0
                for k,v in pairs(t) do
                    if k ~= n or t[k] ~= v then return -1 end
                    n=n+1
                end
                return n
            end
            local start = -1
            for k,v in ipairs({11,22}) do start=k break end
            return check(list), check(list.clone()), check(a), start
            """);
        for (int i = 1; i <= 3; i++) assertEquals(3, out.arg(i).toint());
        assertEquals(1, out.arg(4).toint());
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
