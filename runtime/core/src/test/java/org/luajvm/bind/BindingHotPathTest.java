package org.luajvm.bind;

import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class BindingHotPathTest {
    public static final class Target {
        private String chosen;
        public String read() { return chosen; }
        public void setAmount(int value) { chosen = "int"; }
        public void setAmount(long value) { chosen = "long"; }
        public String pick(int value) { return "int"; }
        public String pick(long value) { return "long"; }
        public boolean stack(int value) {
            return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                    frame.getClassName().equals(JavaMethod.JavaOOMethod.class.getName())
                            && frame.getMethodName().equals("callOnStack")));
        }
        public boolean stack(long value) { return stack(0); }
    }

    @Test public void methodsKeepTheirReceiverAndIdentityAsTheCacheGrows() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.runGuarded(() -> {
                var first = new JavaObject(new Target());
                var second = new JavaObject(new Target());
                var key = LuaValue.valueOf("pick");
                var pick = first.getJavaMethod(key);
                assertSame(pick, first.get(key));
                first.getJavaMethod(LuaValue.valueOf("read"));
                first.getJavaMethod(LuaValue.valueOf("stack"));
                assertSame(pick, first.getJavaMethod(key));
                assertNotSame(pick, second.getJavaMethod(key));
            });
        } finally { g.close(); }
    }

    @Test public void settersAndBoundMethodsRescoreNumbersEvenOnTheStack() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.set("t", new JavaObject(new Target()));
            var out = g.execute("""
                    for _,n in ipairs({1, 4294967297, 1}) do
                        local expected = n==1 and 'int' or 'long'
                        t.amount = n
                        assert(t:read() == expected)
                        assert(t.pick(n) == expected and t:pick(n) == expected)
                    end
                    return t.stack(1), t:stack(4294967297)
                    """);
            assertEquals(LuaFunction.LIB_CALLONSTACK, out.arg1().checkboolean());
            assertEquals(LuaFunction.LIB_CALLONSTACK, out.arg(2).checkboolean());
        } finally { g.close(); }
    }

    @Test public void overloadScanReadsArityOnceButNeverCachesTheWinner() throws Exception {
        var wide = JavaMethod.forMethod(Target.class.getMethod("pick", long.class));
        var narrow = JavaMethod.forMethod(Target.class.getMethod("pick", int.class));
        var candidates = new JavaMethod[]{narrow, wide};
        class Args extends Varargs {
            int reads;
            LuaValue value;
            @Override public LuaValue arg1() { return value; }
            @Override public LuaValue arg(int n) { return n == 1 ? value : LuaValue.NIL; }
            @Override public int narg() { reads++; return 1; }
        }
        var args = new Args();
        args.value = LuaValue.valueOf(1L << 32);
        assertSame(wide, ExecutableBinding.select(candidates, args));
        assertEquals(1, args.reads);
        args.value = LuaValue.ONE;
        assertSame(narrow, ExecutableBinding.select(candidates, args));
        assertEquals(2, args.reads);
    }

    private interface Root {}
    private interface Child extends Root {}
    private static class Parent implements Root {}
    private static class Derived extends Parent implements Child {}

    @Test public void hierarchyScoringRetainsShortestDistanceAndRejectsUnrelatedTypes() {
        assertEquals(2, Coercion.inheritanceLevels(Object.class, Derived.class));
        assertEquals(1, Coercion.inheritanceLevels(Parent.class, Derived.class));
        assertEquals(2, Coercion.inheritanceLevels(Root.class, Derived.class));
        assertEquals(1, Coercion.inheritanceLevels(Cloneable.class, int[].class));
        assertEquals(Coercion.SCORE_UNCOERCIBLE, Coercion.inheritanceLevels(Number.class, Derived.class));
        assertEquals(Coercion.SCORE_UNCOERCIBLE, Coercion.inheritanceLevels(Object.class, Child.class));
    }
}
