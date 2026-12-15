package com.nekolaska.modules;

import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaTaskHost;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class WorkerModuleTest {
    private static LuaRuntime runtime() throws Exception {
        var code = Map.of(
                "data/init.lua", "return {count=0}",
                "jobs/read.lua", """
                    local data = require("data")
                    return __nl_async(function(value, flag)
                        data.count = data.count + 1
                        __nl_await(Task.delay(0))
                        return data.count, value, flag, ui, java, Task.launch
                    end)
                    """,
                "fail.lua", "return function() return {} end",
                "nested.lua", "return function() return await('worker') end",
                "timer.lua", "return function() __nl_await(Task.delay(60000)) end");
        var bundle = new ModuleBundle(path -> new ByteArrayInputStream(code.get(path).getBytes(UTF_8)),
                code.keySet().toArray(new String[0]));
        return new LuaRuntime(bundle, WorkerModuleTest.class.getClassLoader());
    }

    @Test public void pageAndWorkersNeverShareModuleStateOrCapabilities() throws Exception {
        var runtime = runtime();
        var errors = new LinkedBlockingQueue<Throwable>();
        var out = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var jobs = runtime.newWorkers(1, 1, errors::add);
             var page = runtime.newPage(1, 1, errors::add, g -> {},
                     (LuaTaskHost.Operations) (key, args, reply) -> jobs.registerWorker(args, reply))) {
            for (int i = 0; i < 2; i++) {
                page.launch("owner.lua", """
                        local state = require("data")
                        state.count = state.count + 10
                        return state.count, __nl_await(Task.request("worker", "jobs.read", "value", false))
                        """, 3000, out::add);
                var result = out.poll(5, TimeUnit.SECONDS);
                assertNotNull(result);
                assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
                assertArrayEquals(new Object[]{10L * (i + 1), 1L, "value", false, null, null, null}, result.value);
            }
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void invalidCallsAndTimeoutDoNotPoisonOwnerQueue() throws Exception {
        var out = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var jobs = runtime().newWorkers(1, 1, e -> fail(e.toString()))) {
            for (String name : new String[]{"../jobs/read", "jobs/read.lua", "package", "unknown"})
                assertThrows(IllegalArgumentException.class, () -> jobs.launchModule(name, new Object[0], 0, out::add));
            assertThrows(IllegalArgumentException.class,
                    () -> jobs.launchModule("jobs.read", new Object[]{new Object()}, 0, out::add));
            for (String name : new String[]{"fail", "nested"}) {
                jobs.launchModule(name, new Object[0], 2000, out::add);
                assertEquals(TaskScope.Status.FAILURE, out.poll(4, TimeUnit.SECONDS).status);
            }
            jobs.launchModule("timer", new Object[0], 100, out::add);
            jobs.launchModule("jobs.read", new Object[0], 4000, out::add);
            assertEquals(TaskScope.Status.TIMEOUT, out.poll(5, TimeUnit.SECONDS).status);
            assertEquals(TaskScope.Status.SUCCESS, out.poll(5, TimeUnit.SECONDS).status);
        }
    }
}
