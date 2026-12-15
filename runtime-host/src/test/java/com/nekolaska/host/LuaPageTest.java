package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.runtime.PageJavaContext;
import org.junit.Test;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

public class LuaPageTest {
    private final BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
    private final BlockingQueue<LuaTaskHost.Reply> replies = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final AtomicInteger releases = new AtomicInteger();
    private final LuaTaskHost.Requests requests = (key, reply) -> {
        replies.add(reply);
        return releases::incrementAndGet;
    };

    private Object[] success() throws InterruptedException {
        TaskScope.Result<Object[]> result = results.poll(5, TimeUnit.SECONDS);
        assertNotNull(result);
        assertEquals(String.valueOf(result.error), TaskScope.Status.SUCCESS, result.status);
        return result.value;
    }

    @Test public void suspendedClosuresShareTablesAndUserdataOnlyInsideTheirPage() throws Exception {
        Object token = new Object();
        AtomicInteger setups = new AtomicInteger();
        try (LuaPage page = new LuaPage(2, 1, errors::add, g -> {
            setups.incrementAndGet();
            assertSame(g, org.luajvm.core.Globals.currentExecution());
            g.set("token", LuaValue.userdataOf(token));
            g.set("same", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    return LuaValue.valueOf(args.arg1().touserdata() == token);
                }
            });
        }, requests); LuaTaskHost worker = new LuaTaskHost(1, 0, errors::add)) {
            page.launch("start.lua", """
                local data = { count = 1, saved = token }
                function update(amount)
                  data.count = data.count + amount
                  return data.count, same(data.saved)
                end
                local delta = await("pending")
                return update(delta)
                """, 0, results::add);
            LuaTaskHost.Reply reply = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(reply);
            page.call("update", new Object[]{3}, 0, results::add);
            assertArrayEquals(new Object[]{4L, true}, success());
            worker.launch("worker.lua", "return update, token", 0, requests, results::add);
            assertArrayEquals(new Object[]{null, null}, success());
            reply.success(10);
            assertArrayEquals(new Object[]{14L, true}, success());
            page.call("update", new Object[]{-2}, 0, results::add);
            assertArrayEquals(new Object[]{12L, true}, success());
            assertEquals(1, setups.get());
            assertEquals(1, releases.get());
            assertTrue(errors.isEmpty());
        }
    }

    @Test public void cancelOneSuspensionAndClosePageAfterOtherRequestIsReleased() throws Exception {
        CountDownLatch closed = new CountDownLatch(1);
        AtomicInteger releaseCountAtShutdown = new AtomicInteger();
        try (LuaPage page = new LuaPage(2, 1, errors::add, g -> {}, requests,
                () -> releaseCountAtShutdown.set(releases.get()))) {
            TaskScope.Handle first = page.launch("one", "n = 6; await('one'); n = 8", 0, results::add);
            page.launch("two", "return await('two')", 0, results::add);
            LuaTaskHost.Reply late = replies.poll(5, TimeUnit.SECONDS);
            LuaTaskHost.Reply other = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(late);
            assertNotNull(other);
            assertTrue(first.cancel());
            assertEquals(TaskScope.Status.CANCELLED, results.poll(5, TimeUnit.SECONDS).status);
            late.success();
            page.launch("three", "return n", 0, results::add);
            assertArrayEquals(new Object[]{6L}, success());
            page.close(closed::countDown);
            assertTrue(closed.await(5, TimeUnit.SECONDS));
            other.success();
            assertEquals(2, releaseCountAtShutdown.get());
            assertTrue(results.isEmpty());
            assertTrue(errors.isEmpty());
            assertThrows(RejectedExecutionException.class, () -> page.call("f", new Object[0], 0, results::add));
        }
    }

    @Test public void javaEventRunsClosureAsPageTaskAndDetachesOnClose() throws Exception {
        javaEvent("function() clicks = clicks + 1 await('fetch') return {} end");
    }

    @Test public void javaVoidEventStartsAsyncBodyInsteadOfDiscardingColdTask() throws Exception {
        javaEvent("__nl_async(function() clicks = clicks + 1 await('fetch') return {} end)");
    }

    @Test public void samePageAsyncProxyPostsVoidAndRejectsSynchronousResults() {
        var g = LuaTaskHost.newState();
        var events = new LinkedBlockingQueue<String>();
        try (var context = new PageJavaContext(getClass().getClassLoader(), (fn, method, args) -> events.add(method))) {
            g.runGuarded(() -> {
                context.install(g);
                var factory = org.luajvm.vm.LuaCall.callLua(g.get("__nl_async"),
                        LuaTaskHost.load(g, "event.lua", "return 42")).arg1();
                Runnable listener = (Runnable) context.createProxy(new Class<?>[]{Runnable.class}, factory);
                var op = (java.util.function.IntUnaryOperator) context.createProxy(
                        new Class<?>[]{java.util.function.IntUnaryOperator.class}, factory);
                listener.run();
                assertEquals("run", events.poll());
                assertThrows(IllegalArgumentException.class, () -> op.applyAsInt(1));
                assertTrue(events.isEmpty());
            });
        } finally {
            g.close();
        }
    }

    private void javaEvent(String expression) throws Exception {
        AtomicReference<LuaPage> owner = new AtomicReference<>();
        AtomicReference<Runnable> listener = new AtomicReference<>();
        CountDownLatch closed = new CountDownLatch(1);
        PageJavaContext context = new PageJavaContext(getClass().getClassLoader(),
                (handler, method, args) -> owner.get().post(handler, method, args));
        LuaPage page = new LuaPage(2, 1, errors::add, g -> {
            context.install(g);
            g.set("listen", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    listener.set((Runnable) context.createProxy(new Class<?>[]{Runnable.class}, args.arg1()));
                    return LuaValue.NONE;
                }
            });
        }, requests, context::close);
        owner.set(page);
        try {
            page.launch("main", """
                local clicks = 0
                listen(%s)
                function count() return clicks end
                """.formatted(expression), 0, results::add);
            success();
            listener.get().run();
            LuaTaskHost.Reply reply = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(reply);
            reply.success();
            page.call("count", new Object[0], 0, results::add);
            assertArrayEquals(new Object[]{1L}, success());
        } finally {
            page.close(closed::countDown);
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        listener.get().run();
        assertTrue(errors.isEmpty());
        assertEquals(1, releases.get());
    }

    @Test public void failedSetupIsReleasedOnceAndNeverRetried() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger disposed = new AtomicInteger();
        CountDownLatch closed = new CountDownLatch(1);
        LuaPage page = new LuaPage(1, 1, errors::add, g -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("setup failed");
        }, requests, disposed::incrementAndGet);
        try {
            for (int i = 0; i < 2; i++) {
                page.launch("never", "return 1", 0, results::add);
                assertEquals(TaskScope.Status.FAILURE, results.poll(5, TimeUnit.SECONDS).status);
            }
            assertEquals(1, disposed.get());
        } finally {
            page.close(closed::countDown);
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        assertEquals(1, attempts.get());
        assertEquals(1, disposed.get());
    }
}
