package com.nekolaska.async;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;

/**
 * One scope per engine. Registrations, cleanup and result delivery run on its owner executor.
 * Keep both executors alive through close and never block a registration waiting for its callback.
 * A pending job owns only its deadline, never a worker. A started job retains its slot through cleanup.
 */
public final class TaskScope implements AutoCloseable {
    public enum Status { SUCCESS, FAILURE, CANCELLED, TIMEOUT }

    public static final class Result<T> {
        public final Status status;
        public final T value;
        public final Throwable error;

        private Result(Status status, T value, Throwable error) {
            this.status = status;
            this.value = value;
            this.error = error;
        }
    }

    public interface Handle {
        boolean cancel();
        boolean isDone();
    }

    public interface Completion<T> {
        boolean success(T value);
        boolean failure(Throwable error);
        boolean isDone();
    }

    @FunctionalInterface
    public interface Start<T> {
        /** Return a cleanup action for all outcomes, or null. Runs once, after start returns. */
        Runnable start(Completion<T> completion) throws Exception;
    }

    private final Executor serial;
    private final ScheduledExecutorService timer;
    private final int maxActive;
    private final int capacity;
    private final Consumer<Throwable> errors;
    private final Object lock = new Object();
    private final Set<Job<?>> live = new LinkedHashSet<>();
    private final ArrayDeque<Job<?>> waiting = new ArrayDeque<>();
    private final ArrayDeque<Job<?>> finished = new ArrayDeque<>();
    private int active;
    private boolean scheduled;
    private boolean closed;
    private Runnable afterCleanup;

    public TaskScope(Executor serial, ScheduledExecutorService timer, int maxActive, int maxQueued,
                     Consumer<Throwable> errors) {
        if (maxActive <= 0 || maxQueued < 0 || maxActive > Integer.MAX_VALUE - maxQueued) {
            throw new IllegalArgumentException("Invalid task limits");
        }
        this.serial = Objects.requireNonNull(serial);
        this.timer = Objects.requireNonNull(timer);
        this.errors = Objects.requireNonNull(errors);
        this.maxActive = maxActive;
        this.capacity = maxActive + maxQueued;
    }

    /** Timeout from admission, including queue time. Zero disables it.
     * Expiry settles the ticket immediately. Cleanup and delivery still wait for the owner. */
    public <T> Handle submit(long timeoutMillis, Start<T> start, Consumer<Result<T>> done) {
        if (timeoutMillis < 0) throw new IllegalArgumentException("Negative timeout");
        Job<T> job = new Job<>(Objects.requireNonNull(start), Objects.requireNonNull(done));
        synchronized (lock) {
            if (closed || live.size() >= capacity) {
                throw new RejectedExecutionException(closed ? "Scope closed" : "Task limit reached");
            }
            live.add(job);
            // Publish the alarm before the owner can select the job. The same ticket
            // arbitrates timeout, cancellation and completion throughout its lifetime.
            try {
                if (timeoutMillis != 0)
                    job.alarm = timer.schedule(job.ticket::timeout, timeoutMillis, TimeUnit.MILLISECONDS);
                waiting.add(job);
            } catch (RejectedExecutionException failure) {
                job.settle(new Result<>(Status.FAILURE, null, failure));
            }
        }
        dispatch();
        return job.ticket;
    }

    @Override public void close() { close(null); }

    /** The first close suppresses pending deliveries. Run the hook after all resources are released. */
    public void close(Runnable afterCleanup) {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            this.afterCleanup = afterCleanup;
            for (Job<?> job : live) job.settle(new Result<>(Status.CANCELLED, null, null));
            waiting.clear();
        }
        dispatch();
    }

    // The external handle, timeout and late callbacks retain no job or engine after settlement.
    private static final class Ticket<T> implements Handle, Completion<T> {
        private volatile Job<T> job;
        Ticket(Job<T> job) { this.job = job; }

        private boolean finish(Result<T> result) {
            Job<T> current = job;
            return current != null && current.finish(result);
        }

        @Override public boolean isDone() { return job == null; }
        @Override public boolean success(T value) { return finish(new Result<>(Status.SUCCESS, value, null)); }
        @Override public boolean failure(Throwable error) {
            return finish(new Result<>(Status.FAILURE, null, Objects.requireNonNull(error)));
        }
        @Override public boolean cancel() { return finish(new Result<>(Status.CANCELLED, null, null)); }
        void timeout() { finish(new Result<>(Status.TIMEOUT, null, new TimeoutException("Task timed out"))); }
    }

    private final class Job<T> {
        final Ticket<T> ticket = new Ticket<>(this);
        Start<T> start;
        final Consumer<Result<T>> done;
        boolean started;
        Result<T> result;
        ScheduledFuture<?> alarm;
        Runnable cleanup;

        Job(Start<T> start, Consumer<Result<T>> done) {
            this.start = start;
            this.done = done;
        }

        boolean settle(Result<T> outcome) {
            // Caller holds lock. Only the winner queues work.
            if (result != null) return false;
            result = outcome;
            ticket.job = null;
            finished.add(this);
            return true;
        }

        boolean finish(Result<T> outcome) {
            synchronized (lock) {
                if (!settle(outcome)) return false;
            }
            dispatch();
            return true;
        }

        void register() {
            try {
                if (!ticket.isDone()) cleanup = start.start(ticket);
            } catch (Exception | StackOverflowError failure) {
                if (!ticket.failure(failure)) report(failure);
            } finally {
                start = null;
            }
        }

        void release() {
            if (alarm != null) safely(() -> alarm.cancel(false));
            if (cleanup != null) safely(cleanup);
            synchronized (lock) {
                live.remove(this);
                if (started) active--;
                else waiting.remove(this);
                if (closed) return;
            }
            safely(() -> done.accept(result));
        }
    }

    private void dispatch() {
        synchronized (lock) {
            // Another caller may already have drained this event and shut down the executor.
            if (scheduled || (finished.isEmpty() && waiting.isEmpty() && afterCleanup == null)) return;
            scheduled = true;
        }
        // Never call the executor while holding the state lock, even for an inline executor.
        serial.execute(this::drain);
    }

    private void drain() {
        while (true) {
            Runnable next;
            synchronized (lock) {
                if (!finished.isEmpty()) {
                    next = finished.remove()::release;
                } else if (!waiting.isEmpty() && active < maxActive) {
                    Job<?> job = waiting.remove();
                    job.started = true;
                    active++;
                    next = job::register;
                } else if (afterCleanup != null) {
                    next = afterCleanup;
                    afterCleanup = null;
                } else {
                    scheduled = false;
                    return;
                }
            }
            safely(next);
        }
    }

    private void safely(Runnable action) {
        try {
            action.run();
        } catch (Exception | StackOverflowError failure) {
            // JVM callers (including Kotlin) can throw checked IO exceptions
            // from Runnable and Consumer. The owner must still release the slot.
            report(failure);
        }
    }

    private void report(Throwable failure) {
        try {
            errors.accept(failure);
        } catch (Exception | StackOverflowError reportingFailure) {
            reportingFailure.printStackTrace();
        }
    }
}
