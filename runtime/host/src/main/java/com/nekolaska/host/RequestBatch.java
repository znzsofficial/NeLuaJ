package com.nekolaska.host;

import com.nekolaska.host.LuaTaskHost.Reply;
import com.nekolaska.host.LuaTaskHost.Requests;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import java.util.function.BooleanSupplier;

/** Arguments are scalars or detached page payloads. A batch occupies one suspension
 * of its owner, never a child job that could wait for the parent's slot. */
final class RequestBatch implements OwnerEvent.Wait {
    static final int LIMIT = 16;
    record Request(String key, Object[] args, long delayMillis, BackgroundTasks.Job job) {
        Request(String key, Object[] args, long delayMillis) { this(key, args, delayMillis, null); }
        Runnable register(Requests requests, Reply reply, ScheduledExecutorService timer) throws Exception {
            if (job != null) return job.start(reply);
            if (delayMillis < 0 && args.length == 1 && args[0] instanceof PageArguments.InvalidFileArgument bad) {
                reply.success(null, bad.reason());
                return null;
            }
            if (delayMillis < 0) return requests.register(key, args, reply);
            var alarm = timer.schedule(() -> reply.success(), delayMillis, TimeUnit.MILLISECONDS);
            return () -> alarm.cancel(false);
        }
    }
    private final Request[] items;
    private final boolean grouped;
    private final long timeout;

    private RequestBatch(Request[] items, boolean grouped, long timeout) {
        this.items = items;
        this.grouped = grouped;
        this.timeout = timeout;
    }

    static RequestBatch single(String key, Object[] args) {
        return new RequestBatch(new Request[]{new Request(key, args, -1)}, false, 0);
    }
    static RequestBatch delay(long ms) {
        return new RequestBatch(new Request[]{new Request(null, null, ms)}, false, 0);
    }
    static RequestBatch background(BackgroundTasks.Job job) {
        return new RequestBatch(new Request[]{new Request(null, null, -1, job)}, false, 0);
    }
    static RequestBatch all(Request[] items) { return new RequestBatch(items, true, 0); }
    RequestBatch timed(long ms) { return new RequestBatch(items, grouped, ms); }
    boolean timed() { return timeout > 0; }
    boolean grouped() { return grouped; }
    Request single() { return items[0]; }

    Runnable start(Requests requests, Reply parent, Consumer<Throwable> errors,
                   ScheduledExecutorService timer, BooleanSupplier active) throws Exception {
        if (!timed()) return register(requests, parent, errors, timer, active);
        // Deadline and provider both claim the same one-shot reply ticket.
        var alarm = timer.schedule(() -> parent.failure(new TimeoutException("Request timed out")),
                timeout, TimeUnit.MILLISECONDS);
        try {
            Runnable release = register(requests, parent, errors, timer, active);
            return () -> {
                alarm.cancel(false);
                if (release != null) release.run();
            };
        } catch (Exception | Error failure) {
            alarm.cancel(false);
            throw failure;
        }
    }

    private Runnable register(Requests requests, Reply parent, Consumer<Throwable> errors,
                              ScheduledExecutorService timer, BooleanSupplier active) throws Exception {
        if (!active.getAsBoolean()) return null;
        if (!grouped) return single().register(requests, parent, timer);
        Join join = new Join(items.length, parent);
        Runnable[] releases = new Runnable[items.length];
        // While a provider is registering, page cancellation can settle the
        // entire job or a deadline can detach the parent before Join sees it.
        for (int i = 0; i < items.length && join.open() && active.getAsBoolean(); i++) {
            Reply child = join.child(i);
            try {
                releases[i] = items[i].register(requests, child, timer);
            } catch (Exception | StackOverflowError failure) {
                if (!join.finish(i, null, failure)) errors.accept(failure);
            }
        }
        // Executed by the owner thread on success, error, cancellation or timeout.
        return () -> {
            join.detach();
            for (Runnable release : releases) if (release != null) {
                try { release.run(); } catch (RuntimeException | StackOverflowError e) { errors.accept(e); }
            }
        };
    }

    /** Replies may race on arbitrary threads. The parent only posts to the host
     * queue. Detached listeners retain neither the VM nor intermediate rows. */
    private static final class Join {
        private final Object[] results;
        private final boolean[] seen;
        private Reply parent;
        private int remaining;

        Join(int count, Reply parent) {
            this.parent = parent;
            remaining = count;
            results = new Object[count];
            seen = new boolean[count];
        }

        Reply child(int index) {
            return new Reply() {
                @Override public boolean isActive() { return active(index); }
                @Override public void success(Object... values) {
                    finish(index, values == null || values.length == 0 ? null : values[0], null);
                }
                @Override public void failure(Throwable cause) {
                    finish(index, null, Objects.requireNonNull(cause));
                }
            };
        }

        synchronized boolean open() { return parent != null; }
        synchronized boolean active(int index) {
            return parent != null && !seen[index] && parent.isActive();
        }
        synchronized void detach() {
            parent = null;
            Arrays.fill(results, null);
        }

        synchronized boolean finish(int index, Object value, Throwable failure) {
            if (parent == null || seen[index]) return false;
            seen[index] = true;
            results[index] = value;
            if (failure != null) parent.failure(failure);
            else if (--remaining == 0) parent.success(results);
            else return true;
            detach();
            return true;
        }
    }
}
