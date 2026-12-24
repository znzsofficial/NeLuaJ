package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.light.LightPageTasks;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared JVM and ART fixture. Invoke only from a test driver thread. */
public final class LightPageProbe {
    private LightPageProbe() {}

    public static void run() throws Exception {
        var errors = new LinkedBlockingQueue<Throwable>();
        var results = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        var waiting = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        var releases = new AtomicInteger();
        var closed = new CountDownLatch(1);
        var program = LightTask.compile("local n,flag,tail=await('light.input') " +
                "local function update() n=n+await('delta',n) end " +
                "update() return n,flag,tail");
        var tasks = new LightPageTasks(Collections.singletonMap("sum", program), 10000);
        LuaTaskHost.Operations provider = (key, args, reply) -> {
            if (!"delta".equals(key) || !Arrays.equals(args, new Object[]{5L}))
                throw new IllegalArgumentException("Unexpected operation " + key);
            waiting.add(reply);
            return releases::incrementAndGet;
        };
        // Even a single-slot page can await a program that suspends again.
        try (var page = new LuaPage(1, 0, errors::add, g -> {}, provider, () -> {
            if (releases.get() != 2) errors.add(new AssertionError("State closed before program cleanup"));
        }, tasks)) {
            String code = "return __nl_await(Task.request('light','sum',5,false,nil))";
            page.launch("light.lua", code, 10000, results::add);
            var pending = waiting.poll(5, TimeUnit.SECONDS);
            if (pending == null) throw new AssertionError("Light task did not suspend");
            pending.success(37L);
            pending.success(99L);
            var result = results.poll(5, TimeUnit.SECONDS);
            if (result == null || result.status != TaskScope.Status.SUCCESS || releases.get() != 1 ||
                    !Arrays.equals(result.value, new Object[]{42L, false, null}))
                throw new AssertionError("Light task resume failed", result == null ? null : result.error);

            page.launch("late.lua", code, 10000, results::add);
            var late = waiting.poll(5, TimeUnit.SECONDS);
            if (late == null) throw new AssertionError("Light task did not restart");
            page.close(closed::countDown);
            if (!closed.await(5, TimeUnit.SECONDS)) throw new AssertionError("Page cleanup timed out");
            late.success(1L);
            if (!errors.isEmpty() || !results.isEmpty() || !waiting.isEmpty() || releases.get() != 2)
                throw new AssertionError("Unexpected post-close delivery", errors.peek());
        }
    }
}
