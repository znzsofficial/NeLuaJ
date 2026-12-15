package com.nekolaska.probe;

import android.util.Log;
import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaTaskHost;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Hold two actual coroutines suspended and verify the other thirty have not started. */
final class PressureProbe {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    private static void awaitWorkers(int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        do {
            int live = 0;
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if ("LuaCoroutine".equals(t.getName()) && t.isAlive()) live++;
            }
            if (live == expected) return;
            Thread.sleep(5);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("expected " + expected + " LuaCoroutine threads");
    }

    static void run() throws Exception {
        var started = new LinkedBlockingQueue<LuaTaskHost.Reply>();
        var results = new LinkedBlockingQueue<TaskScope.Status>();
        var errors = new LinkedBlockingQueue<Throwable>();
        var released = new AtomicInteger();
        var closed = new CountDownLatch(1);
        LuaTaskHost.Requests register = (key, reply) -> {
            started.add(reply);
            return released::incrementAndGet;
        };
        awaitWorkers(0);
        var host = new LuaTaskHost(2, 30, errors::add);
        try {
            TaskScope.Handle first = null;
            for (int i = 0; i < 32; i++) {
                var handle = host.launch("wait.lua", "return await('hold')", 0, register, r -> results.add(r.status));
                if (i == 0) first = handle;
            }
            var late = started.poll(5, TimeUnit.SECONDS);
            check(late != null && started.poll(5, TimeUnit.SECONDS) != null, "slots unavailable");
            awaitWorkers(2);
            check(started.isEmpty(), "excess registration");
            try {
                host.launch("extra.lua", "return 0", 0, register, r -> results.add(r.status));
                throw new AssertionError("excess task accepted");
            } catch (RejectedExecutionException expected) {
                // No timer or Lua thread should be allocated for a rejected task.
            }
            check(first.cancel(), "cancel lost");
            check(results.poll(5, TimeUnit.SECONDS) == TaskScope.Status.CANCELLED, "cancel not delivered");
            check(started.poll(5, TimeUnit.SECONDS) != null && released.get() == 1, "slot did not recycle");
            late.success("cancelled");
            host.close(closed::countDown);
            check(closed.await(5, TimeUnit.SECONDS), "host did not close");
            awaitWorkers(0);
            check(released.get() == 3 && started.isEmpty() && results.isEmpty() && errors.isEmpty(),
                    "unexpected work after close");
            Log.i("NeLuaProbe", "PRESSURE_OK submitted=32 heldWorkers=2 rejected=1 released=3 remaining=0");
        } finally {
            host.close();
        }
    }
}
