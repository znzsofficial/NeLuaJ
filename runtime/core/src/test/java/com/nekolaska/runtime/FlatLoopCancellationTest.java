package com.nekolaska.runtime;

import org.junit.Test;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.FlatIFor;
import org.luajvm.vm.FlatTFor;
import org.luajvm.vm.LuaPlatform;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class FlatLoopCancellationTest {
    // Distinguish actual fast-path polling from ordinary dispatch, without a timing race.
    private static boolean inside(Class<?> path) {
        return StackWalker.getInstance().walk(frames ->
                frames.anyMatch(frame -> frame.getClassName().equals(path.getName())));
    }

    @Test public void cancellationClosesOnceBeforeTheStatementFollowingTheLoop() {
        checkClose("for v=1,8192 do", FlatIFor.class);
        checkClose("for _,v in ipairs(array) do", FlatTFor.class);
        checkClose("for _,v in pairs(array) do", FlatTFor.class);
        checkClose("for _,v in pairs(hash) do", FlatTFor.class);
    }

    private static void checkClose(String loop, Class<?> path) {
        var g = LuaPlatform.standardGlobals();
        try {
            // Prepare outside the worker so cancellation can only occur during traversal.
            var fn = g.execute("""
                    array, hash, trace = {}, {}, ''
                    for i=1,8192 do array[i]=i hash[-i]=i end
                    return function()
                        trace = trace .. 'B'
                        local guard <close> = setmetatable({}, {
                            __close = function() trace = trace .. 'C' end
                        })
                        local sum = 0
                        %s sum=sum+v end
                        trace = trace .. 'A'
                        return sum
                    end
                    """.formatted(loop)).arg1().checkfunction();
            var worker = g.withExecutionLock(() -> new LuaThread(g, fn));
            var polls = new AtomicInteger();
            worker.setCancellationProbe(() -> inside(path) && polls.incrementAndGet() == 2);
            worker.lua_resume(LuaValue.NONE);
            assertEquals(loop, 2, polls.get());
            assertEquals(loop, "dead", worker.auxstatus());
            assertEquals(loop, "BC", g.get("trace").checkJavaString());
            assertFalse(worker.lua_resume(LuaValue.NONE).arg1().toboolean());
            assertEquals(loop, "BC", g.get("trace").checkJavaString());
        } finally { g.close(); }
    }

    @Test public void ownerProbePollsInsideIterationAndNonIntegerBailDoesNotRepeatAPrefix() {
        var g = LuaPlatform.standardGlobals();
        try {
            g.execute("array={} for i=1,8192 do array[i]=1 end array[4097]=0.5");
            for (String iterator : new String[]{"ipairs", "pairs"}) {
                var polls = new AtomicInteger();
                g.running.setInstructionProbe(() -> {
                    if (inside(FlatTFor.class)) polls.incrementAndGet();
                });
                try {
                    var result = g.execute("local s=0 for _,v in " + iterator + "(array) do s=s+v end return s");
                    assertTrue(iterator, polls.get() >= 3);
                    assertEquals(iterator, 8191.5, result.arg1().todouble(), 0.0);
                } finally { g.running.setInstructionProbe(null); }
            }
        } finally { g.close(); }
    }
}
