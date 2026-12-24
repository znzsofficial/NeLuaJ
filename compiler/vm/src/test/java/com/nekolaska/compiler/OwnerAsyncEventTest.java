package com.nekolaska.compiler;

import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.host.OwnerLuaPage;
import com.nekolaska.modules.LuaRuntime;
import com.nekolaska.modules.ModuleBundle;
import org.junit.After;
import org.junit.Test;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaGC;
import org.luajvm.core.Globals;
import org.luajvm.bind.TrustedJava;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import static org.junit.Assert.*;

public class OwnerAsyncEventTest {
    public interface Click { void onClick(View view); }
    public interface LongClick { boolean onLongClick(View view); }

    private record Write(View target, String text, Thread thread) {}
    public final class View {
        private Click click;
        private Click captured;
        public boolean triggerOnSet;
        private LongClick longClick;
        public void setOnClickListener(Click listener) {
            click = listener;
            if (triggerOnSet && listener != null) {
                captured = listener;
                listener.onClick(this);
            }
        }
        public void setOnLongClickListener(LongClick listener) { longClick = listener; }
        public void fire() { click.onClick(this); }
        public String getUnavailable() { throw new IllegalStateException("view unavailable"); }
        public void show(String text) { writes.add(new Write(this, text, Thread.currentThread())); }
    }

    private final View button = new View();
    private final LinkedBlockingQueue<Write> writes = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Runnable> posted = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<LuaTaskHost.Reply> replies = new LinkedBlockingQueue<>();
    private final LinkedBlockingQueue<String> released = new LinkedBlockingQueue<>();

    private OwnerLuaPage start(String source) throws IOException {
        return start(source, (key, reply) -> replies.add(reply));
    }

    private OwnerLuaPage start(String source, BiConsumer<String, LuaTaskHost.Reply> register) throws IOException {
        var result = DirectVmBackend.compile("main.lua", "local button = activity\n" + source);
        assertTrue(result.toString(), result instanceof LuaCompiler.Compiled);
        byte[] chunk = ((LuaCompiler.Compiled) result).bytecode();
        var modules = ModuleBundle.compiled(path -> new ByteArrayInputStream(chunk), "main.lua");
        var runtime = new LuaRuntime(modules, getClass().getClassLoader());
        var page = runtime.newSynchronousPage(errors::add, g -> {
            TrustedJava.install(g);
            g.set("activity", Coercion.toLua(g, button));
        });
        page.enableRequests((key, reply) -> {
            if (key.equals("immediate")) {
                reply.success("ok", false, null);
                reply.failure(new IOException("duplicate"));
            } else register.accept(key, reply);
            return () -> released.add(key);
        }, posted::add, errors::add);
        page.startModule("main");
        page.resume();
        return page;
    }

    private <T> T next(LinkedBlockingQueue<T> queue) throws InterruptedException {
        T value = queue.poll(5, TimeUnit.SECONDS);
        assertNotNull("Timed out, errors = " + errors, value);
        return value;
    }

    private void wrote(View target, String text) {
        assertEquals(errors.toString(), new Write(target, text, Thread.currentThread()), writes.poll());
    }

    @After public void noExtraDeliveries() {
        assertTrue(errors.toString(), errors.isEmpty());
        assertTrue(writes.toString(), writes.isEmpty());
        assertTrue(replies.isEmpty());
        assertTrue(posted.isEmpty());
    }

    @Test(timeout = 20000) public void waitingClicksKeepTheirArgumentsAndAllowSynchronousLongClick() throws Exception {
        try (var page = start("""
                button.onClick = async function(v)
                    v.show('waiting')
                    local text = await Task.request('load')
                    v.show(text)
                end
                button.onLongClick = function(v) v.show('held') return true end
                """)) {
            var other = new View();
            button.click.onClick(button);
            wrote(button, "waiting");
            var first = next(replies);
            page.enter(() -> { LuaGC.fullGC(Globals.currentExecution(), false); return null; });
            assertTrue(button.longClick.onLongClick(button));
            wrote(button, "held");
            button.click.onClick(other);
            wrote(other, "waiting");
            next(replies).success("second");
            next(posted).run();
            wrote(other, "second");
            first.success("first");
            next(posted).run();
            wrote(button, "first");
        }
    }

    @Test public void backWhileWaitingLeavesRequestLiveAndLateReplyCannotReachReplacement() throws Exception {
        LuaTaskHost.Reply late;
        try (var page = start("""
                function onBackPressed() button.show('back') return true end
                button.onClick = async function(v)
                    local text = await Task.request('load')
                    v.show(text)
                end
                """)) {
            button.fire();
            late = next(replies);
            assertTrue(page.backPressed());
            wrote(button, "back");
            assertTrue(late.isActive());
        }
        assertEquals("load", next(released));
        try (var replacement = start("function onBackPressed() button.show('new') return false end")) {
            assertFalse(late.isActive());
            late.success("stale");
            assertFalse(replacement.backPressed());
            wrote(button, "new");
        }
    }

    @Test public void immediateReplyResumesNestedColdTaskOnceWithOpenResults() throws Exception {
        try (var page = start("""
                local async function load()
                    return await Task.request('immediate')
                end
                local function check(...)
                    local a,b,c = ...
                    assert(select('#', ...) == 3 and b == false and c == nil)
                    return a
                end
                button.onClick = async function(v)
                    local task = load()
                    local text = check(await task)
                    v.show(text)
                end
                """)) {
            button.click.onClick(button);
            var delivery = next(posted);
            assertTrue(writes.isEmpty());
            delivery.run();
            wrote(button, "ok");
            assertEquals("immediate", next(released));
        }
    }

    @Test public void failedAwaitRunsCatchFinallyAndDeferOnOwner() throws Exception {
        try (var page = start("""
                button.onClick = async function(v)
                    defer do v.show('defer') end
                    try
                        await Task.request('network')
                        v.show('unexpected')
                    catch(e)
                        v.show('caught')
                    finally
                        v.show('finally')
                    end
                end
                """)) {
            button.click.onClick(button);
            next(replies).failure(new IOException("offline"));
            assertTrue(writes.isEmpty());
            next(posted).run();
            wrote(button, "caught");
            wrote(button, "finally");
            wrote(button, "defer");
        }
    }

    @Test public void closeInvalidatesQueuedAndPendingEventsAndDetachesProxy() throws Exception {
        Runnable delivery;
        LuaTaskHost.Reply late;
        Click saved;
        try (var page = start("""
                button.onClick = async function(v)
                    v.show('started')
                    await Task.request('pending')
                    v.show('finished')
                end
                """)) {
            saved = button.click;
            saved.onClick(button);
            var first = next(replies);
            saved.onClick(button);
            late = next(replies);
            wrote(button, "started");
            wrote(button, "started");
            first.success();
            delivery = next(posted);
        }
        assertFalse(late.isActive());
        delivery.run();
        late.success();
        saved.onClick(button);
        assertEquals(List.of("pending", "pending"), List.of(next(released), next(released)));
    }

    @Test public void closingSuspendedEventRunsCleanupWithoutCatchBeforeDestroy() throws Exception {
        try (var page = start("""
                function onDestroy() button.show('destroy') end
                button.onClick = async function(v)
                    defer do v.show('defer') end
                    try
                        await Task.request('slow')
                    catch(e)
                        v.show('caught')
                    finally
                        v.show('finally')
                    end
                end
                """)) {
            button.fire();
            next(replies);
        }
        wrote(button, "finally");
        wrote(button, "defer");
        wrote(button, "destroy");
        assertEquals("slow", next(released));
    }

    @Test public void clickTriggeredFromLuaStartsAfterCurrentJavaCall() throws Exception {
        try (var page = start("""
                local nested = false
                button.onClick = async v => do
                    if nested then v.show('next') return end
                    nested = true
                    v.fire()
                    v.show('outer')
                end
                """)) {
            button.fire();
            wrote(button, "outer");
            next(posted).run();
            wrote(button, "next");
        }
    }

    @Test public void timeoutInNestedTaskCanRetryInCatchAndPreserveReturns() throws Exception {
        try (var page = start("""
                local async function fetch()
                    defer do button.show('inner') end
                    return await Task.timeout(200, Task.request('timeout'))
                end
                local async function load()
                    try
                        return await fetch()
                    catch(e)
                        button.show(e.kind)
                        return await Task.request('retry')
                    finally
                        button.show('finally')
                    end
                end
                button.onClick = async function(v)
                    local a,b = await load()
                    if not b then v.show(a) end
                end
                """)) {
            button.fire();
            var late = next(replies);
            next(posted).run();
            wrote(button, "inner");
            wrote(button, "Timeout");
            assertFalse(late.isActive());
            next(replies).success("done", false);
            next(posted).run();
            wrote(button, "finally");
            wrote(button, "done");
        }
    }

    @Test public void uncaughtRequestReportsAwaitLineThenAcceptsAnotherClick() throws Exception {
        try (var page = start("""
                button.onClick = async function(v)
                    local value = await Task.request('fetch')
                    v.show(value)
                end
                """)) {
            button.fire();
            next(replies).failure(new IOException("offline"));
            next(posted).run();
            String message = next(errors).getMessage();
            assertTrue(message, message.contains("main.lua:3: offline"));
            button.fire();
            next(replies).success("ok");
            next(posted).run();
            wrote(button, "ok");
        }
    }

    @Test public void requestGroupAndOrdinaryColdTasksKeepTheirSemantics() throws Exception {
        try (var page = start("""
                local async function lazy()
                    button.show('started')
                    return await Task.all(Task.request('left'), Task.request('right'))
                end
                local task = lazy()
                button.onLongClick = function(v) return false end
                button.onClick = async function(v)
                    local a,b = await task
                    v.show(a .. b)
                    try
                        await task
                    catch(e)
                        v.show('consumed')
                    end
                end
                """)) {
            assertTrue(writes.isEmpty());
            button.fire();
            wrote(button, "started");
            var left = next(replies);
            next(replies).success("B", "unused");
            left.success("A");
            next(posted).run();
            wrote(button, "AB");
            wrote(button, "consumed");
        }
    }

    @Test public void gatherKeepsCompletedResultsAndSuspendedChildrenAcrossGc() throws Exception {
        var right = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        try (var page = start("""
                local async function load(key, shared)
                    button.show(key)
                    local text = await Task.request(key)
                    return {text = text}, shared, false, nil
                end
                local async function empty() end
                button.onClick = async function(v)
                    local shared = {}
                    local group = Task.gather(load('left', shared), empty(), load('right', shared))
                    v.show('cold')
                    local a,b,c = await group
                    assert(a.n == 4 and a[1].text == 'A' and a[2] == shared)
                    assert(a[3] == false and a[4] == nil)
                    assert(b.n == 0 and b[1] == nil)
                    assert(c.n == 4 and c[1].text == 'B' and c[2] == shared)
                    assert(c[3] == false and c[4] == nil)
                    v.show('joined')
                end
                """, (key, reply) -> (key.equals("right") ? right : replies).add(reply))) {
            button.fire();
            wrote(button, "cold");
            wrote(button, "left");
            wrote(button, "right");
            var left = next(replies);
            next(right).success("B");
            next(posted).run();
            assertTrue(writes.isEmpty());
            page.enter(() -> { LuaGC.fullGC(Globals.currentExecution(), false); return null; });
            left.success("A");
            next(posted).run();
            wrote(button, "joined");
            assertTrue(right.isEmpty());
        }
    }

    @Test public void nestedGatherDeliversImmediateReplyOnceAndPreservesOpenReturns() throws Exception {
        try (var page = start("""
                local async function fetch() return await Task.request('immediate') end
                local async function single() return nil end
                local async function nested() return await Task.gather(fetch(), single()) end
                button.onClick = async function(v)
                    local outer = await Task.gather(nested())
                    assert(outer.n == 2)
                    local a,b = outer[1],outer[2]
                    assert(a.n == 3 and a[2] == false and a[3] == nil)
                    assert(b.n == 1 and b[1] == nil)
                    v.show(a[1])
                end
                """)) {
            button.fire();
            var delivery = next(posted);
            assertTrue(writes.isEmpty());
            delivery.run();
            wrote(button, "ok");
            assertEquals("immediate", next(released));
        }
    }

    @Test public void gatherFailureCancelsWaitingSiblingBeforeParentCatch() throws Exception {
        var failing = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        try (var page = start("""
                local async function slow()
                    defer do button.show('defer') end
                    try
                        await Task.request('slow')
                        button.show('stale')
                    catch(e)
                        button.show('cancel caught')
                    finally
                        button.show('finally')
                    end
                end
                local async function fail() return await Task.request('fail') end
                button.onClick = async function(v)
                    try
                        await Task.gather(slow(), fail())
                        v.show('unexpected')
                    catch(e)
                        v.show('caught')
                    finally
                        v.show('parent')
                    end
                end
                """, (key, reply) -> (key.equals("fail") ? failing : replies).add(reply))) {
            button.fire();
            var late = next(replies);
            next(failing).failure(new IOException("offline"));
            assertTrue(writes.isEmpty());
            next(posted).run();
            wrote(button, "finally");
            wrote(button, "defer");
            wrote(button, "caught");
            wrote(button, "parent");
            assertFalse(late.isActive());
            late.success("stale");
            assertEquals(Set.of("slow", "fail"), Set.of(next(released), next(released)));
            assertTrue(failing.isEmpty());
        }
    }

    @Test public void closeUnwindsNestedGatherInsideOutAndDropsQueuedAndLateReplies() throws Exception {
        Runnable queued;
        LuaTaskHost.Reply late;
        try (var page = start("""
                function onDestroy() button.show('destroy') end
                local async function leaf(key)
                    defer do button.show('leaf') end
                    await Task.request(key)
                    button.show('stale')
                end
                local async function branch()
                    defer do button.show('branch') end
                    await Task.gather(leaf('one'), leaf('two'))
                end
                button.onClick = async function(v)
                    defer do v.show('parent') end
                    try
                        await Task.gather(branch())
                        v.show('unexpected')
                    catch(e)
                        v.show('caught')
                    end
                end
                """)) {
            button.fire();
            var first = next(replies);
            late = next(replies);
            first.success();
            queued = next(posted);
            assertTrue(writes.isEmpty());
        }
        wrote(button, "leaf");
        wrote(button, "leaf");
        wrote(button, "branch");
        wrote(button, "parent");
        wrote(button, "destroy");
        assertFalse(late.isActive());
        queued.run();
        late.success();
        assertEquals(Set.of("one", "two"), Set.of(next(released), next(released)));
    }

    @Test public void uncaughtGatherFailuresReleaseParentSlotsAndKeepTheChildLocation() throws Exception {
        try (var page = start("""
                local async function load()
                    return await Task.request('load')
                end
                button.onClick = async function(v)
                    local result = await Task.gather(load())
                    v.show(result[1])
                end
                """)) {
            for (int i = 0; i < 34; i++) {
                button.fire();
                next(replies).failure(new IOException("offline"));
                next(posted).run();
                String message = next(errors).getMessage();
                assertTrue(message, message.contains("main.lua:3: offline"));
            }
            button.fire();
            next(replies).success("again");
            next(posted).run();
            wrote(button, "again");
        }
    }

    @Test public void gatherCapacityIsAtomicAndSynchronousGroupsReuseSlots() throws Exception {
        try (var page = start("""
                local async function leaf(i) return i end
                local async function descend(n)
                    if n == 0 then return 1 end
                    local x = await Task.gather(descend(n-1))
                    return x[1]
                end
                button.onClick = async function(v)
                    try
                        await Task.gather(descend(40))
                        v.show('overcommitted')
                    catch(e)
                        v.show('bounded')
                    end
                    for i=1,500 do
                        local result = await Task.gather(leaf(i))
                        assert(result[1] == i)
                    end
                    v.show('reused')
                end
                """)) {
            button.fire();
            wrote(button, "bounded");
            wrote(button, "reused");
        }
    }

    @Test public void gatherLeafTimeoutKeepsItsKindAndStopsSiblings() throws Exception {
        try (var page = start("""
                local async function timed() return await Task.timeout(50, Task.request('slow')) end
                local async function sibling()
                    defer do button.show('closed') end
                    await Task.delay(30000)
                end
                button.onClick = async function(v)
                    try
                        await Task.gather(timed(), sibling())
                    catch(e)
                        v.show(e.kind)
                    end
                end
                """)) {
            button.fire();
            var late = next(replies);
            next(posted).run();
            wrote(button, "closed");
            wrote(button, "Timeout");
            assertFalse(late.isActive());
        }
    }

    private void runUntilWrite() throws InterruptedException {
        for (int i = 0; i < 8 && writes.isEmpty() && errors.isEmpty(); i++) next(posted).run();
        assertFalse(errors.toString(), writes.isEmpty());
    }

    private void drainInvalidatedPosts() {
        for (int i = 0; i < 8 && !posted.isEmpty(); i++) posted.remove().run();
        assertTrue(posted.isEmpty());
        assertTrue(writes.toString(), writes.isEmpty());
        assertTrue(errors.toString(), errors.isEmpty());
    }

    @Test public void timeoutTransfersGatherOnceAndOnlyAwaitStartsTheClock() throws Exception {
        try (var page = start("""
                local async function leaf()
                    defer do button.show('leaf defer') end
                    try
                        await Task.request('slow')
                        button.show('stale')
                    catch(e)
                        button.show('leaf caught')
                    finally
                        button.show('leaf finally')
                    end
                end
                local async function branch()
                    defer do button.show('branch') end
                    await Task.gather(leaf())
                end
                local original = Task.gather(branch())
                local timed = Task.timeout(100, original)
                button.onClick = async function(v)
                    assert(not pcall(function() return Task.timeout(100, original) end))
                    assert(not pcall(function() return Task.timeout(100, timed) end))
                    try
                        await original
                        v.show('original ran')
                    catch(e)
                        v.show('transferred')
                    end
                    try
                        await timed
                        v.show('unexpected')
                    catch(e)
                        v.show(e.kind)
                    finally
                        v.show('parent')
                    end
                    try
                        await timed
                        v.show('ran again')
                    catch(e)
                        v.show('consumed')
                    end
                end
                """)) {
            assertNull(posted.poll(150, TimeUnit.MILLISECONDS));
            long start = System.nanoTime();
            button.fire();
            wrote(button, "transferred");
            var late = next(replies);
            var timeout = next(posted);
            assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(80));
            assertTrue(writes.isEmpty());
            timeout.run();
            wrote(button, "leaf finally");
            wrote(button, "leaf defer");
            wrote(button, "branch");
            wrote(button, "Timeout");
            wrote(button, "parent");
            wrote(button, "consumed");
            assertFalse(late.isActive());
            late.success("late");
            assertEquals("slow", next(released));
            drainInvalidatedPosts();
        }
    }

    @Test public void launchedGatherPostsSynchronousChildrenAndReusesSlotsAfterErrors() throws Exception {
        try (var page = start("""
                local count = 0
                local async function first(n)
                    button.show('started')
                    if n % 2 == 1 then error('broken child') end
                    return n, false, nil
                end
                local async function empty() end
                button.onClick = function(v)
                    count = count + 1
                    local n = count
                    local group = Task.timeout(30000, Task.gather(first(n), empty()))
                    local h
                    local function done(...)
                        assert(not Task.isActive(h) and not Task.cancel(h))
                        assert(select('#', ...) == 2)
                        local a,b = ...
                        if n % 2 == 1 then
                            assert(a == nil and type(b) == 'string' and string.find(b, 'broken child'))
                            v.show('failed')
                        else
                            assert(a.n == 3 and a[1] == n and a[2] == false and a[3] == nil)
                            assert(b.n == 0)
                            v.show('joined')
                        end
                    end
                    h = Task.launch(group, done)
                    assert(Task.isActive(h))
                    assert(not pcall(function() return Task.launch(group, done) end))
                    v.show('scheduled')
                end
                """)) {
            for (int i = 1; i <= 68; i++) {
                button.fire();
                wrote(button, "scheduled");
                assertTrue(writes.isEmpty());
                next(posted).run();
                wrote(button, "started");
                runUntilWrite();
                wrote(button, i % 2 == 1 ? "failed" : "joined");
                drainInvalidatedPosts();
            }
        }
    }

    @Test public void launchedNestedGatherKeepsOpenResultsAcrossOwnerTurns() throws Exception {
        try (var page = start("""
                local async function fetch() return await Task.request('fetch') end
                local async function nested() return await Task.gather(fetch()) end
                local async function other() return nil, 'reason' end
                button.onClick = function(v)
                    local h
                    h = Task.launch(Task.gather(nested(), other()), function(a,b)
                        assert(not Task.isActive(h))
                        assert(a.n == 1 and a[1].n == 3 and a[1][2] == false and a[1][3] == nil)
                        assert(b.n == 2 and b[1] == nil and b[2] == 'reason')
                        v.show(a[1][1])
                    end)
                end
                """)) {
            button.fire();
            next(posted).run();
            var reply = next(replies);
            page.enter(() -> { LuaGC.fullGC(Globals.currentExecution(), false); return null; });
            reply.success("joined", false, null);
            assertTrue(writes.isEmpty());
            runUntilWrite();
            wrote(button, "joined");
            assertEquals("fetch", next(released));
        }
    }

    @Test public void launchedGatherDeadlineIncludesTimeQueuedBeforeFirstTurn() throws Exception {
        try (var page = start("""
                local async function never() button.show('unexpected') end
                button.onClick = function(v)
                    Task.launch(Task.timeout(50, Task.gather(never())), function(result, message)
                        assert(result == nil)
                        v.show(message)
                    end)
                end
                """)) {
            button.fire();
            var begin = next(posted);
            var expired = next(posted);
            begin.run();
            wrote(button, "Task group timed out");
            expired.run();
            drainInvalidatedPosts();
        }
    }

    @Test public void launchedGatherReportsTimeoutMessageAfterCleanup() throws Exception {
        try (var page = start("""
                local async function slow()
                    defer do button.show('cleanup') end
                    await Task.request('slow')
                    button.show('late')
                end
                button.onClick = function(v)
                    local h
                    h = Task.launch(Task.timeout(100, Task.gather(slow())), function(...)
                        assert(not Task.isActive(h) and not Task.cancel(h))
                        local result,message = ...
                        assert(select('#', ...) == 2 and result == nil and type(message) == 'string')
                        v.show(message)
                    end)
                    assert(Task.isActive(h))
                end
                """)) {
            long start = System.nanoTime();
            button.fire();
            var begin = next(posted);
            assertTrue(replies.isEmpty());
            begin.run();
            var late = next(replies);
            var timeout = next(posted);
            assertTrue(System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(80));
            assertTrue(writes.isEmpty());
            timeout.run();
            wrote(button, "cleanup");
            runUntilWrite();
            wrote(button, "Task group timed out");
            assertFalse(late.isActive());
            late.failure(new IOException("late"));
            assertEquals("slow", next(released));
            drainInvalidatedPosts();
        }
    }

    @Test public void cancelLaunchedGatherBeforeStartWhileWaitingOrWithReplyQueued() throws Exception {
        try (var page = start("""
                local h
                local async function leaf()
                    defer do button.show('leaf') end
                    try
                        await Task.request('slow')
                        button.show('resumed')
                    catch(e)
                        button.show('caught')
                    end
                end
                local async function branch()
                    defer do button.show('branch') end
                    await Task.gather(leaf())
                end
                button.onClick = function(v)
                    h = Task.launch(Task.timeout(30000, Task.gather(branch())), function() v.show('callback') end)
                    assert(Task.isActive(h))
                end
                button.onLongClick = function(v)
                    assert(Task.isActive(h) and Task.cancel(h))
                    return not Task.isActive(h) and not Task.cancel(h)
                end
                """)) {
            button.fire();
            var begin = next(posted);
            assertTrue(button.longClick.onLongClick(button));
            begin.run();
            drainInvalidatedPosts();
            assertTrue(replies.isEmpty());

            for (boolean queued : List.of(false, true)) {
                button.fire();
                next(posted).run();
                var reply = next(replies);
                assertTrue(reply.isActive());
                Runnable delivery = null;
                if (queued) {
                    reply.success("queued");
                    delivery = next(posted);
                }
                assertTrue(button.longClick.onLongClick(button));
                assertFalse(reply.isActive());
                if (queued) delivery.run();
                else reply.success("late");
                assertEquals("slow", next(released));
                runUntilWrite();
                wrote(button, "leaf");
                wrote(button, "branch");
                drainInvalidatedPosts();
            }
        }
    }

    @Test public void closeDropsPostedGroupTimeoutAndPendingLaunchWhilePaused() throws Exception {
        Runnable timeout, begin;
        LuaTaskHost.Reply late;
        try (var page = start("""
                function onDestroy() button.show('destroy') end
                local async function slow()
                    defer do button.show('cleanup') end
                    await Task.request('slow')
                    button.show('resumed')
                end
                button.onClick = function(v)
                    Task.launch(Task.timeout(100, Task.gather(slow())), function() v.show('callback') end)
                end
                """)) {
            button.fire();
            next(posted).run();
            late = next(replies);
            timeout = next(posted);
            button.fire();
            begin = next(posted);
            page.pause();
            assertTrue(writes.isEmpty());
        }
        wrote(button, "cleanup");
        wrote(button, "destroy");
        assertFalse(late.isActive());
        timeout.run();
        begin.run();
        late.success("late");
        assertEquals("slow", next(released));
        drainInvalidatedPosts();
    }

    @Test public void launchedGatherChildCanCancelItselfWithoutReenteringItsStack() throws Exception {
        try (var page = start("""
                local h
                local async function child()
                    defer do
                        assert(not Task.cancel(h) and not Task.isActive(h))
                        button.show('cleanup')
                    end
                    assert(Task.cancel(h))
                    button.show('turn')
                    await Task.request('never')
                    button.show('stale')
                end
                button.onClick = function(v)
                    h = Task.launch(Task.gather(child()), function() v.show('callback') end)
                end
                """)) {
            button.fire();
            next(posted).run();
            wrote(button, "turn");
            wrote(button, "cleanup");
        }
    }

    @Test public void queuedReplyCannotBeatExpiredGatherWhenPageResumes() throws Exception {
        try (var page = start("""
                local async function leaf()
                    defer do button.show('cleanup') end
                    await Task.request('slow')
                    button.show('stale')
                end
                button.onClick = async function(v)
                    try
                        await Task.timeout(150, Task.gather(leaf()))
                    catch(e)
                        v.show(e.kind)
                    end
                end
                """)) {
            button.fire();
            var reply = next(replies);
            page.pause();
            reply.success("queued");
            var queued = next(posted);
            var timeout = next(posted);
            assertTrue(writes.isEmpty());
            page.resume();
            queued.run();
            wrote(button, "cleanup");
            wrote(button, "Timeout");
            timeout.run();
            drainInvalidatedPosts();
        }
    }

    @Test public void launchedGatherForwardsOriginalRequestFailureText() throws Exception {
        try (var page = start("""
                local async function load() return await Task.request('load') end
                button.onClick = function(v)
                    Task.launch(Task.gather(load()), function(value, message)
                        assert(value == nil and type(message) == 'string')
                        v.show(message)
                    end)
                end
                """)) {
            button.fire();
            next(posted).run();
            next(replies).failure(new IOException("offline"));
            next(posted).run();
            wrote(button, "offline");
        }
    }

    @Test public void gatherValidatesAllInputsBeforeClaimingAnyTask() throws Exception {
        try (var page = start("""
                local runs = 0
                local async function value(i) runs = runs + 1 return i end
                local function reject(...)
                    local ok = pcall(function(...) return Task.gather(...) end, ...)
                    assert(not ok)
                end
                button.onClick = async function(v)
                    local first,second = value(1),value(2)
                    local request = Task.request('immediate')
                    local requests = Task.all(Task.request('immediate'))
                    local group = Task.gather(second)
                    reject()
                    reject(first, first)
                    reject(first, request)
                    reject(first, requests)
                    reject(first, group)
                    reject(first, second)
                    reject(first, value(2), value(3), value(4), value(5), value(6), value(7), value(8),
                           value(9), value(10), value(11), value(12), value(13), value(14), value(15), value(16), value(17))
                    assert(runs == 0)
                    local function check(...)
                        assert(select('#', ...) == 16)
                        for i = 1,16 do
                            local result = select(i, ...)
                            assert(result.n == 1 and result[1] == i)
                        end
                    end
                    check(await Task.gather(first, value(2), value(3), value(4), value(5), value(6), value(7), value(8),
                                            value(9), value(10), value(11), value(12), value(13), value(14), value(15), value(16)))
                    reject(first)
                    local result = await group
                    assert(result[1] == 2 and runs == 17)
                    v.show('validated')
                    local a = await request
                    local b = await requests
                    v.show(a .. b)
                end
                """)) {
            button.fire();
            wrote(button, "validated");
            next(posted).run();
            next(posted).run();
            wrote(button, "okok");
        }
    }

    @Test(timeout = 12000) public void resumedLoopStillHasThePageInstructionBudget() throws Exception {
        try (var page = start("""
                button.onClick = async function(v)
                    defer do v.show('cleanup') end
                    await Task.request('continue')
                    while true do end
                end
                """)) {
            button.fire();
            next(replies).success();
            next(posted).run();
            wrote(button, "cleanup");
            assertTrue(next(errors).getMessage().contains("instruction limit"));
            assertThrows(IllegalStateException.class, () -> page.enter(() -> null));
        }
    }

    @Test public void pausedClickWaitsForOwnerPostAndClearedRegistrationsAreDropped() throws Exception {
        try (var page = start("""
                button.onClick = async function(v)
                    assert(v.equals(v) and v:equals(v))
                    v.show('resumed')
                end
                button.onLongClick = function(v) v.onClick = nil return true end
                """)) {
            page.pause();
            button.fire();
            assertTrue(writes.isEmpty());
            page.resume();
            next(posted).run();
            wrote(button, "resumed");
            page.pause();
            button.fire();
            page.resume();
            assertTrue(button.longClick.onLongClick(button));
            next(posted).run();
            assertTrue(writes.isEmpty());
        }
    }

    @Test public void nestedTableEventUsesTheMethodSelectedAtDispatch() throws Exception {
        try (var page = start("""
                local listeners = {onClick = async function(v) v.show('original') end}
                button.setOnClickListener(listeners)
                button.onLongClick = function(v)
                    v.fire()
                    listeners.onClick = async function(view) view.show('replacement') end
                    return true
                end
                """)) {
            assertTrue(button.longClick.onLongClick(button));
            page.enter(() -> { LuaGC.fullGC(Globals.currentExecution(), false); return null; });
            next(posted).run();
            wrote(button, "original");
            button.fire();
            wrote(button, "replacement");
        }
    }

    @Test public void setterCanClearItsFirstAutomaticRegistrationInline() throws Exception {
        button.triggerOnSet = true;
        try (var page = start("""
                button.onClick = function(v) v.onClick = nil v.show('once') end
                """)) {
            assertNull(button.click);
            wrote(button, "once");
            button.captured.onClick(button);
            assertTrue(writes.isEmpty());
        }
    }

    @Test public void propertyFailureAfterWaitCanBeCaughtAndCleanedUp() throws Exception {
        try (var page = start("""
                button.onClick = async function(v)
                    try
                        await Task.request('ready')
                        local value = v.unavailable
                    catch(e)
                        v.show('caught')
                    finally
                        v.show('closed')
                    end
                end
                """)) {
            button.fire();
            next(replies).success();
            next(posted).run();
            wrote(button, "caught");
            wrote(button, "closed");
        }
    }

    @Test public void asyncLongClickRejectedAtBinding() throws Exception {
        try (var page = start("""
                try
                    button.onLongClick = async function(v) return true end
                catch(e)
                    button.show('rejected')
                end
                """)) {
            wrote(button, "rejected");
            assertNull(button.longClick);
        }
    }
}
