package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import java.util.Arrays;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Shared JVM and ART fixture. Run on a test driver thread, never the UI thread. */
public final class HostProbe {
    private static void check(boolean ok, String reason) {
        if (!ok) throw new AssertionError(reason);
    }

    public static void run() throws Exception {
        BlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
        BlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        BlockingQueue<LuaTaskHost.Reply> waiting = new LinkedBlockingQueue<>();
        AtomicInteger released = new AtomicInteger();
        CountDownLatch closed = new CountDownLatch(1);
        LuaTaskHost host = new LuaTaskHost(1, 1, errors::add);
        LuaTaskHost.Requests requests = (key, reply) -> {
            if ("immediate".equals(key)) {
                reply.success(4294967297L);
                reply.failure(new Exception("duplicate"));
            } else {
                waiting.add(reply);
            }
            return released::incrementAndGet;
        };
        try {
            host.launch("probe.lua", "local a=await('immediate') return a,await('delayed')",
                    0, requests, results::add);
            LuaTaskHost.Reply reply = waiting.poll(5, TimeUnit.SECONDS);
            check(reply != null, "never suspended " + results.peek());
            reply.success("中文", null, false, null);
            reply.success("stale");
            TaskScope.Result<Object[]> out = results.poll(5, TimeUnit.SECONDS);
            check(out != null && out.status == TaskScope.Status.SUCCESS &&
                    Arrays.equals(out.value, new Object[]{4294967297L, "中文", null, false, null}),
                    "await result " + (out == null ? "missing" : out.error));
            check(released.get() == 2, "cleanup before delivery");

            host.launch("active.lua", "return await('active')", 0, requests, results::add);
            LuaTaskHost.Reply late = waiting.poll(5, TimeUnit.SECONDS);
            check(late != null, "missing active");
            host.launch("queued.lua", "return await('queued')", 0, requests, results::add);
            host.close(closed::countDown);
            check(closed.await(5, TimeUnit.SECONDS), "close timeout");
            late.success("destroyed");
            check(errors.isEmpty() && waiting.isEmpty() && results.isEmpty() && released.get() == 3,
                    "queue or callback escaped scope " + errors.peek());
        } finally {
            host.close();
        }
    }
}
