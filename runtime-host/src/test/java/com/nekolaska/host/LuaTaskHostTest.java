package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.junit.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class LuaTaskHostTest {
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
