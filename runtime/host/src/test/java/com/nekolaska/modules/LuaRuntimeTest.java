package com.nekolaska.modules;

import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaTaskHost;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import java.io.ByteArrayInputStream;
import java.util.concurrent.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LuaRuntimeTest {
    public static final class View {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
        Runnable click;
        java.util.function.Consumer<String> changed;
        public void onText(String id, org.luajvm.core.LuaValue fn) {
            changed = com.nekolaska.runtime.PageJavaContext.current().bindLatest(id, fn);
        }
        public void bind(Runnable listener) { click = listener; }
        public void show(String text) { messages.add(text); }
    }

    @Test public void pendingInputCoalescesAcrossSuspensionAndClicksStayOrdered() throws Exception {
        String code = """
            return function()
                local n = 0
                view.bind(function() n = n + 1; view.show("click" .. n) end)
                view.onText("name", function(v)
                    if v == "first" then await("hold") end
                    if v == "bad" then error("recoverable") end
                    view.show(v)
                end)
            end
            """;
        var bundle = new ModuleBundle(p -> new ByteArrayInputStream(code.getBytes(UTF_8)), "main.lua");
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        var errors = new LinkedBlockingQueue<Throwable>();
        var hold = new CompletableFuture<LuaTaskHost.Reply>();
        var view = new View();
        try (var page = runtime.newPage(2, 2, errors::add, g -> g.set("view", Coercion.toLua(g, view)),
                (key, reply) -> { hold.complete(reply); return null; })) {
            var ready = new CompletableFuture<TaskScope.Result<Object[]>>();
            page.startModule("main", 2000, ready::complete);
            assertEquals(TaskScope.Status.SUCCESS, ready.get(4, TimeUnit.SECONDS).status);
            view.changed.accept("first");
            var resume = hold.get(4, TimeUnit.SECONDS);
            for (int i = 0; i < 1000; i++) view.changed.accept("text" + i);
            view.click.run();
            view.click.run();
            assertEquals("click1", view.messages.poll(4, TimeUnit.SECONDS));
            assertEquals("click2", view.messages.poll(4, TimeUnit.SECONDS));
            resume.success();
            assertEquals("first", view.messages.poll(4, TimeUnit.SECONDS));
            assertEquals("text999", view.messages.poll(4, TimeUnit.SECONDS));
            view.changed.accept("bad");
            var error = errors.poll(4, TimeUnit.SECONDS);
            assertNotNull(error);
            assertTrue(error.toString(), error.getMessage().contains("recoverable"));
            view.changed.accept("after");
            assertEquals("after", view.messages.poll(4, TimeUnit.SECONDS));
            assertTrue(errors.isEmpty());
        }
    }

    @Test public void externalListenerCanSuspendAndResumeWithoutCrossingPageBoundary() throws Exception {
        String code = """
            local state = {n = 0}
            return function()
                view.bind(function()
                    state.n = state.n + 1
                    local label = await('load')
                    view.show(label .. state.n)
                end)
            end
            """;
        var bundle = new ModuleBundle(p -> new ByteArrayInputStream(code.getBytes(UTF_8)), "screen.lua");
        var runtime = new LuaRuntime(bundle, getClass().getClassLoader());
        var errors = new LinkedBlockingQueue<Throwable>();
        var requests = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        for (int i = 0; i < 2; i++) {
            View view = new View();
            var page = runtime.newPage(2, 4, errors::add, g -> g.set("view", Coercion.toLua(g, view)),
                    (key, reply) -> { requests.add(reply); return null; });
            var closed = new CountDownLatch(1);
            try {
                var ready = new CompletableFuture<TaskScope.Result<Object[]>>();
                page.startModule("screen", 2000, ready::complete);
                var result = ready.get(4, TimeUnit.SECONDS);
                assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
                for (int n = 1; n <= 2; n++) {
                    view.click.run();
                    var reply = requests.poll(3, TimeUnit.SECONDS);
                    assertNotNull(errors.toString(), reply);
                    reply.success("card");
                    assertEquals(errors.toString(), "card" + n, view.messages.poll(3, TimeUnit.SECONDS));
                }
            } finally { page.close(closed::countDown); }
            assertTrue(closed.await(3, TimeUnit.SECONDS));
            view.click.run();
            assertTrue(requests.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
