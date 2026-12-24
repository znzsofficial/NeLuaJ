package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.Varargs;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class AwaitTraceTest {
    private static final String LONG_PATH = "jobs/" + "detail_".repeat(12) + "worker.lua";

    @Test public void uncaughtBridgeErrorUsesInnerModuleBeforeStackDisposal() throws Exception {
        var modules = new ModuleBundle(path -> new ByteArrayInputStream((path.equals("main.lua")
                ? "local child = require('" + LONG_PATH.substring(0, LONG_PATH.length() - 4).replace('/', '.') + "')"
                : "local function child()\n  bridge()\nend\nchild()").getBytes(StandardCharsets.UTF_8)),
                "main.lua", LONG_PATH);
        try (var page = new OwnerLuaPage(g -> {
            modules.install(g);
            g.set("bridge", new LuaFunction() {
                @Override public Varargs call(Varargs args) { throw new IllegalArgumentException("bad bridge"); }
            });
        }, () -> {})) {
            var failure = assertThrows(LuaError.class, () -> page.startModule("main"));
            assertTrue(failure.getMessage(), failure.getMessage().startsWith(LONG_PATH + ":2: "));
            assertTrue(failure.getMessage().contains("bad bridge"));
            assertFalse(failure.getMessageObject().toJavaString().contains(LONG_PATH));
        }
    }

    @Test public void workerPreservesLongSourceForVmAndBareNativeErrors() throws Exception {
        var queue = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (var host = new LuaTaskHost(1, 0, error -> fail(error.toString()))) {
            for (String src : new String[]{"local x=nil\nreturn x.field", "local z=1\nerror('bad input')",
                    "local z=1\nTask.request('fetch', {})"}) {
                host.launch(LONG_PATH, src, 0, (key, reply) -> null, queue::add);
                var result = queue.poll(5, TimeUnit.SECONDS);
                assertNotNull(result);
                assertEquals(TaskScope.Status.FAILURE, result.status);
                String message = result.error.getMessage();
                assertTrue(message, message.startsWith(LONG_PATH + ":2: "));
                assertEquals(message, 0, message.lastIndexOf(LONG_PATH));
            }
        }
    }

    private static final String NESTED = """
            local fetch = __nl_async(function()
                local data = __nl_await(Task.request('fetch'))
                return data
            end)
            local data = __nl_await(fetch())
            return data
            """;

    private static String failure(String message) throws Exception {
        var out = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        try (LuaTaskHost host = new LuaTaskHost(1, 0, error -> fail(error.toString()))) {
            host.launch("nested.lua", NESTED, 0, (key, reply) -> {
                reply.failure(new IllegalStateException(message));
                return null;
            }, out::add);
            var result = out.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(TaskScope.Status.FAILURE, result.status);
            return result.error.getMessage();
        }
    }

    @Test public void failedReplyReportsInnerAwaitAndItsCaller() throws Exception {
        String report = failure("offline");
        assertTrue(report, report.startsWith("nested.lua:2: offline"));
        assertTrue(report, report.contains("at nested.lua:5"));
    }

    @Test public void workerOriginStaysFirstAndDiagnosticIsBounded() throws Exception {
        String report = failure("jobs/work.lua:14: bad data");
        assertTrue(report, report.startsWith("jobs/work.lua:14: bad data\n  awaited at nested.lua:2"));
        assertTrue(report, report.contains("at nested.lua:5"));
        assertEquals(2048, failure("x".repeat(3000)).length());
    }

    @Test public void veryLongWorkerErrorKeepsItsCallerAndUnicodeBoundary() throws Exception {
        String report = failure("jobs/request.lua:9: " + "😀".repeat(1200));
        assertTrue(report.startsWith("jobs/request.lua:9: "));
        assertTrue(report.endsWith("...\n  awaited at nested.lua:2\n  at nested.lua:5"));
        assertTrue(report.length() <= 2048);
        assertFalse(Character.isHighSurrogate(report.charAt(report.indexOf("...") - 1)));
        assertEquals("p.lua:3: failed\n  at p.lua:4",
                AwaitTrace.describe("p.lua:3: failed", "p.lua:3\n  at p.lua:4"));
    }

    @Test public void catchObjectKeepsItsUnprefixedMessage() {
        var g = LuaTaskHost.newState();
        try {
            g.runGuarded(() -> {
                var failure = LuaAsync.failure(g, g.running, new TimeoutException("late"));
                assertEquals("Timeout", failure.get("kind").toJavaString());
                assertEquals("late", failure.get("message").toJavaString());
                assertTrue(failure.get("trace").isnil());
                var wrapped = LuaAsync.failure(g, g.running,
                        new IllegalStateException("outer", new IllegalArgumentException("job.lua:3: bad")));
                assertEquals("outer", wrapped.get("message").toJavaString());
                assertTrue(wrapped.get("origin").isnil());
                assertEquals("", AwaitTrace.origin(new IllegalStateException("outer",
                        new IllegalArgumentException("not a path job.lua:3: bad"))));
            });
        } finally { g.close(); }
    }
}
