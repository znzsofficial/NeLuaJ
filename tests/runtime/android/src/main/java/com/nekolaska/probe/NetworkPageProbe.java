package com.nekolaska.probe;

import android.util.Log;
import com.nekolaska.async.TaskScope;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.http.HttpRequests;
import com.nekolaska.light.LightPageTasks;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/** Fixed loopback fixture via adb reverse. Run only on the background probe driver. */
final class NetworkPageProbe {
    private static final String BASE = "http://127.0.0.1:18976/";
    private static final String JOB = "local function get(k) return Task.request('light','fetch',k) end ";
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private final AtomicInteger released = new AtomicInteger();
    private final AtomicInteger replies = new AtomicInteger();
    private final CountDownLatch ready = new CountDownLatch(1);
    private int pending, peak;

    static void run() throws Exception {
        String id = "?id=" + System.currentTimeMillis();
        var endpoints = new HashMap<String, String>();
        endpoints.put("ok", BASE + "ok");
        endpoints.put("miss", BASE + "miss");
        endpoints.put("slow", BASE + "slow");
        endpoints.put("drop", BASE + "drop");
        endpoints.put("retry", BASE + "retry" + id);
        endpoints.put("hold", BASE + "hold" + id);
        endpoints.put("ready", BASE + "ready" + id);
        // Task.all retains the first result per request. Check all four HTTP
        // return values in the child before reducing each response to a code.
        var program = LightTask.compile("""
                local key = await('light.input')
                local body, err, status, attempts = await('http.get', key)
                if key == 'slow' or key == 'drop' then
                    if body ~= nil or status ~= 0 or attempts ~= 2 then return -5 end
                    if key == 'slow' and err == 'timeout' then return 1 end
                    if key == 'drop' and err == 'network' then return 2 end
                    return -6
                elseif key == 'miss' then
                    if body ~= nil or err ~= 'http' then return -1 end
                else
                    if err ~= nil then return -2 end
                    if key == 'retry' and body ~= '恢复' then return -3 end
                    if key == 'ok' and body ~= 'ok' then return -4 end
                end
                return status * 10 + attempts
                """);
        var tasks = new LightPageTasks(Collections.singletonMap("fetch", program), 10000);
        var probe = new NetworkPageProbe();
        long before = heapKiB(), held, batch, close;
        long pss = android.os.Debug.getPss(), heldPss;
        try (var http = new HttpRequests(endpoints)) {
            var closed = new CountDownLatch(1);
            LuaTaskHost.Operations provider = (op, args, reply) -> {
                if (!"http.get".equals(op) || args.length != 1 || !(args[0] instanceof String key))
                    throw new IllegalArgumentException("Unexpected network operation");
                return probe.register(http, key, reply);
            };
            var calledAfterClose = new CompletableFuture<TaskScope.Result<Object[]>>();
            var page = new LuaPage(4, 0, probe.failure::set, g -> {}, provider, () -> {}, tasks);
            try {
                var completed = new CompletableFuture<TaskScope.Result<Object[]>>();
                long start = System.nanoTime();
                page.launch("http.lua", JOB +
                        "return __nl_await(Task.all(get('ok'), get('retry'), get('miss'), get('ok')))",
                        12000, completed::complete);
                var result = completed.get(13, TimeUnit.SECONDS);
                batch = System.nanoTime() - start;
                if (result.status != TaskScope.Status.SUCCESS ||
                        !Arrays.equals(result.value, new Object[]{2001L, 2002L, 4041L, 2001L}) ||
                        probe.released.get() != 4)
                    throw new AssertionError("Unexpected HTTP responses " + Arrays.toString(result.value), result.error);

                var interrupted = new CompletableFuture<TaskScope.Result<Object[]>>();
                page.launch("interrupted.lua", JOB +
                        "local a,b=__nl_await(Task.all(get('slow'),get('drop'))) " +
                        "return a,b,__nl_await(get('ok'))", 12000, interrupted::complete);
                var recovered = interrupted.get(13, TimeUnit.SECONDS);
                if (recovered.status != TaskScope.Status.SUCCESS ||
                        !Arrays.equals(recovered.value, new Object[]{1L, 2L, 2001L}))
                    throw new AssertionError("Network recovery " + Arrays.toString(recovered.value), recovered.error);
                // The server answers /ready only once /hold has arrived. This
                // proves an in-flight request without relying on a client sleep.
                page.launch("close.lua", JOB + "return __nl_await(Task.all(get('hold'), get('ready')))",
                        12000, calledAfterClose::complete);
                if (!probe.ready.await(8, TimeUnit.SECONDS)) throw new AssertionError("HTTP barrier unavailable");
                held = heapKiB();
                heldPss = android.os.Debug.getPss();
            } finally {
                long start = System.nanoTime();
                page.close(closed::countDown);
                if (!closed.await(5, TimeUnit.SECONDS)) throw new AssertionError("Page did not close");
                close = System.nanoTime() - start;
            }
            if (http.cancel("hold") || calledAfterClose.isDone() || probe.failure.get() != null ||
                    probe.released.get() != 9 || probe.replies.get() != 8 || probe.pending != 0)
                throw new AssertionError("Page left an HTTP listener or delivered after cancellation", probe.failure.get());
        }
        // Process Java heap only, without triggering a collection during the network run.
        Log.i("NeLuaProbe", "NETWORK_PAGE_OK parallel=4 retryAttempts=2 miss=404 cancelled=1 released=" +
                probe.released.get() + " peakPending=" + probe.peak + " batchMs=" +
                TimeUnit.NANOSECONDS.toMillis(batch) + " closeUs=" + TimeUnit.NANOSECONDS.toMicros(close) +
                " timeoutAndDropRecovered=true heapKiB(before/held/closed)=" + before + "/" + held + "/" + heapKiB() +
                " pssKiB=" + pss + "/" + heldPss + "/" + android.os.Debug.getPss());
    }

    private Runnable register(HttpRequests http, String key, LuaTaskHost.Reply reply) {
        peak = Math.max(peak, ++pending);
        Runnable release = http.register(key, new LuaTaskHost.Reply() {
            @Override public void success(Object... values) {
                replies.incrementAndGet();
                reply.success(values);
                if ("ready".equals(key) && Arrays.equals(values, new Object[]{"ready", null, 200, 1}))
                    ready.countDown();
            }
            @Override public void failure(Throwable problem) { reply.failure(problem); }
        });
        return () -> {
            release.run();
            pending--;
            released.incrementAndGet();
        };
    }

    private static long heapKiB() {
        Runtime runtime = Runtime.getRuntime();
        return (runtime.totalMemory() - runtime.freeMemory()) / 1024;
    }
}
