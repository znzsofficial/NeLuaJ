package com.nekolaska.probe;

import android.util.Log;
import com.nekolaska.async.TaskScope;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.light.LightPageTasks;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Run on the probe driver. One Lua coroutine owns a batch of stackless jobs.
 * Timings and process heap figures are observations, never pass/fail limits. */
final class PageMetrics {
    private static final int WIDTH = 8, ROUNDS = 12;
    private static final String SOURCE = source();

    private static String source() {
        var jobs = new java.util.StringJoiner(",");
        for (int i = 1; i <= WIDTH; i++) jobs.add("job(" + i + ")");
        return String.format(java.util.Locale.ROOT, """
            local function job(i) return Task.request('light', 'double', i) end
            local sum = 0
            for round = 1, %d do
                local rows = {__nl_await(Task.all(%s))}
                for i = 1, %d do
                    if rows[i] ~= 2*i+1 then error('wrong reply order') end
                    sum = sum + rows[i]
                end
            end
            return sum
            """, ROUNDS, jobs, WIDTH);
    }

    private record Wait(String key, long value, LuaTaskHost.Reply reply, long arrival) {}
    private final ArrayBlockingQueue<Wait> requests = new ArrayBlockingQueue<>(WIDTH);
    private final ArrayBlockingQueue<TaskScope.Result<Object[]>> results = new ArrayBlockingQueue<>(2);
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicInteger released = new AtomicInteger();
    private final long[] timings = new long[WIDTH * ROUNDS];
    private long deadline;
    private long heldHeap, closeTime;
    private int heldThreads;

    static void run() throws Exception {
        var sample = new PageMetrics();
        var program = LightTask.compile("local n=await('light.input') local x=await('read',n) " +
                "return await('finish',x+n)");
        var tasks = new LightPageTasks(Collections.singletonMap("double", program), 10000);
        int baselineThreads = threads();
        long baselineHeap = heapKiB();
        sample.exercise(tasks);
        long closedHeap = heapKiB();
        Arrays.sort(sample.timings);
        int n = sample.timings.length;
        Log.i("NeLuaProbe", "PAGE_METRICS_OK width=" + WIDTH + " resumed=" + n +
                " cancelled=" + WIDTH + " released=" + sample.released.get() +
                " replyToNextWaitUs p50=" + TimeUnit.NANOSECONDS.toMicros(sample.timings[(n - 1) / 2]) +
                " p95=" + TimeUnit.NANOSECONDS.toMicros(sample.timings[(95 * n + 99) / 100 - 1]) +
                " closeUs=" + TimeUnit.NANOSECONDS.toMicros(sample.closeTime) +
                " heapKiB(before/held/closed)=" + baselineHeap + "/" + sample.heldHeap + "/" + closedHeap +
                " LuaCoroutine(before/held/closed)=" + baselineThreads + "/" + sample.heldThreads + "/" + threads());
    }

    private void exercise(LightPageTasks tasks) throws Exception {
        var closed = new CountDownLatch(1);
        LuaTaskHost.Operations provider = (key, args, reply) -> {
            if (args.length != 1 || !(args[0] instanceof Long value))
                throw new IllegalArgumentException("Missing program argument");
            requests.add(new Wait(key, value, reply, System.nanoTime()));
            return released::incrementAndGet;
        };
        deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        try (var page = new LuaPage(WIDTH, 0, failure::set, g -> {}, provider, () -> {}, tasks)) {
            page.launch("batch.lua", SOURCE, 15000, results::add);
            for (int round = 0; round < ROUNDS; round++) {
                Wait[] reads = take("read", 1);
                if (round == 0) {
                    heldThreads = threads();
                    heldHeap = heapKiB();
                }
                // Replies originate on this driver, deliberately out of Lua argument order.
                for (int i = WIDTH - 1; i >= 0; i--) {
                    timings[round * WIDTH + i] = System.nanoTime();
                    reads[i].reply.success(reads[i].value);
                    reads[i].reply.success(-1L);
                }
                Wait[] finishes = take("finish", 2);
                for (int i = 0; i < WIDTH; i++) {
                    int index = round * WIDTH + i;
                    timings[index] = finishes[i].arrival - timings[index];
                    finishes[i].reply.success(finishes[i].value + 1);
                }
            }
            var result = results.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            long expected = (long) ROUNDS * WIDTH * (WIDTH + 2);
            if (result == null || result.status != TaskScope.Status.SUCCESS || result.value.length != 1 ||
                    !Long.valueOf(expected).equals(result.value[0]) || released.get() != 2 * timings.length)
                throw new AssertionError("Page batch failed", result == null ? failure.get() : result.error);

            page.launch("cancel.lua", SOURCE, 15000, results::add);
            Wait[] stale = take("read", 1);
            long start = System.nanoTime();
            page.close(closed::countDown);
            if (!closed.await(deadline - start, TimeUnit.NANOSECONDS))
                throw new AssertionError("Page cleanup did not complete");
            closeTime = System.nanoTime() - start;
            for (Wait wait : stale) wait.reply.success(99L);
            if (released.get() != 2 * timings.length + WIDTH || !requests.isEmpty() || !results.isEmpty()
                    || failure.get() != null)
                throw new AssertionError("Late callback or cleanup mismatch", failure.get());
        }
    }

    private Wait[] take(String key, int scale) throws InterruptedException {
        Wait[] batch = new Wait[WIDTH];
        for (int i = 0; i < WIDTH; i++) {
            Wait wait = requests.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (wait == null) throw new AssertionError("Missing " + key,
                    results.peek() == null ? failure.get() : results.peek().error);
            int index = (int) (wait.value / scale) - 1;
            if (!key.equals(wait.key) || index < 0 || index >= WIDTH || wait.value != (index + 1L) * scale ||
                    batch[index] != null) throw new AssertionError("Unexpected page request " + wait.key);
            batch[index] = wait;
        }
        return batch;
    }

    private static int threads() {
        int count = 0;
        for (Thread thread : Thread.getAllStackTraces().keySet())
            if (thread.isAlive() && "LuaCoroutine".equals(thread.getName())) count++;
        return count;
    }

    private static long heapKiB() {
        Runtime runtime = Runtime.getRuntime();
        runtime.gc();
        return (runtime.totalMemory() - runtime.freeMemory()) / 1024;
    }
}
