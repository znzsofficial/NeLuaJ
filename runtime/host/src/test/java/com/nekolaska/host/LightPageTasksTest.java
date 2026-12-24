package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.light.LightPageTasks;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import static org.junit.Assert.*;

public class LightPageTasksTest {
    private final LinkedBlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();

    private void expect(Object... expected) throws Exception {
        var result = results.poll(5, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
        assertArrayEquals(expected, result.value);
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void pageProbe() throws Exception {
        LightPageProbe.run();
    }

    @Test public void moduleCanRecoverFromUnknownProgramRecursiveLaunchAndInvalidInput() throws Exception {
        String source = """
                return function()
                    local function attempt(name, value)
                        local kind
                        __nl_try(function()
                            __nl_await(Task.request("light", name, value))
                        end, function(e) kind = e.kind end)
                        return kind
                    end
                    local a = attempt("return 1", 3)
                    local b = attempt("recursive", 4)
                    local c = attempt("id", 2.5)
                    local d = attempt("spin", 5)
                    return a,b,c,d,__nl_await(Task.request("ordinary")),
                        __nl_await(Task.request("light", "id", 8, false, nil))
                end
                """;
        var modules = new ModuleBundle(path -> new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                "main.lua");
        var runtime = new LuaRuntime(modules, getClass().getClassLoader());
        var tasks = new LightPageTasks(Map.of(
                "recursive", LightTask.compile("return await('light', 'id')"),
                "spin", LightTask.compile("while true do continue end", 24),
                "id", LightTask.compile("return await('light.input')")), 5000);
        LuaTaskHost.Requests requests = (name, reply) -> {
            if (!"ordinary".equals(name)) throw new IllegalArgumentException(name);
            reply.success("host");
            return null;
        };
        try (var page = runtime.newPage(1, 0, errors::add, g -> {}, requests, tasks)) {
            page.startModule("main", 5000, results::add);
            expect("Request", "Request", "Request", "Request", "host", 8L, false, null);
        }
    }

    @Test public void taskCancelDetachesAnInflightProviderAndThePageRemainsUsable() throws Exception {
        var pending = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        var released = new CountDownLatch(1);
        var tasks = new LightPageTasks(Map.of("load", LightTask.compile("return await('remote')")), 5000);
        LuaTaskHost.Requests requests = (name, reply) -> {
            pending.add(reply);
            return released::countDown;
        };
        try (var page = new LuaPage(2, 1, errors::add, g -> {}, requests, () -> {}, tasks)) {
            page.launch("start.lua", "job = Task.launch(Task.request('light','load'))", 0, results::add);
            expect();
            var late = pending.poll(5, TimeUnit.SECONDS);
            assertNotNull(late);
            page.launch("cancel.lua", "return Task.cancel(job)", 0, results::add);
            expect(true);
            assertTrue(released.await(5, TimeUnit.SECONDS));
            late.failure(new IllegalStateException("late"));
            page.launch("check.lua", "return Task.isActive(job), 42", 0, results::add);
            expect(false, 42L);
        }
    }
}
