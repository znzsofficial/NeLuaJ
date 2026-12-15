package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class WorkerProjectTest {
    @Test public void compiledWorkerOutsideRequireGraphHasFreshStateAndReturnsOpenResults() throws Exception {
        var sources = Map.of(
                "main.lua", """
                    --!nelua
                    return async function()
                        local a = await Task.request("worker", "jobs.add", 41)
                        local b,c,d = await Task.request("worker", "jobs.add", 9)
                        return a,b,c,d
                    end
                    """,
                "jobs/add/init.lua", """
                    --!nelua
                    local counter = 0
                    return async function(n: Int): Int
                        counter += 1
                        await Task.delay(0)
                        return n + counter, nil, false
                    end
                    """);
        var result = ApplicationCompiler.compile(sources);
        assertTrue(result.diagnostics().toString(), result.ok());
        var bundle = ModuleBundle.compiled(path -> new ByteArrayInputStream(
                result.artifacts().get(path.substring(0, path.length() - 1)).bytecode()),
                sources.keySet().toArray(String[]::new));
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        var errors = new LinkedBlockingQueue<Throwable>();
        var replies = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var pool = runtime.newWorkers(1, 1, errors::add);
             var page = runtime.newPage(1, 0, errors::add, g -> {},
                     (LuaTaskHost.Operations) (op, args, reply) -> {
                         if (!"worker".equals(op)) throw new IllegalArgumentException(op);
                         return pool.registerWorker(args, reply);
                     })) {
            page.startModule("main", 5000, replies::add);
            var out = replies.poll(6, TimeUnit.SECONDS);
            assertNotNull(out);
            assertEquals(String.valueOf(out.error), TaskScope.Status.SUCCESS, out.status);
            assertArrayEquals(new Object[]{42L, 10L, null, false}, out.value);
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
