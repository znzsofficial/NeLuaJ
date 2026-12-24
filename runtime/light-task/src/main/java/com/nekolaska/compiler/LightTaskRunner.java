package com.nekolaska.compiler;

import com.nekolaska.async.TaskScope;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Runs independent invocations on an existing TaskScope. Pass the scope's own
 * serial executor and keep it alive until scope cleanup completes. The caller
 * owns both. A wait keeps one scope slot, not a thread or another queued job.
 */
public final class LightTaskRunner {
    @FunctionalInterface
    public interface Requests {
        /** Nonblocking registration on the owner. The optional release action runs
         * once on that same owner before the next turn or terminal delivery. */
        Runnable register(String operation, Object[] arguments, TaskScope.Completion<Object[]> reply)
                throws Exception;
    }

    private final TaskScope scope;
    private final Executor owner;
    private final Consumer<Throwable> errors;

    public LightTaskRunner(TaskScope scope, Executor owner, Consumer<Throwable> errors) {
        this.scope = Objects.requireNonNull(scope);
        this.owner = Objects.requireNonNull(owner);
        this.errors = Objects.requireNonNull(errors);
    }

    /** Admission, queue time and all waits share one deadline and one instruction budget. */
    public TaskScope.Handle launch(LightTask program, long timeoutMillis, Requests requests,
                                   Consumer<TaskScope.Result<Object[]>> done) {
        Objects.requireNonNull(program);
        Objects.requireNonNull(requests);
        return scope.submit(timeoutMillis, completion -> {
            var job = new Execution(program.fork(), requests, completion);
            job.advance(null);
            return job::close;
        }, done);
    }

    private record Answer(Object[] values, Throwable failure) {}

    // One detachable ticket per wait, including repeated visits to the same source site.
    // A retained host callback must not retain an execution or its parent scope.
    private static final class Ticket implements TaskScope.Completion<Object[]> {
        final AtomicReference<Execution> waiting;
        Ticket(Execution job) { waiting = new AtomicReference<>(job); }

        @Override public boolean isDone() {
            Execution job = waiting.get();
            return job == null || job.done.isDone();
        }

        @Override public boolean success(Object[] values) {
            Execution job = waiting.getAndSet(null);
            if (job == null || job.done.isDone()) return false;
            if (values == null) values = new Object[]{null};
            if (values.length > 17) {
                job.post(new Answer(null, new IllegalArgumentException("Too many reply values")));
            } else {
                // Snapshot before returning to the host. LightTask validates the scalar types.
                Object[] snapshot = Arrays.copyOf(values, values.length, Object[].class);
                for (int i = 0; i < snapshot.length; i++)
                    if (snapshot[i] instanceof Integer n) snapshot[i] = n.longValue();
                job.post(new Answer(snapshot, null));
            }
            return true;
        }

        @Override public boolean failure(Throwable error) {
            Objects.requireNonNull(error);
            Execution job = waiting.getAndSet(null);
            if (job == null || job.done.isDone()) return false;
            job.post(new Answer(null, error));
            return true;
        }
    }

    private final class Execution {
        final LightTask task;
        final Requests requests;
        final TaskScope.Completion<Object[]> done;
        LightTask.Waiting request;
        Ticket ticket;
        Runnable cleanup;
        boolean advancing;
        Answer inline;

        Execution(LightTask task, Requests requests, TaskScope.Completion<Object[]> done) {
            this.task = task;
            this.requests = requests;
            this.done = done;
        }

        void post(Answer answer) {
            try {
                owner.execute(() -> advance(answer));
            } catch (RejectedExecutionException rejected) {
                done.failure(rejected);
            }
        }

        // A synchronous reply on an inline owner must not re-enter registration,
        // race installation of cleanup or grow the Java stack with each await.
        void advance(Answer answer) {
            if (done.isDone()) return;
            if (advancing) {
                inline = answer;
                return;
            }
            advancing = true;
            try {
                do {
                    inline = null;
                    turn(answer);
                    answer = inline;
                } while (answer != null && !done.isDone());
            } catch (RuntimeException failure) {
                done.failure(failure);
            } finally {
                advancing = false;
                inline = null;
            }
        }

        private void turn(Answer answer) {
            LightTask.Event event;
            if (answer == null) event = task.start();
            else {
                release();
                if (done.isDone()) return;
                if (answer.failure != null) {
                    failRequest(answer.failure);
                    return;
                }
                try {
                    event = task.resume(request, Arrays.asList(answer.values));
                } catch (IllegalArgumentException invalidReply) {
                    failRequest(invalidReply);
                    return;
                }
            }
            if (done.isDone()) return;
            if (event instanceof LightTask.Done result) {
                done.success(result.getValues().toArray());
            } else if (event instanceof LightTask.Failed failure) {
                done.failure(failure.asException());
            } else {
                request = (LightTask.Waiting) event;
                Ticket next = new Ticket(this);
                ticket = next;
                try {
                    cleanup = requests.register(request.getOperation(), request.getArguments().toArray(), next);
                    // Inline cancellation can settle the scope during registration.
                    if (done.isDone()) release();
                } catch (Exception failure) {
                    // A synchronous answer and a late registration throw compete for one ticket.
                    if (next.waiting.getAndSet(null) == this) failRequest(failure);
                    else report(failure);
                }
            }
        }

        private void failRequest(Throwable error) {
            if (done.isDone()) return;
            String message = error.getMessage();
            if (message == null) message = error.getClass().getSimpleName();
            var failure = task.fail(request, message, error);
            // Unnamed programs historically forward host exceptions by identity.
            done.failure(failure.getTrace().isEmpty() ? error : failure.asException());
        }

        private void report(Throwable error) {
            try { errors.accept(error); }
            catch (RuntimeException reportingFailure) { reportingFailure.printStackTrace(); }
        }

        private void release() {
            if (ticket != null) ticket.waiting.set(null);
            ticket = null;
            Runnable action = cleanup;
            cleanup = null;
            if (action != null) {
                try { action.run(); }
                catch (RuntimeException failure) { report(failure); }
            }
        }

        void close() {
            task.cancel();
            request = null;
            release();
        }
    }
}
