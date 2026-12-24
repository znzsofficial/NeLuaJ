package com.nekolaska.async;

import org.junit.After;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.nekolaska.async.TaskScope.Status.*;
import static org.junit.Assert.*;

public class TaskScopeTest {
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private final List<Throwable> errors = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private final Timer timer = new Timer();
    private final TaskScope scope = new TaskScope(queue::add, timer, 1, 2, errors::add);

    private static final class Timer extends ScheduledThreadPoolExecutor {
        Runnable fire;
        ScheduledFuture<?> alarm;
        Timer() { super(1); }
        @Override public ScheduledFuture<?> schedule(Runnable action, long delay, TimeUnit unit) {
            fire = action;
            alarm = super.schedule(action, 1, TimeUnit.DAYS);
            return alarm;
        }
    }

    private void drain() {
        while (!queue.isEmpty()) queue.remove().run();
    }

    @After public void shutdown() {
        scope.close();
        drain();
        timer.shutdownNow();
    }

    // Simulate a Kotlin cleanup lambda closing a provider after cancellation.
    @SuppressWarnings("unchecked")
    private static <E extends Exception> void unchecked(Exception failure) throws E { throw (E) failure; }

    @Test public void checkedIoFailureDuringCancellationDoesNotStrandCleanupOrFollowingTasks() {
        var failure = new java.io.IOException("provider close");
        var pending = scope.submit(0, c -> () -> unchecked(failure), result -> {
            assertEquals(CANCELLED, result.status);
            events.add("cancelled");
        });
        scope.submit(0, c -> {
            c.success(null);
            return () -> events.add("released");
        }, result -> events.add("delivered"));
        drain();
        assertTrue(pending.cancel());
        drain();
        scope.close(() -> events.add("closed"));
        drain();
        assertEquals(Arrays.asList(failure), errors);
        assertEquals(Arrays.asList("cancelled", "released", "delivered", "closed"), events);
    }

    @Test public void exhaustedRegistrationCleanupAndDeliveryCannotStrandTheOwner() {
        var registration = new StackOverflowError("register");
        var cleanup = new StackOverflowError("cleanup");
        var delivery = new StackOverflowError("delivery");
        scope.submit(0, c -> { throw registration; }, result -> {
            assertEquals(FAILURE, result.status);
            assertSame(registration, result.error);
            events.add("failed");
        });
        scope.submit(0, c -> {
            c.success(null);
            return () -> { throw cleanup; };
        }, result -> { throw delivery; });
        scope.submit(0, c -> {
            c.success(null);
            return () -> events.add("released");
        }, result -> events.add("delivered"));
        drain();
        scope.close(() -> events.add("closed"));
        drain();
        assertEquals(Arrays.asList(cleanup, delivery), errors);
        assertEquals(Arrays.asList("failed", "released", "delivered", "closed"), events);
    }

    @Test public void immediateResultKeepsNullsAndCannotReenterRegistration() {
        Object[] payload = {null, false, null};
        TaskScope.Handle handle = scope.<Object[]>submit(50, completion -> {
            assertTrue(completion.success(payload));
            assertFalse(completion.success(null));
            assertFalse(completion.failure(new Exception()));
            assertTrue(completion.isDone());
            events.add("registered");
            return () -> events.add("clean");
        }, result -> {
            assertEquals(SUCCESS, result.status);
            assertSame(payload, result.value);
            assertNull(result.error);
            events.add("done");
        });
        assertFalse(handle.isDone());
        drain();
        assertTrue(handle.isDone());
        assertFalse(handle.cancel());
        assertTrue(timer.alarm.isCancelled());
        timer.fire.run();
        drain();
        assertEquals(Arrays.asList("registered", "clean", "done"), events);
    }

    @Test public void saturationAndQueuedCancellationNeverStartExtraWorkers() {
        TaskScope.Handle first = scope.submit(0, c -> {
            events.add("first");
            return () -> events.add("release");
        }, r -> events.add("first " + r.status));
        TaskScope.Handle queued = scope.submit(20, c -> {
            fail("cancelled job registered");
            return null;
        }, r -> events.add("queued " + r.status));
        scope.submit(0, c -> {
            events.add("last");
            c.success(null);
            return null;
        }, r -> events.add("last " + r.status));
        assertThrows(RejectedExecutionException.class, () -> scope.submit(0, c -> null, r -> {}));
        drain();
        assertNotNull(timer.fire);
        assertTrue(queued.cancel());
        timer.fire.run();
        drain();
        assertTrue(timer.alarm.isCancelled());
        assertTrue(first.cancel());
        drain();
        assertEquals(Arrays.asList("first", "queued CANCELLED", "release", "first CANCELLED",
                "last", "last SUCCESS"), events);
    }

    @Test public void queuedDeadlineFreesCapacityWithoutStartingOrTakingAnotherSlot() {
        var first = scope.submit(0, c -> () -> events.add("released"), r -> events.add("first " + r.status));
        drain();
        var queued = scope.submit(20, c -> { throw new AssertionError("expired job started"); },
                r -> events.add("expired " + r.status));
        scope.submit(0, c -> { events.add("next"); c.success(null); return null; },
                r -> events.add("next " + r.status));
        timer.fire.run();
        assertTrue(queued.isDone());
        assertFalse(queued.cancel());
        assertTrue(events.isEmpty());
        drain();
        assertTrue(timer.alarm.isCancelled());
        assertEquals(List.of("expired TIMEOUT"), events);
        scope.submit(0, c -> { c.success(null); return null; }, r -> events.add("last " + r.status));
        assertTrue(first.cancel());
        drain();
        assertEquals(List.of("expired TIMEOUT", "released", "first CANCELLED", "next",
                "next SUCCESS", "last SUCCESS"), events);
    }

    @Test public void waitingAndRunningShareOneDeadline() {
        var first = scope.submit(0, c -> null, r -> {});
        scope.submit(20, c -> () -> events.add("cleanup"), r -> events.add(r.status.name()));
        ScheduledFuture<?> original = timer.alarm;
        assertNotNull(original);
        drain();
        first.cancel();
        drain();
        assertSame(original, timer.alarm);
        timer.fire.run();
        drain();
        assertEquals(List.of("cleanup", "TIMEOUT"), events);
    }

    @Test public void rejectedTimerReportsFailureOnOwnerAndNeverStartsWork() {
        timer.shutdownNow();
        var handle = scope.submit(20, c -> { throw new AssertionError("missing deadline"); }, r -> {
            assertTrue(r.error instanceof RejectedExecutionException);
            events.add(r.status.name());
        });
        assertTrue(handle.isDone());
        assertTrue(events.isEmpty());
        drain();
        assertEquals(List.of("FAILURE"), events);
    }

    @Test public void timeoutDuringRegistrationCannotLoseCleanup() {
        scope.submit(20, c -> {
            timer.fire.run();
            assertFalse(c.success(null));
            return () -> events.add("cancel request");
        }, r -> {
            assertEquals(TIMEOUT, r.status);
            assertTrue(r.error instanceof TimeoutException);
            events.add("timeout");
        });
        drain();
        assertEquals(Arrays.asList("cancel request", "timeout"), events);
        assertTrue(timer.alarm.isCancelled());
    }

    @Test public void closeDropsPendingDeliveryAndDetachesLateCallbacks() {
        AtomicReference<TaskScope.Completion<Object>> callback = new AtomicReference<>();
        scope.submit(25, c -> {
            callback.set(c);
            return () -> events.add("cleanup");
        }, r -> fail("owner destroyed"));
        scope.submit(0, c -> { throw new AssertionError("started after close"); }, r -> fail());
        drain();
        callback.get().success(null);
        scope.close(() -> events.add("closed"));
        scope.close(() -> fail("second close hook"));
        drain();
        assertFalse(callback.get().success(null));
        assertTrue(timer.alarm.isCancelled());
        assertTrue(queue.isEmpty());
        assertEquals(Arrays.asList("cleanup", "closed"), events);
        assertThrows(RejectedExecutionException.class, () -> scope.submit(0, c -> null, r -> {}));
    }

    @Test public void registrationAndCallbackErrorsDoNotStrandTheQueue() {
        Exception startup = new Exception("register");
        scope.submit(0, c -> { throw startup; }, r -> {
            assertEquals(FAILURE, r.status);
            assertSame(startup, r.error);
            throw new IllegalStateException("handler");
        });
        scope.submit(0, c -> {
            c.failure(startup);
            return () -> { throw new IllegalArgumentException("cleanup"); };
        }, r -> assertSame(startup, r.error));
        scope.submit(0, c -> { c.success(null); return null; }, r -> events.add("finished"));
        drain();
        assertEquals("handler", errors.get(0).getMessage());
        assertEquals("cleanup", errors.get(1).getMessage());
        assertEquals(Arrays.asList("finished"), events);
    }

    @Test public void closeDuringRegistrationWaitsForCleanupBeforeOwnerRelease() {
        TaskScope inline = new TaskScope(Runnable::run, timer, 1, 0, errors::add);
        inline.submit(0, c -> {
            inline.close(() -> events.add("closed"));
            assertFalse(c.success(null));
            return () -> events.add("cleanup");
        }, result -> fail());
        assertEquals(Arrays.asList("cleanup", "closed"), events);
    }

    @Test public void competingThreadsSelectOneOutcomeAndKeepDeliveryOnOwner() throws Exception {
        var owner = Executors.newSingleThreadExecutor();
        var peers = Executors.newFixedThreadPool(2);
        var group = new TaskScope(owner, timer, 1, 0, errors::add);
        var cleanupCount = new AtomicInteger();
        var resultCount = new AtomicInteger();
        var callback = new AtomicReference<TaskScope.Completion<Integer>>();
        var ready = new CountDownLatch(1);
        var go = new CountDownLatch(1);
        var delivered = new CountDownLatch(1);
        var ownerThread = new AtomicReference<Thread>();
        try {
            var handle = group.<Integer>submit(0, c -> {
                ownerThread.set(Thread.currentThread());
                callback.set(c);
                ready.countDown();
                return cleanupCount::incrementAndGet;
            }, r -> {
                assertSame(ownerThread.get(), Thread.currentThread());
                assertTrue(r.status == SUCCESS || r.status == CANCELLED);
                resultCount.incrementAndGet();
                delivered.countDown();
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            Future<Boolean> cancel = peers.submit(() -> { go.await(); return handle.cancel(); });
            Future<Boolean> complete = peers.submit(() -> { go.await(); return callback.get().success(1); });
            go.countDown();
            assertNotEquals(cancel.get(5, TimeUnit.SECONDS), complete.get(5, TimeUnit.SECONDS));
            assertTrue(delivered.await(5, TimeUnit.SECONDS));
            assertEquals(1, cleanupCount.get());
            assertEquals(1, resultCount.get());
        } finally {
            group.close();
            peers.shutdownNow();
            owner.shutdown();
        }
    }
}
