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

    @Test public void cancellationIsVisibleInsideModuleInitialization() throws Exception {
        var entered = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var escaped = new AtomicInteger();
        try (var page = new LuaPage(1, 0, errors::add, g -> g.set("require", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                entered.countDown();
                try {
                    if (!resume.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("missing cancellation");
                } catch (InterruptedException e) { throw new IllegalStateException(e); }
                g.running.checkCancellation();
                escaped.incrementAndGet();
                return LuaValue.NIL;
            }
        }), requests)) {
            var handle = page.startModule("main", 0, results::add);
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertTrue(handle.cancel());
            } finally { resume.countDown(); }
            assertEquals(TaskScope.Status.CANCELLED, results.poll(5, TimeUnit.SECONDS).status);
            assertEquals(0, escaped.get());
            page.launch("again.lua", "return 7", 0, results::add);
            assertArrayEquals(new Object[]{7L}, success());
        }
    }

    @Test public void closingDuringRegistrationStopsLaterBatchMembersAndReleasesTheFirst() throws Exception {
        var owner = new AtomicReference<LuaPage>();
        var closed = new CountDownLatch(1);
        var calls = new LinkedBlockingQueue<String>();
        try (var page = new LuaPage(1, 0, errors::add, g -> {}, (key, reply) -> {
            calls.add(key);
            replies.add(reply);
            owner.get().close(closed::countDown);
            assertFalse(reply.isActive()); // The group is still registering its first member.
            return releases::incrementAndGet;
        })) {
            owner.set(page);
            page.launch("batch.lua", """
                    return __nl_await(Task.all(Task.request("first"), Task.request("second")))
                    """, 0, results::add);
            assertTrue(closed.await(5, TimeUnit.SECONDS));
            assertArrayEquals(new String[]{"first"}, calls.toArray(new String[0]));
            assertEquals(1, releases.get());
            replies.remove().success("late");
            assertTrue(results.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void suspendedPageYieldsToEventAndResumesOnItsOwnCoroutine() throws Exception {
        var threads = new LinkedBlockingQueue<Thread>();
        try (LuaPage page = new LuaPage(2, 1, errors::add, g ->
                g.set("capture", new LuaFunction() {
                    @Override public Varargs call(Varargs args) {
                        threads.add(Thread.currentThread());
                        return LuaValue.NIL;
                    }
                }), requests)) {
            page.launch("threads.lua", """
                function click() capture() return 2 end
                capture()
                await("pause")
                capture()
                return 3
                """, 0, results::add);
            var pending = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(pending);
            var initial = threads.remove();
            assertNotSame(Thread.currentThread(), initial);
            page.call("click", new Object[0], 0, results::add);
            assertArrayEquals(new Object[]{2L}, success());
            assertNotSame(initial, threads.remove());
            pending.success(1);
            assertArrayEquals(new Object[]{3L}, success());
            assertSame(initial, threads.remove());
            assertEquals(1, releases.get());
            assertTrue(errors.isEmpty());
        }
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

    @Test public void releasedQueuedEventsDoNotRunOrReportFailures() throws Exception {
        var events = new LinkedBlockingQueue<PageJavaContext.Event>();
        var context = new PageJavaContext(getClass().getClassLoader(), events::add);
        try (var page = new LuaPage(1, 3, errors::add, g -> {
            context.install(g);
            org.luajvm.bind.TrustedJava.install(g);
            g.set("fire", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    ((Runnable) args.arg1().touserdata()).run();
                    return LuaValue.NONE;
                }
            });
        }, requests, context::close)) {
            page.launch("main", """
                local clicks = 0
                local callback = __nl_async(function() clicks=clicks+1 end)
                local listener = java.proxy('java.lang.Runnable',callback)
                fire(listener)
                java.releaseProxy(listener)
                function count() return clicks end
                """, 0, results::add);
            success();
            page.post(events.remove());
            page.call("count", new Object[0], 0, results::add);
            assertEquals(0L, success()[0]);
            assertTrue(errors.toString(), errors.isEmpty());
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
        try (var context = new PageJavaContext(getClass().getClassLoader(), event -> events.add(event.method()))) {
            g.runGuarded(() -> {
                context.install(g);
                var factory = org.luajvm.vm.LuaCall.callLua(g.get("__nl_async"),
                        LuaTaskHost.load(g, "event.lua", "return 42")).arg1();
                Runnable listener = (Runnable) context.createProxy(new Class<?>[]{Runnable.class}, factory);
                assertThrows(IllegalArgumentException.class, () -> context.createProxy(
                        new Class<?>[]{java.util.function.IntUnaryOperator.class}, factory));
                listener.run();
                assertEquals("run", events.poll());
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
                event -> owner.get().post(event));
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

    @Test public void changesSurviveFullScopeAndKeepOnlyTheNewestValue() throws Exception {
        var owner = new AtomicReference<LuaPage>();
        var callback = new AtomicReference<java.util.function.Consumer<String>>();
        var seen = new LinkedBlockingQueue<String>();
        var context = new PageJavaContext(getClass().getClassLoader(), event -> owner.get().post(event));
        try (var page = new LuaPage(1, 0, errors::add, g -> {
            context.install(g);
            g.set("bind", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    callback.set(context.bindLatest("name", args.arg1()));
                    return LuaValue.NONE;
                }
            });
            g.set("emit", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    seen.add(args.arg1().toJavaString());
                    return LuaValue.NONE;
                }
            });
        }, requests, context::close)) {
            owner.set(page);
            page.launch("test", "bind(function(v) emit(v) end); await('hold')", 0, results::add);
            var hold = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(hold);
            for (int i = 0; i < 1000; i++) callback.get().accept("v" + i);
            hold.success();
            success();
            assertEquals("v999", seen.poll(5, TimeUnit.SECONDS));
            assertTrue(seen.isEmpty());
            assertTrue(errors.isEmpty());
        }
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

    @Test public void brokenCleanupCannotMaskSetupFailureOrLeavePageBoundForNextClose() throws Exception {
        var cleanup = new StackOverflowError("cleanup");
        var setup = new IllegalStateException("setup");
        var closed = new CountDownLatch(1);
        var page = new LuaPage(1, 1, errors::add, g -> { throw setup; }, requests,
                () -> { throw cleanup; });
        try {
            page.launch("setup", "return 1", 0, results::add);
            var result = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            assertSame(setup, result.error);
        } finally {
            page.close(closed::countDown);
        }
        assertTrue(closed.await(5, TimeUnit.SECONDS));
        assertSame(cleanup, errors.poll());
        assertTrue(errors.isEmpty());
    }
}
