package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.Test;
import org.luajvm.core.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class RunningCancellationTest {
    @Test public void cancelDuringBytecodeRunsFinalizersWithoutEnteringCatch() throws Exception {
        cancelIn("while n < 10000 do n = n + 1 end");
    }

    @Test public void optimizedIntegerForAlsoObservesCancellation() throws Exception {
        cancelIn("for i = 1, 10000 do n = n + i end");
    }

    private void cancelIn(String loop) throws Exception {
        var started = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var errors = new LinkedBlockingQueue<Throwable>();
        var results = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var page = new LuaPage(1, 1, errors::add, g -> g.set("started", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                started.countDown();
                try {
                    if (!cancelled.await(5, TimeUnit.SECONDS)) throw new AssertionError("missing cancellation");
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                return NONE;
            }
        }), (key, reply) -> null)) {
            var job = page.launch("compute.lua", """
                    trace = ""
                    __nl_try(function()
                        local guard <close> = __nl_defer(function() trace = trace .. "D" end)
                        started()
                        local n = 0
                        %s
                        trace = "completed" .. n
                    end, function() trace = "caught" end, function() trace = trace .. "F" end)
                    """.formatted(loop), 0, results::add);
            assertTrue(started.await(5, TimeUnit.SECONDS));
            try { assertTrue(job.cancel()); } finally { cancelled.countDown(); }
            assertEquals(TaskScope.Status.CANCELLED, results.poll(5, TimeUnit.SECONDS).status);
            page.launch("check.lua", "return trace", 0, results::add);
            assertArrayEquals(new Object[]{"DF"}, results.poll(5, TimeUnit.SECONDS).value);
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
