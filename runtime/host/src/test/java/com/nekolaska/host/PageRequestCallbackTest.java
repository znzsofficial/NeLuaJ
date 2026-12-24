package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.Test;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class PageRequestCallbackTest {
    private final BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final BlockingQueue<LuaTaskHost.Reply> pending = new LinkedBlockingQueue<>();
    private final AtomicInteger releases = new AtomicInteger();

    private LuaPage page(int active) {
        return new LuaPage(active, 4, errors::add, g -> {}, (key, reply) -> {
            pending.add(reply);
            return releases::incrementAndGet;
        });
    }

    private LuaTaskHost.Reply reply() throws Exception {
        var next = pending.poll(5, TimeUnit.SECONDS);
        assertNotNull(next);
        return next;
    }

    private void run(LuaPage page, String source, Object... expected) throws Exception {
        page.launch("callback.lua", source, 0, results::add);
        var result = results.poll(5, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
        assertArrayEquals(expected, result.value);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void singleSlotDeliversExactTupleOnlyOnceAndDiscardsCallbackReturns() throws Exception {
        try (LuaPage page = page(1)) {
            run(page, """
                    local saved = 40
                    count = 0
                    job = Task.launch(Task.request('fetch'), function(...)
                        count = count + 1
                        size = select('#', ...)
                        local first
                        first, second, third = ...
                        answer = first + saved
                        return {}
                    end)
                    return count, Task.isActive(job)
                    """, 0L, true);
            var request = reply();
            request.success(2, false, null);
            request.failure(new IllegalStateException("late"));
            run(page, "return count, size, answer, second, third, Task.isActive(job)",
                    1L, 3L, 42L, false, null, false);
            assertEquals(1, releases.get());
        }
    }

    @Test public void validationLeavesColdValuesUsableAndFailureIsDeliveredAsText() throws Exception {
        try (LuaPage page = page(1)) {
            run(page, """
                    local req = Task.request('fetch')
                    local async = __nl_async(function() return 42 end)
                    local body = async()
                    local rejected = 0
                    local function caught() rejected = rejected + 1 end
                    local function done(...) size = select('#', ...) value, message = ... end
                    __nl_try(function() Task.launch(req, async) end, caught)
                    __nl_try(function() Task.launch(req, nil) end, caught)
                    __nl_try(function() Task.launch(body, done) end, caught)
                    Task.launch(req, done)
                    __nl_try(function() Task.launch(req, done) end, caught)
                    return rejected, __nl_await(body)
                    """, 4L, 42L);
            var request = reply();
            request.failure(new IllegalArgumentException("offline"));
            request.success(1);
            run(page, "return size, value, message", 2L, null, "offline");
            assertTrue(pending.isEmpty());
        }
    }

    @Test public void cancelledRequestDropsLateReply() throws Exception {
        try (LuaPage page = page(2)) {
            run(page, "job = Task.launch(Task.request('fetch'), function() called = true end)");
            var request = reply();
            run(page, "return Task.cancel(job)", true);
            request.success(1);
            run(page, "return Task.isActive(job), called", false, null);
            assertEquals(1, releases.get());
        }
    }

    @Test public void callbackCannotSuspendOrTurnItsOwnFailureIntoASecondDelivery() throws Exception {
        try (LuaPage page = page(1)) {
            run(page, """
                    count = 0
                    Task.launch(Task.request('fetch'), function(...)
                        count = count + 1
                        size = select('#', ...)
                        __nl_await(Task.request('forbidden'))
                    end)
                    """);
            reply().success();
            var failure = errors.poll(5, TimeUnit.SECONDS);
            assertNotNull(failure);
            assertTrue(failure.getMessage(), failure.getMessage().contains("yield"));
            run(page, "return count, size", 1L, 0L);
            assertTrue(pending.isEmpty());
        }
    }
}
