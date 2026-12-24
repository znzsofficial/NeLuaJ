package com.nekolaska.probe;

import android.util.Log;
import com.nekolaska.async.TaskScope;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.compiler.LightTaskRunner;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Driver-thread ART observations. Process-wide Java heap and wall-clock latency
 * are descriptive only. Correctness checks cover each individual invocation. */
final class LightMetrics {
    private static final int JOBS = 256, ROUNDS = 3;

    static void run() throws Exception {
        var program = LightTask.compile("local n=await('start') return n + await('hold',n)");
        var owner = Executors.newSingleThreadExecutor();
        var timer = Executors.newSingleThreadScheduledExecutor();
        var error = new AtomicReference<Throwable>();
        var closed = new CountDownLatch(1);
        var scope = new TaskScope(owner, timer, JOBS, 0, error::set);
        try {
            var runner = new LightTaskRunner(scope, owner, error::set);
            long[] before = new long[ROUNDS], active = new long[ROUNDS];
            long[] held = new long[ROUNDS], after = new long[ROUNDS];
            long[] latency = new long[ROUNDS * JOBS];
            sample(owner, runner, program, 32); // Warm classes, executor and both request paths.
            int releases = 0;
            for (int i = 0; i < ROUNDS; i++) {
                var sample = sample(owner, runner, program, JOBS);
                before[i] = sample.before;
                active[i] = sample.active;
                held[i] = sample.held;
                after[i] = sample.after;
                System.arraycopy(sample.elapsed, 0, latency, i * JOBS, JOBS);
                for (int count : sample.released) releases += count;
            }
            if (error.get() != null) throw new AssertionError("Light task scheduler failure", error.get());
            Arrays.sort(latency);
            Log.i("NeLuaProbe", "LIGHT_METRICS_OK jobs=" + JOBS + " rounds=" + ROUNDS +
                    " heapKiB_median baseline=" + medianKiB(before) + " active=" + medianKiB(active) +
                    " suspended=" + medianKiB(held) + " cancelled=" + medianKiB(after) +
                    " cancelToDeliveryUs p50=" + percentileUs(latency, 50) +
                    " p95=" + percentileUs(latency, 95) + " p99=" + percentileUs(latency, 99) +
                    " released=" + releases);
        } finally {
            scope.close(closed::countDown);
            try {
                if (!closed.await(5, TimeUnit.SECONDS)) throw new AssertionError("Metrics cleanup timed out");
            } finally {
                owner.shutdownNow();
                timer.shutdownNow();
            }
        }
    }

    private static long heap() {
        // A collection request is a hint only. Never request one inside the cancellation window.
        Runtime runtime = Runtime.getRuntime();
        runtime.gc();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static long medianKiB(long[] values) {
        Arrays.sort(values);
        return values[values.length / 2] / 1024;
    }

    private static long percentileUs(long[] sorted, int percentile) {
        return TimeUnit.NANOSECONDS.toMicros(sorted[(sorted.length * percentile + 99) / 100 - 1]);
    }

    private static final class Sample {
        long before, active, held, after;
        final long[] elapsed;
        final int[] released;
        Sample(int size) {
            elapsed = new long[size];
            released = new int[size];
        }
    }

    private static Sample sample(ExecutorService owner, LightTaskRunner runner, LightTask program, int count)
            throws Exception {
        var sample = new Sample(count);
        var handles = new TaskScope.Handle[count];
        var held = new CountDownLatch(count);
        var delivered = new CountDownLatch(count);
        var started = new long[count];
        var ok = new boolean[count];
        sample.before = heap();
        // Admit the whole batch on its owner. TaskScope drains all registrations
        // before that owner can run the first posted continuation.
        owner.submit(() -> {
            for (int i = 0; i < count; i++) {
                int id = i;
                handles[i] = runner.launch(program, 0, (op, args, reply) -> {
                    if ("start".equals(op)) {
                        reply.success(new Object[]{(long) id});
                        if (id == count - 1) sample.active = heap(); // All jobs runnable.
                        return null;
                    }
                    if (!"hold".equals(op) || args.length != 1 || !Long.valueOf(id).equals(args[0]))
                        throw new IllegalStateException("Incorrect light task resume");
                    held.countDown();
                    return () -> sample.released[id]++;
                }, result -> {
                    sample.elapsed[id] = System.nanoTime() - started[id];
                    ok[id] = result.status == TaskScope.Status.CANCELLED && sample.released[id] == 1;
                    delivered.countDown();
                });
            }
        }).get(10, TimeUnit.SECONDS);
        if (!held.await(10, TimeUnit.SECONDS)) throw new AssertionError("Missing suspended tasks");
        // Barriers also let the last registration and delivery return before sampling.
        sample.held = owner.submit(LightMetrics::heap).get(10, TimeUnit.SECONDS);
        for (int i = 0; i < count; i++) {
            started[i] = System.nanoTime();
            if (!handles[i].cancel()) throw new AssertionError("Cancellation lost at " + i);
            handles[i] = null;
        }
        if (!delivered.await(10, TimeUnit.SECONDS)) throw new AssertionError("Missing cancellation delivery");
        sample.after = owner.submit(LightMetrics::heap).get(10, TimeUnit.SECONDS);
        for (int i = 0; i < count; i++) {
            if (!ok[i] || sample.released[i] != 1) throw new AssertionError("Incorrect cleanup at " + i);
        }
        return sample;
    }
}
