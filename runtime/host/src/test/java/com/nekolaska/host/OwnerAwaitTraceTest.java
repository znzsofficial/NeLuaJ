package com.nekolaska.host;

import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.bind.TrustedJava;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

/** Drive the real native page SAM -> owner VM -> request delivery loop. */
public class OwnerAwaitTraceTest {
    public interface Click { void onClick(); }
    public static final class Button {
        Click click;
        public void setOnClickListener(Click listener) { click = listener; }
    }
    private static final String CHILD = "jobs/" + "deep_".repeat(16) + "load";
    private final Button button = new Button();
    private final LinkedBlockingQueue<LuaTaskHost.Reply> replies = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Runnable> posted = new LinkedBlockingQueue<>();

    private OwnerLuaPage page() throws IOException {
        String main = """
                local load = require('%s')
                button.onClick = __nl_async(function()
                    local data = __nl_await(load())
                    return data
                end)
                """.formatted(CHILD.replace('/', '.'));
        String child = """
                return __nl_async(function()
                    local data = __nl_await(Task.request('load'))
                    if not data then error("missing value") end
                    return data
                end)
                """;
        var modules = new ModuleBundle(path -> new ByteArrayInputStream(
                (path.equals("main.lua") ? main : child).getBytes(UTF_8)), "main.lua", CHILD + ".lua");
        var runtime = new LuaRuntime(modules, getClass().getClassLoader());
        var page = runtime.newSynchronousPage(errors::add, g -> {
            TrustedJava.install(g);
            g.set("button", Coercion.toLua(g, button));
        });
        page.enableRequests((key, reply) -> { replies.add(reply); return null; }, posted::add, errors::add);
        page.startModule("main");
        page.resume();
        return page;
    }

    private <T> T next(LinkedBlockingQueue<T> queue) throws InterruptedException {
        T value = queue.poll(5, TimeUnit.SECONDS);
        assertNotNull(errors.toString(), value);
        return value;
    }

    @Test public void wrappedWorkerOriginAndNestedAwaitSitesSurviveRelease() throws Exception {
        try (var page = page()) {
            button.click.onClick();
            next(replies).failure(new IOException("request failed", new IOException("worker.lua:7: network")));
            next(posted).run();
            var failure = next(errors);
            assertNull(failure.getCause());
            String trace = failure.getMessage();
            assertTrue(trace, trace.startsWith("worker.lua:7: network\n  request: request failed"));
            assertTrue(trace, trace.contains("awaited at " + CHILD + ".lua:2"));
            assertTrue(trace, trace.contains("awaited at main.lua:3"));
            button.click.onClick();
            next(replies).success(true);
            next(posted).run();
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void failureAfterSuccessfulResumeStartsAtTheFaultAndShowsOriginalAwait() throws Exception {
        try (var page = page()) {
            button.click.onClick();
            next(replies).success(false);
            next(posted).run();
            String trace = next(errors).getMessage();
            assertTrue(trace, trace.startsWith(CHILD + ".lua:3: missing value"));
            assertTrue(trace, trace.contains("awaited at main.lua:3"));
            assertTrue(trace, trace.endsWith("resumed from " + CHILD + ".lua:2"));
        }
    }

    @Test public void malformedReplyPointsToAwaitAndTornDownPagesIgnoreLateErrors() throws Exception {
        Runnable late;
        try (var page = page()) {
            button.click.onClick();
            next(replies).success(new Object());
            next(posted).run();
            String trace = next(errors).getMessage();
            assertTrue(trace, trace.startsWith(CHILD + ".lua:2: Unsupported task reply value"));
            button.click.onClick();
            next(replies).failure(new IOException("late"));
            late = next(posted);
        }
        late.run();
        assertTrue(errors.toString(), errors.isEmpty());
    }
}
