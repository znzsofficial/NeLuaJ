package com.nekolaska.compiler;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

public class HybridBudgetTest {
    @Test public void singleClassAndTotalClassBytesHaveSeparateLimits() {
        var budget = new HybridBudget(() -> false, () -> 0L);
        assertThrows(IllegalArgumentException.class, () -> budget.charge("a.lua", HybridBudget.CLASS_BYTES + 1));
        for (int i = 0; i < 4; i++) budget.charge(i + ".lua", HybridBudget.CLASS_BYTES);
        assertThrows(IllegalArgumentException.class, () -> budget.charge("extra.lua", 1));
    }

    @Test public void deadlineIsSharedAndCallerCancellationWins() {
        var clock = new AtomicLong(Long.MAX_VALUE - 100);
        var cancelled = new AtomicBoolean();
        var budget = new HybridBudget(cancelled::get, clock::get);
        clock.addAndGet(HybridBudget.TIMEOUT_NANOS - 1);
        assertFalse(budget.stopRequested());
        budget.charge("one.lua", 1);
        clock.incrementAndGet();
        assertTrue(budget.stopRequested());
        assertThrows(IllegalStateException.class, budget::check);
        cancelled.set(true);
        assertThrows(CancellationException.class, budget::check);
    }
}
