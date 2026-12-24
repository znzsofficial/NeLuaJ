package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.Test;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class LuaControlTest {
    @Test public void protectedYieldRecoversStackAndPreservesValues() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> out = new LinkedBlockingQueue<>();
        try (LuaTaskHost host = new LuaTaskHost(1, 0, error -> fail(error.toString()))) {
            host.launch("protect.lua", """
                local log, problem = "", {}
                local tag, unpack = __nl_try(function()
                    local guard <close> = __nl_defer(function() log = log .. "d" end)
                    log = await("first")
                    error(problem)
                end, function(e)
                    if e ~= problem then error("lost object") end
                    log = log .. await("second")
                    return 2, nil, false, 3, nil
                end, function() log = log .. "f" end)
                return log, tag, unpack()
                """, 0, (key, reply) -> {
                reply.success(key);
                return null;
            }, out::add);
            var result = out.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            assertNull(result.error);
            assertArrayEquals(new Object[]{"firstdsecondf", 2L, null, false, 3L, null}, result.value);
        }
    }

    @Test public void cancellingSuspensionClosesInOrderWithoutEnteringHandler() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> out = new LinkedBlockingQueue<>();
        BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        BlockingQueue<LuaTaskHost.Reply> pending = new LinkedBlockingQueue<>();
        try (LuaPage page = new LuaPage(1, 1, errors::add, g -> {}, (key, reply) -> {
            pending.add(reply);
            return null;
        })) {
            var task = page.launch("close.lua", """
                log = ""
                local guard <close> = __nl_defer(function() log = log .. "outer" end)
                __nl_try(function()
                    local guard <close> = __nl_defer(function() log = log .. "inner" end)
                    await("cancel")
                end, function() log = log .. "caught" end, function() log = log .. "finally" end)
                """, 0, out::add);
            var late = pending.poll(5, TimeUnit.SECONDS);
            assertNotNull(late);
            assertTrue(task.cancel());
            assertEquals(TaskScope.Status.CANCELLED, out.poll(5, TimeUnit.SECONDS).status);
            late.success("late");
            page.launch("observe.lua", "return log", 0, out::add);
            assertArrayEquals(new Object[]{"innerfinallyouter"}, out.poll(5, TimeUnit.SECONDS).value);
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
