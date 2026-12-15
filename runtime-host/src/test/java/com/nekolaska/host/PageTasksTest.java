package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.Test;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class PageTasksTest {
    private final BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final BlockingQueue<LuaTaskHost.Reply> pending = new LinkedBlockingQueue<>();
    private final AtomicInteger releases = new AtomicInteger();

    private final LuaTaskHost.Requests requests = (key, reply) -> {
        pending.add(reply);
        return releases::incrementAndGet;
    };

    private void expect(Object... expected) throws Exception {
        var result = results.poll(5, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
        assertArrayEquals(expected, result.value);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void singleSlotLaunchSharesPageAndDiscardsResults() throws Exception {
        try (LuaPage page = new LuaPage(1, 2, errors::add, g -> {}, requests)) {
            page.launch("parent.lua", """
                    local state = {value = 0}
                    local task = __nl_async(function(t) t.value = 42 return t end)(state)
                    local handle = Task.launch(task)
                    function inspect() return state.value, Task.isActive(handle), Task.cancel(handle) end
                    return state.value, Task.isActive(handle)
                    """, 0, results::add);
            expect(0L, true);
            page.call("inspect", new Object[0], 0, results::add);
            expect(42L, false, false);
        }
    }

    @Test public void queuedCancellationAndRejectionBeforeConsumption() throws Exception {
        try (LuaPage page = new LuaPage(1, 1, errors::add, g -> {}, requests)) {
            page.launch("full.lua", """
                    local h = Task.launch(Task.request("never"))
                    local cold = __nl_async(function() return 12 end)()
                    local caught = false
                    __nl_try(function() Task.launch(cold) end, function() caught = true end)
                    return caught, Task.cancel(h), Task.cancel(h), Task.isActive(h), __nl_await(cold)
                    """, 0, results::add);
            expect(true, true, false, false, 12L);
            assertTrue(pending.isEmpty());
        }
    }

    @Test public void cancellingRunningLaunchClosesRequestAndIgnoresLateReply() throws Exception {
        try (LuaPage page = new LuaPage(2, 1, errors::add, g -> {}, requests)) {
            page.launch("start.lua", "job = Task.launch(Task.request('hang'))", 0, results::add);
            expect();
            var late = pending.poll(5, TimeUnit.SECONDS);
            assertNotNull(late);
            page.launch("stop.lua", "return Task.isActive(job), Task.cancel(job)", 0, results::add);
            expect(true, true);
            late.success("late");
            page.launch("check.lua", "return Task.isActive(job)", 0, results::add);
            expect(false);
            assertEquals(1, releases.get());
        }
    }

    @Test public void pageCloseReleasesSuspensionAndDropsQueuedLaunch() throws Exception {
        var closed = new CountDownLatch(1);
        try (LuaPage page = new LuaPage(1, 2, errors::add, g -> {}, requests)) {
            page.launch("start.lua", """
                    Task.launch(Task.request("active"))
                    Task.launch(Task.request("queued"))
                    """, 0, results::add);
            expect();
            var late = pending.poll(5, TimeUnit.SECONDS);
            assertNotNull(late);
            page.close(closed::countDown);
            assertTrue(closed.await(5, TimeUnit.SECONDS));
            late.success("late");
            assertEquals(1, releases.get());
            assertTrue(pending.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
