package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupDeadlineTest {
    private static final class Ticket implements TaskScope.Handle {
        volatile boolean cancelled;
        public boolean cancel() { cancelled = true; return true; }
        public boolean isDone() { return cancelled; }
    }

    @Test public void pausedOwnerDoesNotDelayTicketCancellationOrReviveDiscardedAlarm() throws Exception {
        var timer = new ScheduledThreadPoolExecutor(1);
        try {
            var posts = new LinkedBlockingQueue<Runnable>();
            var count = new AtomicInteger();
            var deadline = new GroupDeadline(50, timer, posts::add, count::incrementAndGet);
            var first = new Ticket();
            deadline.track(first);
            Runnable queued = posts.poll(5, TimeUnit.SECONDS);
            assertNotNull(queued);
            assertTrue(first.cancelled);
            assertTrue(deadline.expired());
            var late = new Ticket();
            deadline.track(late);
            assertTrue(late.cancelled);
            deadline.close();
            queued.run();
            assertEquals(0, count.get());
        } finally { timer.shutdownNow(); }
    }

    @Test public void completionDisarmsTheTimerAndDropsOldTickets() {
        var timer = new ScheduledThreadPoolExecutor(1);
        timer.setRemoveOnCancelPolicy(true);
        try {
            var deadline = new GroupDeadline(30000, timer, r -> fail(), () -> fail());
            var ticket = new Ticket();
            deadline.track(ticket);
            deadline.untrack(ticket);
            deadline.close();
            assertTrue(timer.getQueue().isEmpty());
            assertFalse(ticket.cancelled);
        } finally { timer.shutdownNow(); }
    }
}
