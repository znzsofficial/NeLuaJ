package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class LuaTaskHostTest {
    @Test public void applicationTextUsesByteOffsetsAndKeepsDynamicLoadingClosed() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> out = new LinkedBlockingQueue<>();
        try (LuaTaskHost host = new LuaTaskHost(1, 0, error -> fail(error.toString()))) {
            host.launch("text.lua", """
                local source = "卡片12,34"
                local a,b,n = string.find(source, "(%d+)", 9)
                return a,b,tonumber(n),source:sub(1,6),tonumber("bad") == nil,
                       string.dump == nil,load == nil,io == nil,package == nil
                """, 0, (key, reply) -> null, out::add);
            assertArrayEquals(new Object[]{10L,11L,34L,"卡片",true,true,true,true,true},
                    out.poll(5, TimeUnit.SECONDS).value);
        }
    }

    @Test public void iterationDoesNotExposeTheRestOfBase() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> out = new LinkedBlockingQueue<>();
        try (LuaTaskHost host = new LuaTaskHost(1, 0, error -> fail(error.toString()))) {
            host.launch("iter.lua", """
                local n = 0
                for _,v in ipairs({4,5}) do n = n + v end
                local iter = pairs({})
                return n, iter == next, load == nil, dofile == nil, _G == nil
                """, 0, (key, reply) -> null, out::add);
            assertArrayEquals(new Object[]{9L,true,true,true,true}, out.poll(5, TimeUnit.SECONDS).value);
        }
    }

    @Test public void sharedSmoke() throws Exception { HostProbe.run(); }

    @Test public void applicationLibrariesAreStateLocalAndDoNotInstallLoaders() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> out = new LinkedBlockingQueue<>();
        try (LuaTaskHost host = new LuaTaskHost(1, 1, error -> fail(error.toString()))) {
            for (int i = 0; i < 2; i++) {
                host.launch("libraries.lua", """
                    local t = {"b"}
                    table.insert(t, "a")
                    table.sort(t)
                    local value = string.format("%s:%d", table.concat(t), math.max(1, 3))
                    table.insert = nil
                    return value, utf8.len("卡😀"), type(t), select("#", 1, nil),
                        math.max(1, utf8.len("卡😀")), select("#", utf8.len("")),
                        select("#", utf8.len(string.char(255))),
                        string.dump == nil, load == nil, io == nil, os == nil, debug == nil
                    """, 0, (key, reply) -> null, out::add);
                var result = out.poll(5, TimeUnit.SECONDS);
                assertNotNull(result);
                assertArrayEquals(String.valueOf(result.error),
                    new Object[]{"ab:3", 2L, "table", 2L, 2L, 1L, 2L,
                        true, true, true, true, true}, result.value);
            }
        }
    }

    @Test public void immediateReplyWinsAgainstSubsequentRegistrationError() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
        BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        try (LuaTaskHost host = new LuaTaskHost(1, 0, errors::add)) {
            Exception error = new Exception("after completion");
            host.launch("reply.lua", "return await('one')", 0, (key, reply) -> {
                reply.success(7);
                throw error;
            }, results::add);
            assertArrayEquals(new Object[]{7L}, results.poll(5, TimeUnit.SECONDS).value);
            assertSame(error, errors.poll());
        }
    }

    @Test public void recursiveProviderFailureAfterResumeReleasesEarlierMembersAndSlot() throws Exception {
        var replies = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        var results = new LinkedBlockingQueue<TaskScope.Result<Object[]>>();
        var errors = new LinkedBlockingQueue<Throwable>();
        var released = new LinkedBlockingQueue<String>();
        var cleanupFailure = new StackOverflowError("recursive cleanup");
        try (var host = new LuaTaskHost(1, 0, errors::add)) {
            host.launch("requests.lua", """
                    await("start")
                    return __nl_await(Task.all(Task.request("first"), Task.request("second"),
                                               Task.request("broken")))
                    """, 0, (key, reply) -> {
                if (key.equals("broken")) throw new StackOverflowError("recursive register");
                replies.add(reply);
                return () -> {
                    released.add(key);
                    if (key.equals("first")) throw cleanupFailure;
                };
            }, results::add);
            replies.poll(5, TimeUnit.SECONDS).success();
            var result = results.poll(5, TimeUnit.SECONDS);
            assertNotNull(result);
            assertEquals(TaskScope.Status.FAILURE, result.status);
            assertTrue(result.error.getMessage(), result.error.getMessage().contains("recursive register"));
            assertArrayEquals(new String[]{"start", "first", "second"}, released.toArray(new String[0]));
            assertSame(cleanupFailure, errors.remove());
            for (var reply : replies) reply.success("late");
            host.launch("next.lua", "return 42", 0, (key, reply) -> null, results::add);
            assertArrayEquals(new Object[]{42L}, results.poll(5, TimeUnit.SECONDS).value);
        }
    }

    @Test public void cancelTimeoutAndFailureReleaseSlots() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
        BlockingQueue<LuaTaskHost.Reply> replies = new LinkedBlockingQueue<>();
        BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        AtomicInteger released = new AtomicInteger();
        LuaTaskHost.Requests requests = (key, reply) -> {
            replies.add(reply);
            return released::incrementAndGet;
        };
        try (LuaTaskHost host = new LuaTaskHost(1, 1, errors::add)) {
            String chunk = "return await('x')";
            TaskScope.Handle first = host.launch("a", chunk, 0, requests, results::add);
            LuaTaskHost.Reply late = replies.poll(5, TimeUnit.SECONDS);
            assertNotNull(late);
            host.launch("b", chunk, 0, requests, results::add);
            assertTrue(replies.isEmpty());
            assertTrue(first.cancel());
            assertEquals(TaskScope.Status.CANCELLED, results.poll(5, TimeUnit.SECONDS).status);
            late.success("stale");
            Throwable cause = new Exception("no network");
            replies.poll(5, TimeUnit.SECONDS).failure(cause);
            assertSame(cause, results.poll(5, TimeUnit.SECONDS).error);
            host.launch("c", chunk, 300, requests, results::add);
            assertNotNull(replies.poll(5, TimeUnit.SECONDS));
            assertEquals(TaskScope.Status.TIMEOUT, results.poll(5, TimeUnit.SECONDS).status);
            assertEquals(3, released.get());
            assertTrue(errors.isEmpty());
        }
    }

    @Test public void failuresDoNotPoisonSubsequentChunks() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> out = new LinkedBlockingQueue<>();
        BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        try (LuaTaskHost host = new LuaTaskHost(1, 0, errors::add)) {
            LuaTaskHost.Requests broken = (key, reply) -> { throw new Exception("registration"); };
            for (String chunk : new String[]{"return (", "return nil+1", "return await('x')", "return {}", "return await()"}) {
                host.launch("failure.lua", chunk, 0, broken, out::add);
                assertEquals(chunk, TaskScope.Status.FAILURE, out.poll(5, TimeUnit.SECONDS).status);
            }
            host.launch("ok.lua", "return true,1.5", 0, broken, out::add);
            assertArrayEquals(new Object[]{true, 1.5}, out.poll(5, TimeUnit.SECONDS).value);
            assertTrue(errors.isEmpty());
        }
    }
}
