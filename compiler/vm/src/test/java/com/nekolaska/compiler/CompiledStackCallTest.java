package com.nekolaska.compiler;

import org.junit.Test;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import static org.junit.Assert.*;

public class CompiledStackCallTest {
    private static void checkStack(Globals g, LuaFunction fn, LuaValue expected, LuaValue... args) {
        g.runGuarded(() -> {
            var thread = g.running;
            int base = thread.top;
            thread.stack[base] = fn;
            System.arraycopy(args, 0, thread.stack, base + 1, args.length);
            int top = thread.top = base + 1 + args.length;
            thread.stack[top] = LuaValue.FALSE;
            try {
                int count = fn.callOnStack(thread, base, args.length);
                assertEquals(expected == null ? -1 : 1, count);
                assertEquals(top + Math.max(0, count), thread.top);
                assertSame(fn, thread.stack[base]);
                for (int i = 0; i < args.length; i++) assertSame(args[i], thread.stack[base + 1 + i]);
                if (expected == null) assertSame(LuaValue.FALSE, thread.stack[top]);
                else {
                    assertEquals(expected.getClass(), thread.stack[top].getClass());
                    assertEquals(expected, thread.stack[top]);
                }
            } finally {
                java.util.Arrays.fill(thread.stack, base, top + 1, LuaValue.NIL);
                thread.top = base;
            }
        });
    }

    @Test public void fastCallsAndMissesRespectTheExistingFrame() {
        var g = LuaPlatform.bareGlobals();
        var other = LuaPlatform.bareGlobals();
        try {
            var functions = new DynamicClassTest.Loader().run(g, """
                return function(a,b,c,d) return a*b+c-d end,
                       function(x) return x,nil,42 end,
                       function(b) return not b end
                """);
            var f = functions.arg1().checkfunction();
            var tuple = functions.arg(2).checkfunction();
            var flip = functions.arg(3).checkfunction();
            checkStack(g, f, LuaValue.valueOf(12), LuaValue.valueOf(3), LuaValue.valueOf(4), LuaValue.ONE, LuaValue.ONE);
            checkStack(g, f, LuaValue.valueOf(6.5), LuaValue.valueOf(1.5), LuaValue.valueOf(4.0),
                    LuaValue.valueOf(1.5), LuaValue.valueOf(1.0));
            checkStack(g, f, null, LuaValue.ONE, LuaValue.ONE, LuaValue.ONE, LuaValue.valueOf(1.0));
            checkStack(g, flip, LuaValue.TRUE, LuaValue.FALSE);
            checkStack(other, flip, null, LuaValue.FALSE);
            checkStack(g, flip, null);
            checkStack(g, flip, null, LuaValue.FALSE, LuaValue.TRUE);
            checkStack(g, tuple, null, LuaValue.TRUE);
            var result = g.invoke(tuple, LuaValue.TRUE);
            assertEquals(3, result.narg());
            assertSame(LuaValue.NIL, result.arg(2));
            assertEquals(42L, result.arg(3).tolong());
        } finally { g.close(); other.close(); }
    }

    @Test public void anonymousLeafFallsBackBeforeExecutingMetamethods() {
        var g = LuaPlatform.bareGlobals();
        try {
            var fn = new DynamicClassTest.Loader().run(g, "return function(n) return n+1 end").arg1().checkfunction();
            checkStack(g, fn, LuaValue.valueOf(2), LuaValue.ONE);
            var target = new LuaTable();
            g.runGuarded(() -> {
                target.setmetatable(g.execute("return {__add=function(t,n) t.count=(t.count or 0)+1 return 42 end}").arg1());
                g.set("target", target);
                g.set("inc", fn);
            });
            checkStack(g, fn, null, target);
            var result = g.execute("local n=inc(target) return n,target.count,inc(41)");
            assertEquals(42L, result.arg1().tolong());
            assertEquals(1L, result.arg(2).tolong());
            assertEquals(42L, result.arg(3).tolong());
            assertThrows(LuaError.class, () -> g.execute("return inc(nil)"));
            assertEquals(2L, g.execute("return inc(1)").arg1().tolong());
        } finally { g.close(); }
    }
}
