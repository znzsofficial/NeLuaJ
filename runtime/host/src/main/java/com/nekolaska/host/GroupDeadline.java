package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** Timer-side cancellation only touches thread-safe tickets. Lua cleanup and delivery belong to the owner. */
final class GroupDeadline implements AutoCloseable {
    private final long start = System.nanoTime();
    private final long duration;
    private final Set<TaskScope.Handle> tickets = new HashSet<>();
    private final ScheduledFuture<?> alarm;
    private volatile Runnable notifyOwner;
    private boolean fired;

    GroupDeadline(long millis, ScheduledExecutorService timer, Consumer<Runnable> post, Runnable notifyOwner) {
        this.notifyOwner = notifyOwner;
        duration = TimeUnit.MILLISECONDS.toNanos(millis);
        alarm = timer.schedule(() -> expire(post), millis, TimeUnit.MILLISECONDS);
    }

    synchronized boolean expired() {
        return fired || System.nanoTime() - start >= duration;
    }

    synchronized void track(TaskScope.Handle ticket) {
        if (notifyOwner == null || expired()) ticket.cancel();
        else tickets.add(ticket);
    }

    synchronized void untrack(TaskScope.Handle ticket) { tickets.remove(ticket); }

    private void expire(Consumer<Runnable> post) {
        synchronized (this) {
            if (notifyOwner == null) return;
            fired = true;
            for (var ticket : tickets) ticket.cancel();
            tickets.clear();
        }
        post.accept(this::deliver);
    }

    private void deliver() {
        Runnable action = notifyOwner;
        if (action != null) action.run();
    }

    @Override public synchronized void close() {
        notifyOwner = null;
        alarm.cancel(false);
        tickets.clear();
    }
}
