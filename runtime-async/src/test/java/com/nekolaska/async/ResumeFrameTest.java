package com.nekolaska.async;

import org.junit.Test;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/** Hand-lowered two-await program. No Lua stack, compiler, VM or ART memory claim. */
public class ResumeFrameTest {
    /** Each suspension issues a fresh ticket, so a duplicate cannot resume the next await. */
    private static final class Wake {
        final AtomicReference<Frame> owner;
        Wake(Frame frame) { owner = new AtomicReference<>(frame); }

        boolean resume(Object... values) {
            Frame frame = owner.getAndSet(null);
            if (frame == null) return false;
            Object[] copy = values.clone();
            frame.serial.execute(() -> frame.step(copy));
            return true;
        }
    }

    // local sum = seed + await("delta")
    // return sum, await("rest")
    private static final class Frame {
        enum Pc { START, DELTA, REST, EXIT }
        final Executor serial;
        final BlockingQueue<Wake> requests;
        final TaskScope.Completion<Object[]> done;
        long sum;
        Pc pc = Pc.START;
        Wake pending;
        int released;
        int cleanups;

        Frame(Executor serial, BlockingQueue<Wake> requests, TaskScope.Completion<Object[]> done, long seed) {
            this.serial = serial;
            this.requests = requests;
            this.done = done;
            sum = seed;
        }

        void step(Object[] input) {
            if (done.isDone()) return;
            release();
            try {
                switch (pc) {
                    case START -> suspend(Pc.DELTA);
                    case DELTA -> {
                        sum += (Long) input[0]; // one value context
                        suspend(Pc.REST);
                    }
                    case REST -> {
                        // Open last result: [] and [nil] must have different arity.
                        Object[] values = new Object[1 + input.length];
                        values[0] = sum;
                        System.arraycopy(input, 0, values, 1, input.length);
                        done.success(values);
                    }
                    case EXIT -> throw new IllegalStateException("Already released");
                }
            } catch (RuntimeException error) {
                done.failure(error);
            }
        }

        private void suspend(Pc next) {
            pc = next;
            pending = new Wake(this);
            requests.add(pending);
        }

        private void release() {
            if (pending == null) return;
            pending.owner.set(null);
            pending = null;
            released++;
        }

        void cleanup() {
            release();
            pc = Pc.EXIT;
            cleanups++;
        }
    }

    private static final class Harness implements AutoCloseable {
        final AtomicInteger threads = new AtomicInteger();
        final ExecutorService serial = Executors.newSingleThreadExecutor(r ->
                new Thread(r, "frame-owner-" + threads.incrementAndGet()));
        final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        final BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        final BlockingQueue<Wake> requests = new LinkedBlockingQueue<>();
        final BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
        final TaskScope scope;
        final Frame[] frames;

        Harness(int count) {
            frames = new Frame[count];
            scope = new TaskScope(serial, timer, count, 0, errors::add);
        }

        TaskScope.Handle launch(int index) {
            return scope.<Object[]>submit(0, done -> {
                Frame frame = frames[index] = new Frame(serial, requests, done, index);
                frame.step(new Object[0]);
                return frame::cleanup;
            }, results::add);
        }

        Wake request() throws InterruptedException {
            Wake wake = requests.poll(5, TimeUnit.SECONDS);
            assertNotNull(wake);
            return wake;
        }

        @Override public void close() throws Exception {
            CountDownLatch closed = new CountDownLatch(1);
            try {
                scope.close(closed::countDown);
                assertTrue(closed.await(5, TimeUnit.SECONDS));
                assertTrue(errors.toString(), errors.isEmpty());
            } finally {
                serial.shutdownNow();
                timer.shutdownNow();
            }
        }
    }

    @Test public void thousandSuspensionsShareOneOwnerAndPreserveResultCount() throws Exception {
        int count = 1024;
        try (var h = new Harness(count)) {
            for (int i = 0; i < count; i++) h.launch(i);
            Wake[] first = new Wake[count];
            for (int i = 0; i < count; i++) first[i] = h.request();
            // A barrier on this same executor completes while every frame is suspended.
            h.serial.submit(() -> {}).get(5, TimeUnit.SECONDS);
            for (Frame frame : h.frames) assertEquals(Frame.Pc.DELTA, frame.pc);
            for (int i = count - 1; i >= 0; i--) {
                assertTrue(first[i].resume(10L, 999L));
                assertFalse(first[i].resume(20L));
            }
            for (int i = count - 1; i >= 0; i--) {
                Wake next = h.request();
                assertTrue(i % 2 == 0 ? next.resume() : next.resume("ok", null));
            }
            for (int i = count - 1; i >= 0; i--) {
                var result = h.results.poll(5, TimeUnit.SECONDS);
                assertNotNull(result);
                assertEquals(TaskScope.Status.SUCCESS, result.status);
                assertArrayEquals(i % 2 == 0 ? new Object[]{i + 10L} : new Object[]{i + 10L, "ok", null},
                        result.value);
                assertEquals(2, h.frames[i].released);
                assertEquals(1, h.frames[i].cleanups);
            }
            assertEquals(1, h.threads.get());
        }
    }

    @Test public void cancellationFailureAndCloseDetachEachOutstandingTicket() throws Exception {
        Harness h = new Harness(3);
        Wake remaining;
        try (h) {
            var first = h.launch(0);
            assertTrue(h.request().resume(1L));
            Wake second = h.request();
            assertTrue(first.cancel());
            assertFalse(first.cancel());
            assertEquals(TaskScope.Status.CANCELLED, h.results.poll(5, TimeUnit.SECONDS).status);
            assertFalse(second.resume("late"));
            h.launch(1);
            assertTrue(h.request().resume("invalid"));
            assertEquals(TaskScope.Status.FAILURE, h.results.poll(5, TimeUnit.SECONDS).status);
            h.launch(2);
            remaining = h.request();
        }
        assertFalse(remaining.resume(42L));
        assertTrue(h.results.isEmpty());
        for (int i = 0; i < 3; i++) {
            assertEquals(Frame.Pc.EXIT, h.frames[i].pc);
            assertEquals(i == 0 ? 2 : 1, h.frames[i].released);
            assertEquals(1, h.frames[i].cleanups);
        }
    }
}
