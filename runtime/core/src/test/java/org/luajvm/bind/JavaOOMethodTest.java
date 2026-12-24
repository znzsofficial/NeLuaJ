package org.luajvm.bind;

import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class JavaOOMethodTest {
    @Test public void guardedListCallsRespectHooksBudgetAndReplacedIndex() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                for (var t : new LuaValue[]{Coercion.toLua(g, new java.util.ArrayList<>()),
                        new JavaObject(new java.util.ArrayList<>())}) {
                    var key = LuaValue.valueOf("size");
                    var target = (JavaMethod.JavaOOMethod) CompiledJavaCall.lookup(t, key, g);
                    assertSame(target, CompiledJavaCall.lookup(t, key, g));
                    var thread = g.running;
                    int mask = thread.hookmask;
                    try {
                        thread.hookmask = org.luajvm.core.LuaThread.LUA_MASKLINE;
                        assertEquals(0, CompiledJavaCall.invokeKnown(g, target, LuaValue.NONE).arg1().tolong());
                        assertNull(target.compiledCall().ownerGlobals);
                    } finally { thread.hookmask = mask; }
                    int[] polls = {0};
                    int depth = thread.nCcalls;
                    thread.setInstructionProbe(() -> polls[0]++);
                    try {
                        for (int i = 0; i < 1024; i++) CompiledJavaCall.invokeKnown(g, target, LuaValue.NONE);
                    } finally { thread.setInstructionProbe(null); }
                    assertTrue(polls[0] > 0);
                    assertEquals(depth, thread.nCcalls);
                    assertSame(g, target.compiledCall().ownerGlobals);
                    t.setmetatable(g.execute("return {__index=function() return 42 end}").arg1());
                    assertEquals(42, CompiledJavaCall.lookup(t, key, g).tolong());
                }
            });
        } finally { g.close(); }
    }

    @Test public void everyReviewedSignatureResolvesToAnActualAdapter() throws Exception {
        var g = LuaPlatform.bareGlobals();
        try {
            for (var owner : com.nekolaska.rules.JavaCallRules.Owner.values()) {
                Object instance = owner.type.getConstructor().newInstance();
                g.runGuarded(() -> {
                    var receiver = Coercion.toLua(g, instance);
                    for (var operation : com.nekolaska.rules.JavaCallRules.Operation.values()) {
                        if (com.nekolaska.rules.JavaCallRules.resolve(owner, operation.method) != operation) continue;
                        var bound = (JavaMethod.JavaOOMethod) receiver.get(operation.method);
                        assertNotNull(owner + "." + operation, bound.compiledCall());
                    }
                });
            }
        } finally { g.close(); }
    }

    @Test public void builderAdapterPreservesOverloadChoiceAndLiveReceiver() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var builder = new StringBuilder();
                var receiver = Coercion.toLua(g, builder);
                var append = (JavaMethod.JavaOOMethod) receiver.get("append");
                var site = append.compiledCall();
                assertNotNull(site);
                // A changed input type must not reuse the cached String overload.
                CompiledJavaCall.invokeKnown(g, append, LuaValue.valueOf(73));
                assertNull(site.ownerGlobals);
                var next = CompiledJavaCall.invokeKnown(g, append, LuaValue.valueOf("abc")).arg1();
                assertSame(g, site.ownerGlobals);
                assertSame(builder, next.checkuserdata());
                assertEquals("73abc", builder.toString());
                for (String name : new String[]{"length", "toString"}) {
                    var bound = (JavaMethod.JavaOOMethod) next.get(name);
                    assertNotNull(name, bound.compiledCall());
                    CompiledJavaCall.invokeKnown(g, bound, LuaValue.NONE);
                    assertSame(g, bound.compiledCall().ownerGlobals);
                }
            });
        } finally { g.close(); }
    }

    @Test public void compiledArrayListAdapterIsBoundPerReceiverAndCallMode() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.runGuarded(() -> {
                var lists = new java.util.ArrayList<>();
                var first = Coercion.toLua(g, lists);
                var second = Coercion.toLua(g, new java.util.ArrayList<>());
                for (String name : new String[]{"size", "add", "get", "isEmpty", "clear"}) {
                    var bound = (JavaMethod.JavaOOMethod) first.get(name);
                    var colon = (JavaMethod.JavaOOMethod) LuaCall.methodTarget(first, bound);
                    var adapter = bound.compiledCall();
                    assertNotNull(name, adapter);
                    assertSame(adapter, bound.compiledCall());
                    assertNotSame(adapter, colon.compiledCall());
                    assertNotSame(adapter, ((JavaMethod.JavaOOMethod) second.get(name)).compiledCall());
                    assertSame(bound, LuaCall.methodTarget(second, bound));
                }
                var add = first.get("add");
                CompiledJavaCall.invokeCompiled(g, add, LuaValue.valueOf(17));
                assertSame(g, ((JavaMethod.JavaOOMethod) add).compiledCall().ownerGlobals);
                assertEquals(java.util.List.of(17), lists);
            });
        } finally { g.close(); }
    }

    public static final class Target {
        int value;
        int failures;

        public boolean stackPath() {
            return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getClassName().equals(JavaMethod.JavaOOMethod.class.getName())
                            && frame.getMethodName().equals("callOnStack")));
        }
        public void put(int n) { value = n; }
        public int read() { return value; }
        public boolean same(Target other) { return this == other; }
        public int pair(int a, int b) { return 10 * a + b; }
        public int triple(int a, int b, int c) { return 100 * a + pair(b, c); }
        public int spread(int... values) { return values.length; }
        public String pick(int n) { return "int"; }
        public String pick(long n) { return "long"; }
        public int nest(int n, LuaFunction again) {
            return n == 0 ? 0 : n + LuaCall.callLua(again, LuaValue.valueOf(n - 1)).arg1().toint();
        }
        public void fail(int value) {
            failures++;
            throw new IllegalStateException("failure " + value);
        }
    }

    @Test public void stackCallsPreserveSelfFluentVoidAndFallbackSelection() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.set("t", new JavaObject(new Target()));
            var out = g.execute("""
                    assert(t.stackPath() == t:stackPath())
                    assert(t.same(t) and t:same(t))
                    assert(t:put(7) == t and t.read() == 7)
                    assert(t.put(9):read() == 9)
                    assert(t:pair(1,2) == 12 and t.pair(3,4) == 34)
                    assert(t:triple(1,2,3) == 123 and t.triple(4,5,6) == 456)
                    assert(t:spread(1,2) == 2 and t.spread({1,2,3}) == 3)
                    assert(t:pick(1) == "int" and t.pick(4294967297) == "long")
                    return t.stackPath()
                    """);
            assertEquals(LuaFunction.LIB_CALLONSTACK, out.arg1().checkboolean());
        } finally { g.close(); }
    }

    @Test public void failuresDoNotReplayAndRecursiveCallbacksCanGrowStack() {
        var g = LuaPlatform.standardGlobals();
        var t = new Target();
        try {
            g.set("t", new JavaObject(t));
            var out = g.execute("""
                    local ok,msg = pcall(function() t:fail(17) end)
                    assert(not ok and string.find(msg, "failure 17", 1, true))
                    assert(not pcall(function() t.put(2147483648) end))
                    assert(not pcall(function() t:pair(1) end))
                    local function again(n) return t:nest(n, again) end
                    return again(12), t:pair(4,2)
                    """);
            assertEquals(1, t.failures);
            assertEquals(78, out.arg1().toint());
            assertEquals(42, out.arg(2).toint());
        } finally { g.close(); }
    }

    @Test public void boundVarargsPathNeverSlicesAFixedArgumentList() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.runGuarded(() -> {
                var obj = new JavaObject(new Target());
                var method = LuaCall.methodTarget(obj, obj.getJavaMethod(LuaValue.valueOf("pair"))).checkfunction();
                var args = new Varargs() {
                    @Override public LuaValue arg1() { return obj; }
                    @Override public int narg() { return 3; }
                    @Override public LuaValue arg(int i) {
                        return switch (i) {
                            case 1 -> obj;
                            case 2, 3 -> LuaValue.valueOf(i);
                            default -> LuaValue.NIL;
                        };
                    }
                    @Override public Varargs subargs(int from) { throw new AssertionError("copied"); }
                };
                assertEquals(23, method.call(args).arg1().toint());
            });
        } finally { g.close(); }
    }
}
