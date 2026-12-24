package com.nekolaska.host;

import com.nekolaska.modules.ModuleBundle;
import org.junit.Test;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;

public class OwnerRequestsTest {
    @Test public void plainTaskApiDoesNotExposeNativeFactories() {
        var g = LuaTaskHost.newState();
        try {
            g.runGuarded(() -> {
                assertTrue(g.get("Task").get("gather").isnil());
                assertTrue(g.get("page").get("external").isnil());
            });
        } finally { g.close(); }
    }

    private final Thread owner = Thread.currentThread();

    @Test public void ownerHttpCallbackCanSaveAndReadBinaryData() throws Exception {
        LuaTaskHost.Operations service = (key, args, reply) -> {
            switch (key) {
                case "http.request" -> {
                    var spec = (com.nekolaska.http.HttpOptions)args[0];
                    assertEquals("submit", spec.endpoint());
                    assertEquals("POST", spec.method());
                    reply.success("ok", null, 201, 1);
                }
                case "appfile.writeBytes" -> {
                    assertArrayEquals(new byte[]{0, -1}, (byte[])args[1]);
                    reply.success(true);
                }
                case "appfile.readBytes" -> reply.success(new byte[]{0, -1});
                default -> fail(key);
            }
            return null;
        };
        try (var page = page("""
                Task.launch(http.request({endpoint="submit",method="POST"}), function(body,err,status)
                    local bytes=string.char(0,255)
                    Task.launch(appfile.writeBytes("a",bytes), function(ok)
                        Task.launch(appfile.readBytes("a"), function(data)
                            record(body,err,status,ok,data==bytes)
                        end)
                    end)
                end)
                """, service)) {
            page.startModule("main");
            page.resume();
            for (int i=0; i<3; i++) next(posted).run();
            assertArrayEquals(new Object[]{"ok",null,201L,true,true}, next(events));
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void runningComputationCanBeCancelledWithoutBlockingNewWork() throws Exception {
        try (var page = page("""
                local job = Task.background(function() while true do end end, function() record("late") end)
                function onPause()
                    record(Task.cancel(job), Task.isActive(job))
                    Task.background(function() return 42 end, function(n) record(n) end)
                end
                """, this::register)) {
            page.startModule("main");
            page.resume();
            Thread.sleep(80);
            page.pause();
            assertArrayEquals(new Object[]{true,false}, next(events));
            page.resume();
            next(posted).run();
            assertArrayEquals(new Object[]{42L}, next(events));
        }
    }

    @Test public void backgroundSnapshotsClosuresAndTablesAndPostsToOwner() throws Exception {
        try (var page = page("""
                local pixels = {{4, 5}}
                pixels.self = pixels
                local alias = pixels[1]
                local count = 0
                local function add(n) count = count + n end
                Task.background(function()
                    assert(pixels.self == pixels and alias == pixels[1])
                    add(alias[1])
                    alias[1] = 80
                    return count, nil, math.abs(-alias[2]), pixels, alias
                end, function(a,b,c,t,row)
                    assert(t.self == t and t[1] == row and row[1] == 80)
                    record(a,b,c,pixels[1][1],count)
                end)
                pixels[1][1] = 12
                """, this::register)) {
            page.startModule("main");
            next(posted).run();
            assertArrayEquals(new Object[]{4L,null,5L,12L,0L}, next(events));
        }
    }

    @Test public void backgroundFailureIsRecoverableAndLegacyTableReturnsOneResult() throws Exception {
        try (var page = page("""
                Task.background(function() error("rejected") end, function(value, err)
                    record(value, type(err))
                    xTask {task=function() return 3,4 end, callback=function(...) record(...) end}
                end)
                """, this::register)) {
            page.startModule("main");
            next(posted).run();
            assertArrayEquals(new Object[]{null,"string"}, next(events));
            next(posted).run();
            assertArrayEquals(new Object[]{3L}, next(events));
        }
    }

    @Test public void cancelledAndDestroyedPagesSuppressBackgroundCallbacks() throws Exception {
        var page = page("""
                local h = xTask(function() while true do end end, function() record("late") end)
                record(h.cancel(), h.isGc())
                Task.background(function() return 1 end, function() record("late") end)
                """, this::register);
        Runnable delivery;
        try (page) {
            page.startModule("main");
            assertArrayEquals(new Object[]{true, true}, next(events));
            delivery = next(posted);
        }
        delivery.run();
        assertTrue(events.isEmpty());
    }

    @Test public void backgroundRejectsNativeStateBeforeScheduling() throws Exception {
        try (var page = page("""
                local native = record
                Task.background(function() return native() end, function() record("late") end)
                """, this::register)) {
            try {
                page.startModule("main");
                fail("foreign callback captured");
            } catch (org.luajvm.core.LuaError expected) {
                assertTrue(expected.getMessage(), expected.getMessage().contains("不能捕获"));
            }
            assertTrue(posted.isEmpty());
        }
    }
    private final BlockingQueue<Runnable> posted = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final BlockingQueue<Object[]> events = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> releases = new LinkedBlockingQueue<>();
    private final BlockingQueue<LuaTaskHost.Reply> replies = new LinkedBlockingQueue<>();

    private <T> T next(BlockingQueue<T> queue) throws InterruptedException {
        T item = queue.poll(5, TimeUnit.SECONDS);
        assertNotNull("Timed out, errors = " + errors, item);
        return item;
    }

    private OwnerLuaPage page(String source, LuaTaskHost.Requests requests) throws IOException {
        var modules = new ModuleBundle(path -> new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                "main.lua");
        var page = new OwnerLuaPage(g -> {
            modules.install(g);
            g.set("record", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    assertSame(owner, Thread.currentThread());
                    assertSame(g, Globals.currentExecution());
                    Object[] values = new Object[args.narg()];
                    for (int i = 0; i < values.length; i++) values[i] = LuaTaskHost.toHost(args.arg(i + 1));
                    events.add(values);
                    return LuaValue.NONE;
                }
            });
        }, () -> {});
        page.enableRequests(requests, posted::add, errors::add);
        return page;
    }

    private Runnable register(String key, LuaTaskHost.Reply reply) {
        replies.add(reply);
        return () -> releases.add(key);
    }

    @Test public void destroySeesInactiveHandlesCannotRelaunchAndInvalidatesQueuedDelivery() throws Exception {
        try (var page = page("""
                local h = Task.launch(Task.request('old'), record)
                function onDestroy()
                    record(Task.isActive(h), Task.cancel(h))
                    __nl_try(function() Task.launch(Task.request('new'), record) end,
                             function() record('closed') end)
                end
                """, this::register)) {
            page.startModule("main");
            page.resume();
            page.pause();
            next(replies).success("stale");
            var queued = next(posted);
            page.close();
            queued.run();
            assertArrayEquals(new Object[]{false, false}, events.remove());
            assertArrayEquals(new Object[]{"closed"}, events.remove());
            assertEquals("old", next(releases));
            assertTrue(events.isEmpty());
            assertTrue(replies.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void topLevelRequestResumesItsCallbackWithCapturedPageState() throws Exception {
        try (var page = page("""
                local label = 'loading'
                Task.launch(Task.request('initial'), function(value) record(label, value) end)
                label = 'ready'
                """, this::register)) {
            page.startModule("main");
            next(replies).success(42);
            next(posted).run();
            assertArrayEquals(new Object[]{"ready", 42L}, events.remove());
            assertEquals("initial", next(releases));
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void onlyAcceptedLaunchConsumesColdRequest() throws Exception {
        try (var page = page("""
                return function()
                    local request = Task.request('once')
                    local async = __nl_async(function() end)
                    __nl_try(function() Task.launch(async(), record) end,
                             function() record('task rejected') end)
                    __nl_try(function() Task.launch(request, async) end,
                             function() record('handler rejected') end)
                    Task.launch(request, record)
                    __nl_try(function() Task.launch(request, record) end,
                             function() record('already used') end)
                end
                """, this::register)) {
            page.startModule("main");
            assertArrayEquals(new Object[]{"task rejected"}, events.remove());
            assertArrayEquals(new Object[]{"handler rejected"}, events.remove());
            assertArrayEquals(new Object[]{"already used"}, events.remove());
            next(replies).success("ok");
            next(posted).run();
            assertArrayEquals(new Object[]{"ok"}, events.remove());
            assertEquals("once", next(releases));
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void immediateSuccessPostsOnceAndCanLaunchAnotherRequestFromCallback() throws Exception {
        LuaTaskHost.Operations requests = (key, args, reply) -> {
            assertNotSame(owner, Thread.currentThread());
            if (key.equals("first")) {
                assertArrayEquals(new Object[]{"input", 7L, false}, args);
                reply.success("output", null, false, 9, null);
                reply.failure(new IOException("duplicate"));
            } else reply.success();
            return () -> releases.add(key);
        };
        try (var page = page("""
                return function()
                    local h
                    h = Task.launch(Task.request('first', 'input', 7, false), function(...)
                        record(Task.isActive(h), Task.cancel(h), ...)
                        reenter(function()
                            Task.launch(Task.request('second'), function(...) record('done', ...) end)
                        end)
                    end)
                    record('started', Task.isActive(h))
                end
                """, requests)) {
            page.startModule("main");
            page.enter(() -> {
                Globals.currentExecution().set("reenter", new LuaFunction() {
                    @Override public Varargs call(Varargs args) {
                        return (Varargs) page.enter(() -> LuaCall.callLua(args.arg1()));
                    }
                });
                return null;
            });
            assertArrayEquals(new Object[]{"started", true}, events.remove());
            assertTrue(events.isEmpty());
            next(posted).run();
            assertArrayEquals(new Object[]{false, false, "output", null, false, 9L, null}, events.remove());
            next(posted).run();
            assertArrayEquals(new Object[]{"done"}, events.remove());
            assertEquals(Set.of("first", "second"), Set.of(next(releases), next(releases)));
            assertTrue(posted.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void backgroundReplyReturnsToOwnerAndQueuedDeliveryIsStillCancellable() throws Exception {
        try (var page = page("""
                local h
                function cancel()
                    record(Task.isActive(h), Task.cancel(h), Task.cancel(h), Task.isActive(h))
                end
                return function()
                    Task.launch(Task.request('one'), function(value)
                        record(value)
                        h = Task.launch(Task.request('two'), record)
                    end)
                end
                """, this::register)) {
            page.startModule("main");
            var first = next(replies);
            var work = new FutureTask<Void>(() -> { first.success("received"); return null; });
            new Thread(work).start();
            work.get(5, TimeUnit.SECONDS);
            assertTrue(events.isEmpty());
            next(posted).run();
            assertArrayEquals(new Object[]{"received"}, events.remove());
            assertEquals("one", next(releases));
            var second = next(replies);
            second.success("queued");
            var delivery = (OwnerRequests.Delivery) next(posted);
            assertTrue(delivery.hasReply());
            page.enter(() -> LuaCall.callLua(Globals.currentExecution().get("cancel")));
            assertArrayEquals(new Object[]{true, true, false, false}, events.remove());
            assertFalse(delivery.hasReply());
            delivery.run();
            second.success("late");
            assertEquals("two", next(releases));
            assertTrue(events.isEmpty());
            assertTrue(posted.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }

    @Test public void cancellationDuringProviderCleanupCannotReattachSettledData() throws Exception {
        var enteredCleanup = new CountDownLatch(1);
        var finish = new CountDownLatch(1);
        try (var page = page("""
                local h = Task.launch(Task.request('response'), record)
                function cancel() record(Task.cancel(h), Task.isActive(h)) end
                """, (key, reply) -> {
                    reply.success("pending payload");
                    return () -> {
                        enteredCleanup.countDown();
                        try {
                            if (!finish.await(5, TimeUnit.SECONDS)) errors.add(new IOException("cleanup timeout"));
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            errors.add(e);
                        }
                    };
                })) {
            page.startModule("main");
            assertTrue(enteredCleanup.await(5, TimeUnit.SECONDS));
            page.enter(() -> LuaCall.callLua(Globals.currentExecution().get("cancel")));
            assertArrayEquals(new Object[]{true, false}, next(events));
            finish.countDown();
            var delivery = (OwnerRequests.Delivery) next(posted);
            assertFalse(delivery.hasReply());
            delivery.run();
            assertTrue(events.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        } finally { finish.countDown(); }
    }

    @Test public void closeDropsQueuedResultAndReleasesRegistrationReturningAfterClose() throws Exception {
        var finish = new CountDownLatch(1);
        var pending = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        try (var page = page("""
                return function()
                    Task.launch(Task.request('queued'), record)
                    Task.launch(Task.request('pending'), record)
                end
                """, (key, reply) -> {
                    if (key.equals("pending")) {
                        pending.add(reply);
                        if (!finish.await(5, TimeUnit.SECONDS)) throw new IOException("registration blocked");
                    } else reply.success("queued");
                    return () -> releases.add(key);
                })) {
            page.startModule("main");
            var delivery = (OwnerRequests.Delivery) next(posted);
            assertTrue(delivery.hasReply());
            var late = next(pending);
            assertTrue(late.isActive());
            page.close();
            assertFalse(delivery.hasReply());
            assertFalse(late.isActive()); // Provider hasn't returned its release action yet.
            finish.countDown();
            delivery.run();
            late.failure(new IOException("late"));
            assertEquals(Set.of("queued", "pending"), Set.of(next(releases), next(releases)));
            assertTrue(events.isEmpty());
            assertTrue(posted.isEmpty());
            assertTrue(errors.toString(), errors.isEmpty());
        } finally { finish.countDown(); }
    }

    @Test public void requestFailureIsDataAndCallbackFailureDoesNotPoisonPage() throws Exception {
        try (var page = page("""
                function retry() Task.launch(Task.request('retry'), record) end
                return function()
                    Task.launch(Task.request('fail'), function(...)
                        record(...)
                        error('callback failed')
                    end)
                end
                """, this::register)) {
            page.startModule("main");
            next(replies).failure(new IOException("offline"));
            next(posted).run();
            var failure = events.remove();
            assertEquals(2, failure.length);
            assertNull(failure[0]);
            assertTrue(((String) failure[1]).contains("offline"));
            String trace = next(errors).getMessage();
            assertTrue(trace, trace.startsWith("main.lua:5: callback failed"));
            assertTrue(trace, trace.endsWith("launched at main.lua:3"));
            assertEquals("fail", next(releases));
            page.enter(() -> LuaCall.callLua(Globals.currentExecution().get("retry")));
            next(replies).success(42);
            next(posted).run();
            assertArrayEquals(new Object[]{42L}, events.remove());
            assertEquals("retry", next(releases));
            assertTrue(errors.toString(), errors.isEmpty());
        }
    }
}
