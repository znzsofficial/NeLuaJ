package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import org.junit.After;
import org.junit.Test;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;
import static com.nekolaska.async.TaskScope.Status.*;

public class LightTaskRunnerTest {
    private static final class Timer extends ScheduledThreadPoolExecutor {
        Runnable fire;
        Timer() { super(1); }
        @Override public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            fire = command;
            return super.schedule(command, 1, TimeUnit.DAYS);
        }
    }

    private final Timer timer = new Timer();
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private final List<Throwable> errors = new ArrayList<>();
    private final TaskScope scope = new TaskScope(queue::add, timer, 1, 1, errors::add);
    private final LightTaskRunner runner = new LightTaskRunner(scope, queue::add, errors::add);
    private final List<TaskScope.Completion<Object[]>> replies = new ArrayList<>();
    private final List<TaskScope.Result<Object[]>> results = new ArrayList<>();
    private final List<String> trace = new ArrayList<>();

    private void drain() { while (!queue.isEmpty()) queue.remove().run(); }

    private Runnable register(String op, Object[] args, TaskScope.Completion<Object[]> reply) {
        replies.add(reply);
        trace.add(op);
        return () -> trace.add("release " + op);
    }

    @After public void shutdown() {
        scope.close();
        drain();
        timer.shutdownNow();
    }

    @Test public void repeatedWaitUsesFreshTicketsAndReleasesBeforeTheNextTurn() {
        var program = LightTask.compile("local n=0 while n<2 do n+=await('tick',n) end return n,await('end')");
        var handle = runner.launch(program, 0, this::register, result -> {
            trace.add("done");
            results.add(result);
        });
        drain();
        assertTrue(queue.isEmpty());
        assertFalse(handle.isDone());
        var first = replies.get(0);
        assertTrue(first.success(new Integer[]{1}));
        drain();
        assertFalse(first.success(new Object[]{90L}));
        assertTrue(replies.get(1).success(new Object[]{1L}));
        drain();
        Object[] tail = {null, false, "ok", null};
        assertTrue(replies.get(2).success(tail));
        tail[1] = true;
        drain();
        assertEquals(List.of("tick", "release tick", "tick", "release tick", "end", "release end", "done"), trace);
        assertEquals(SUCCESS, results.get(0).status);
        assertArrayEquals(new Object[]{2L, null, false, "ok", null}, results.get(0).value);
        assertTrue(handle.isDone());
        assertTrue(errors.isEmpty());
    }

    @Test public void queuedAndActiveCancellationInvalidateEvenAPostedReply() {
        var program = LightTask.compile("await('first') return await('second')");
        var active = runner.launch(program, 0, this::register, results::add);
        var queued = runner.launch(program, 0, this::register, results::add);
        drain();
        assertEquals(1, replies.size());
        assertTrue(queued.cancel());
        assertTrue(replies.get(0).success(new Object[0]));
        assertTrue(active.cancel());
        assertFalse(active.cancel());
        drain();
        assertEquals(List.of("first", "release first"), trace);
        assertEquals(2, results.size());
        for (var result : results) assertEquals(CANCELLED, result.status);
        assertFalse(replies.get(0).failure(new IOException()));
    }

    @Test public void deadlineCoversAllWaitsAndCloseSuppressesDelivery() {
        var program = LightTask.compile("await('a') return await('b')");
        runner.launch(program, 100, this::register, results::add);
        var deadline = timer.fire;
        drain();
        replies.get(0).success(new Object[0]);
        drain();
        assertSame(deadline, timer.fire);
        deadline.run();
        assertFalse(replies.get(1).success(new Object[0]));
        drain();
        assertEquals(TIMEOUT, results.get(0).status);
        runner.launch(program, 0, this::register, results::add);
        drain();
        scope.close(() -> trace.add("closed"));
        drain();
        assertEquals(List.of("a", "release a", "b", "release b", "a", "release a", "closed"), trace);
        assertEquals(1, results.size());
        assertFalse(replies.get(2).success(new Object[0]));
    }

    @Test public void cleanupFailureDoesNotReplaceHostFailureOrPoisonTheNextInvocation() {
        var problem = new IOException("network");
        var program = LightTask.compile("return await('a')");
        runner.launch(program, 0, (op, args, reply) -> {
            assertTrue(reply.failure(problem));
            assertFalse(reply.success(new Object[0]));
            return () -> { throw new IllegalStateException("release"); };
        }, results::add);
        runner.launch(program, 0, (op, args, reply) -> {
            reply.success(new Object[]{42L});
            throw new IOException("after reply");
        }, results::add);
        drain();
        assertEquals(FAILURE, results.get(0).status);
        assertSame(problem, results.get(0).error);
        assertArrayEquals(new Object[]{42L}, results.get(1).value);
        assertEquals(2, errors.size());
        assertEquals("release", errors.get(0).getMessage());
        assertEquals("after reply", errors.get(1).getMessage());
    }

    @Test public void rejectsBadRepliesAndRegistrationErrorsReleaseTheSlot() {
        var program = LightTask.compile("return await('a')");
        for (Object[] payload : List.of(new Object[18], new Object[]{new Object()})) {
            runner.launch(program, 0, this::register, results::add);
            drain();
            replies.get(replies.size() - 1).success(payload);
            drain();
        }
        runner.launch(program, 0, (op, args, reply) -> { throw new IOException("registration"); }, results::add);
        drain();
        assertEquals(List.of("a", "release a", "a", "release a"), trace);
        assertEquals(3, results.size());
        for (var result : results) assertEquals(FAILURE, result.status);
        assertEquals("registration", results.get(2).error.getMessage());
    }

    @Test public void namedProgramPreservesRequestFailureAndReportsTheSuspendedCallers() {
        String name = "pages/" + "nested/".repeat(12) + "screen.lua";
        var program = LightTask.compile("local function read()\r\n return await('read')\r\nend\r\n"
                + "local function outer()\r\n return read()\r\nend\r\nreturn outer()", name);
        var offline = new IOException("offline");
        runner.launch(program, 0, this::register, results::add);
        drain();
        assertTrue(replies.get(0).failure(offline));
        drain();
        assertEquals(List.of("read", "release read"), trace);
        var failure = results.get(0).error;
        assertSame(offline, failure.getCause());
        assertEquals(name + ":2: offline\n  called from " + name + ":5\n  called from " + name + ":7",
                failure.getMessage());
        assertFalse(replies.get(0).success(new Object[0]));
        runner.launch(program, 0, (op, args, reply) -> { throw offline; }, results::add);
        drain();
        assertSame(offline, results.get(1).error.getCause());
        assertEquals(failure.getMessage(), results.get(1).error.getMessage());
    }

    @Test public void resumedFailureUsesTheFailingExpressionAndBoundsRecursiveTrace() {
        String source = "local function f(n)\n if n==0 then\n  await('tick')\n  return 42//0\n end\n"
                + " return f(n-1)\nend\nreturn f(20)";
        var task = LightTask.compile(source, "file.lua", 10000);
        var waiting = (LightTask.Waiting) task.start();
        var failure = (LightTask.Failed) task.resume(waiting, List.of());
        assertEquals(source.indexOf("42"), failure.getOffset());
        assertTrue(failure.getCause() instanceof IllegalArgumentException);
        assertEquals(16, failure.getTrace().size());
        assertEquals(4, failure.getTrace().get(0).getLine());
        for (int i = 1; i < 16; i++) assertEquals(6, failure.getTrace().get(i).getLine());
        assertFalse(task.cancel());
    }

    @Test public void inlineSynchronousRepliesAreStackSafeAndDoNotResetFuel() {
        try (var serial = new TaskScope(Runnable::run, timer, 1, 0, errors::add)) {
            var inline = new LightTaskRunner(serial, Runnable::run, errors::add);
            var releases = new AtomicInteger();
            var calls = new AtomicInteger();
            LightTaskRunner.Requests request = (op, args, reply) -> {
                assertEquals(releases.get(), calls.getAndIncrement());
                assertTrue(reply.success(new Object[]{1L}));
                return releases::incrementAndGet;
            };
            inline.launch(LightTask.compile("local n=0 while n<2000 do n+=await('next') end return n"),
                    0, request, results::add);
            assertArrayEquals(new Object[]{2000L}, results.get(0).value);
            inline.launch(LightTask.compile("while true do await('next') end", 30), 0, request, results::add);
            assertEquals(FAILURE, results.get(1).status);
            assertTrue(results.get(1).error.getMessage().contains("budget"));
            assertEquals(calls.get(), releases.get());
            assertTrue(errors.isEmpty());
        }
    }
}
