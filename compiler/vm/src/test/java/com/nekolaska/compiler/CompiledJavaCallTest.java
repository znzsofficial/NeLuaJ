package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.TrustedJava;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.core.LuaError;
import org.luajvm.vm.LuaPlatform;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static org.objectweb.asm.Opcodes.*;

public class CompiledJavaCallTest {
    private static List<String> calls(String source) {
        var reader = new ClassReader(PhoneClassCompiler.compile("calls.lua", source).bytecode());
        var sites = new ArrayList<String>();
        reader.accept(new ClassVisitor(ASM9) {
            public MethodVisitor visitMethod(int access, String name, String desc, String signature, String[] exceptions) {
                return new MethodVisitor(ASM9) {
                    public void visitMethodInsn(int op, String owner, String method, String desc, boolean itf) {
                        if (op == INVOKESTATIC && owner.equals("org/luajvm/bind/CompiledJavaCall")) sites.add(method);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return sites;
    }

    @Test public void typedConstructorUsesGuardedAdaptersButOnlyForProvenSignatures() {
        String source = """
                local t = java.new("java.util.ArrayList", "()")
                local u = t
                u.add(17)
                t:add(0, "first")
                return t.size(), u:get(0), t?.get(1)
                """;
        var sites = calls(source);
        assertEquals(4, java.util.Collections.frequency(sites, "invokeKnown"));
        assertEquals(4, java.util.Collections.frequency(sites, "lookup"));
        assertEquals(1, java.util.Collections.frequency(sites, "invokeCompiled"));
        var g = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> fail());
        try {
            g.runGuarded(() -> { context.install(g); TrustedJava.install(g); });
            var out = new DynamicClassTest.Loader().run(g, source);
            assertEquals(2, out.arg1().tolong());
            assertEquals("first", out.arg(2).checkJavaString());
            assertEquals(17, out.arg(3).tolong());
        } finally { g.runGuarded(context::close); g.close(); }
    }

    @Test public void collectionFamiliesUseTheSameGuardedPlanAsTheRuntime() {
        var g = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> fail());
        try {
            g.runGuarded(() -> { context.install(g); TrustedJava.install(g); });
            for (String type : List.of("HashSet", "LinkedHashSet", "ArrayDeque", "LinkedList")) {
                String source = """
                        local t=java.new("java.util.%s", "()")
                        local first = t:add("value")
                        local second = t.add("value")
                        return first, second, t.size(), t.contains("value"), t:contains("missing")
                        """.formatted(type);
                assertEquals(type, 5, java.util.Collections.frequency(calls(source), "invokeKnown"));
                var expected = g.execute(source);
                var actual = new DynamicClassTest.Loader().run(g, source);
                assertEquals(type, 5, actual.narg());
                for (int i=1; i<=5; i++) assertTrue(type, expected.arg(i).raweq(actual.arg(i)));
            }
            String source = """
                    local list = java.new("java.util.LinkedList", "()")
                    local empty = list.peek()
                    list.add("a")
                    list.add(0,"b")
                    return empty, list.peek(), list.get(1), list:indexOf("a")
                    """;
            assertEquals(5, java.util.Collections.frequency(calls(source), "invokeKnown"));
            var actual = new DynamicClassTest.Loader().run(g, source);
            assertTrue(actual.arg1().isnil());
            assertEquals("b", actual.arg(2).checkJavaString());
            assertEquals("a", actual.arg(3).checkJavaString());
            assertEquals(1, actual.arg(4).tolong());
        } finally { g.runGuarded(context::close); g.close(); }
    }

    @Test public void builderChainsAndListVoidReturnMatchOrdinaryBridge() {
        String source = """
                local text = java.new("java.lang.StringBuilder", "()")
                local items = java.new("java.util.ArrayList", "()")
                local label = "中"
                local n = text:append(label).append("31").length()
                items.add(n)
                local before = items.isEmpty()
                local same = items:clear() == items
                return text.toString(), n, before, same, items.isEmpty()
                """;
        var sites = calls(source);
        assertEquals(8, java.util.Collections.frequency(sites, "invokeKnown"));
        assertEquals(8, java.util.Collections.frequency(sites, "lookup"));
        var g = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> fail());
        try {
            g.runGuarded(() -> { context.install(g); TrustedJava.install(g); });
            var expected = g.execute(source);
            var out = new DynamicClassTest.Loader().run(g, source);
            assertEquals(5, out.narg());
            for (int i = 1; i <= 5; i++) assertTrue(expected.arg(i).raweq(out.arg(i)));
            assertEquals("中31", out.arg1().checkJavaString());
            assertEquals(3, out.arg(2).tolong());
            assertFalse(out.arg(3).checkboolean());
            assertTrue(out.arg(4).checkboolean());
            assertTrue(out.arg(5).checkboolean());
        } finally { g.runGuarded(context::close); g.close(); }
    }

    @Test public void replacedConstructorCannotBypassLookupOrLuaCallSemantics() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.execute("java = {new=function() return {n=0,add=function(self,v) self.n=v end,"
                    + "size=function(self) return self.n,nil end} end}");
            String source = """
                    local t = java.new("java.util.ArrayList", "()")
                    t:add(23)
                    return t:size()
                    """;
            assertEquals(2, java.util.Collections.frequency(calls(source), "invokeKnown"));
            var out = new DynamicClassTest.Loader().run(g, source);
            assertEquals(2, out.narg());
            assertEquals(23, out.arg1().tolong());
            assertTrue(out.arg(2).isnil());
        } finally { g.close(); }
    }

    @Test public void generatedSitesKeepLookupArityAndOriginalCoercions() {
        String source = """
                local t=java
                t.add(4294967296)
                t:add(0, "first")
                local function pair() return 1, false end
                t.add(pair())
                return t.size(), t:get(0), t?.get(1), t.get(2)
                """;
        assertEquals(7, java.util.Collections.frequency(calls(source), "invokeCompiled"));
        var g = LuaPlatform.bareGlobals();
        try {
            var data = new ArrayList<>();
            g.runGuarded(() -> g.set("java", Coercion.toLua(g, data)));
            var out = new DynamicClassTest.Loader().run(g, source);
            assertEquals(List.of("first", false, 4294967296L), data);
            assertEquals(4, out.narg());
            assertEquals(3, out.arg1().tolong());
            assertEquals("first", out.arg(2).checkJavaString());
            assertFalse(out.arg(3).checkboolean());
            assertEquals(4294967296L, out.arg(4).tolong());
        } finally { g.close(); }
    }

    public static class Custom extends ArrayList<Object> {
        int calls;
        @Override public boolean add(Object value) {
            ++calls;
            return super.add("override:" + value);
        }
    }

    @Test public void subclassesAndLuaFunctionsKeepTheirOwnDispatch() {
        var g = LuaPlatform.bareGlobals();
        try {
            var custom = new Custom();
            g.runGuarded(() -> g.set("java", Coercion.toLua(g, custom)));
            var out = new DynamicClassTest.Loader().run(g, """
                    local t = {size = function() return 42,nil end}
                    java:add("v")
                    return java.get(0), t.size()
                    """);
            assertEquals(1, custom.calls);
            assertEquals("override:v", out.arg1().checkJavaString());
            assertEquals(42, out.arg(2).tolong());
            assertTrue(out.arg(3).isnil());
            assertEquals(3, out.narg());
        } finally { g.close(); }
    }

    @Test public void guardMissAndIndexFailureNeverReplayArgumentsOrMutations() {
        var g = LuaPlatform.bareGlobals();
        try {
            var data = new ArrayList<>();
            g.runGuarded(() -> g.set("java", Coercion.toLua(g, data)));
            var failure = assertThrows(LuaError.class, () -> new DynamicClassTest.Loader().run(g, """
                    local function index() java.add("once") return 9 end
                    return java:get(index())
                    """));
            assertTrue(failure.getMessage(), failure.getMessage().contains("IndexOutOfBounds"));
            assertEquals(List.of("once"), data);
            var result = new DynamicClassTest.Loader().run(g, "java:add(java) return java.size()");
            assertEquals(2, result.arg1().tolong());
            assertSame(data, data.get(1));
        } finally { g.close(); }
    }
}
