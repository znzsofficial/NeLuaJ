package com.nekolaska.probe;

import com.nekolaska.compiler.PhoneBuild;
import com.nekolaska.config.ModuleSelection;
import com.nekolaska.async.TaskScope;
import com.nekolaska.host.LuaPage;
import com.nekolaska.host.LuaTaskHost;
import com.nekolaska.host.OwnerLuaPage;
import com.nekolaska.modules.ModuleBundle;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Fixed input only. One disposable ART process, no Activity, UI or network. */
public final class RuntimePressure {
    private static final String PAGE = """
            local rows = {}
            for i=1,128 do rows[i]={value=i} end
            local trace = ''
            function onResume() trace = trace .. 'R' end
            function onPause() trace = trace .. 'P' end
            function onDestroy() print(trace .. 'D', rows[128].value) end
            """;

    private static void cycle(ModuleBundle bundle, List<WeakReference<Globals>> observed) {
        int[] calls = new int[2];
        try (var page = new OwnerLuaPage(g -> {
            observed.add(new WeakReference<>(g));
            bundle.install(g);
            g.set("print", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    if (!"RPD".equals(args.arg1().checkJavaString()) || args.arg(2).tolong() != 128)
                        throw new AssertionError("Page state");
                    calls[0]++;
                    return NONE;
                }
            });
        }, () -> calls[1]++)) {
            page.startModule("main");
            page.resume();
            page.pause();
        }
        if (calls[0] != 1 || calls[1] != 1) throw new AssertionError("Page cleanup");
    }

    private static long heap() {
        Runtime runtime = Runtime.getRuntime();
        return runtime.totalMemory() - runtime.freeMemory();
    }

    private static void sample(int pages, List<WeakReference<Globals>> observed, int baseline) throws Exception {
        sample("pages=" + pages, observed, baseline);
    }

    private static void sample(String stage, List<WeakReference<Globals>> observed, int baseline) throws Exception {
        long before = heap();
        System.gc();
        Thread.sleep(100);
        long after = heap();
        int alive = 0;
        for (var ref : observed) if (ref.get() != null) alive++;
        int registered = LuaTable.activeGlobalsCount();
        System.out.println("PRESSURE " + stage + " heap_before=" + before + " heap_after=" + after
                + " weak_alive=" + alive + " active=" + registered);
        if (registered != baseline) throw new AssertionError("Expected " + baseline + " live states");
    }

    private static long cancelLoop(int trial) throws Exception {
        CountDownLatch running = new CountDownLatch(1);
        AtomicLong request = new AtomicLong();
        var task = new FutureTask<Long>(() -> {
            Globals g = LuaPlatform.bareGlobals();
            try {
                g.runGuarded(() -> {
                    var guard = new LuaTable();
                    guard.setmetatable(g.execute("return {__close=function() trace=trace..'C' end}").arg1());
                    g.set("guard", guard);
                });
                var function = g.execute("""
                        trace=''
                        return function()
                            local cleanup <close> = guard
                            trace='B'
                            local s=0
                            for i=1,50000000 do s=s+i end
                            trace=trace..'A'
                            return s
                        end
                        """).arg1().checkfunction();
                var worker = g.withExecutionLock(() -> new LuaThread(g, function));
                int[] polls = {0};
                long[] seen = {0};
                worker.setCancellationProbe(() -> {
                    if (++polls[0] == 12) running.countDown();
                    if (request.get() == 0) return false;
                    if (seen[0] == 0) seen[0] = System.nanoTime();
                    return true;
                });
                worker.lua_resume(LuaValue.NONE);
                long stopped = System.nanoTime();
                if (seen[0] == 0 || !"dead".equals(worker.auxstatus()) ||
                        !"BC".equals(g.get("trace").checkJavaString()))
                    throw new AssertionError("Expected one cleanup and no loop completion");
                long latency = stopped - request.get();
                System.out.println("PRESSURE cancel=" + trial + " polls=" + polls[0]
                        + " notice_ns=" + (seen[0] - request.get()) + " return_ns=" + latency);
                return latency;
            } finally {
                running.countDown();
                g.close();
            }
        });
        Thread driver = new Thread(task, "vm-pressure");
        driver.setDaemon(true);
        driver.start();
        try {
            if (!running.await(10, TimeUnit.SECONDS)) throw new AssertionError("No VM progress");
            request.set(System.nanoTime());
            return task.get(10, TimeUnit.SECONDS);
        } finally {
            request.compareAndSet(0, System.nanoTime());
        }
    }

    private static final class Suspensions {
        final LinkedBlockingQueue<Throwable> errors = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<LuaTaskHost.Reply> replies = new LinkedBlockingQueue<>();
        final LinkedBlockingQueue<TaskScope.Result<Object[]>> results = new LinkedBlockingQueue<>();
        final AtomicInteger releases = new AtomicInteger();
        final LuaPage page;
        final long deadline;

        Suspensions(List<WeakReference<Globals>> observed, long deadline) {
            this.deadline = deadline;
            page = new LuaPage(1, 1, errors::add, g -> observed.add(new WeakReference<>(g)), (key, reply) -> {
                replies.add(reply);
                return releases::incrementAndGet;
            });
        }

        long waitNanos() {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) throw new AssertionError("Stress time budget exceeded");
            return Math.min(remaining, TimeUnit.SECONDS.toNanos(5));
        }

        <T> T next(LinkedBlockingQueue<T> queue) throws InterruptedException {
            T value = queue.poll(waitNanos(), TimeUnit.NANOSECONDS);
            if (value == null) throw new AssertionError("Missing page event", errors.peek());
            return value;
        }

        TaskScope.Handle launch() {
            return page.launch("pulse.lua", """
                    local block = {}
                    for i=1,128 do block[i]=i end
                    local delta = await('pulse')
                    hits = (hits or 0) + delta
                    return hits, block[128]
                    """, 0, results::add);
        }

        void finish(int expectedReleases) throws InterruptedException {
            var closed = new CountDownLatch(1);
            page.close(closed::countDown);
            if (!closed.await(waitNanos(), TimeUnit.NANOSECONDS)) throw new AssertionError("Page close timeout");
            if (releases.get() != expectedReleases || !errors.isEmpty() || !results.isEmpty() || !replies.isEmpty())
                throw new AssertionError("Unexpected cleanup, releases=" + releases.get(), errors.peek());
        }
    }

    private static void stress(int baseline) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
        List<WeakReference<Globals>> observed = new ArrayList<>();
        var active = new Suspensions(observed, deadline);
        int launched = 0;
        try {
            for (int i=1; i<=120; i++) {
                var job = active.launch();
                launched++;
                var reply = active.next(active.replies);
                boolean cancel = (i & 1) == 1;
                if (cancel) {
                    if (!job.cancel()) throw new AssertionError("Pending request already finished");
                } else reply.success(1L);
                var result = active.next(active.results);
                if (cancel) {
                    if (result.status != TaskScope.Status.CANCELLED) throw new AssertionError(result.status);
                } else if (result.status != TaskScope.Status.SUCCESS ||
                        !Arrays.equals(result.value, new Object[]{(long)i / 2, 128L})) {
                    throw new AssertionError("Wrong shared page state at " + i, result.error);
                }
                // Neither a cancelled request nor a completed one can resume the next coroutine.
                reply.success(1000L);
                if (i % 30 == 0) sample("async_tasks=" + i, observed, baseline + 1);
            }
        } finally {
            active.finish(launched);
        }
        sample("async_closed=1", observed, baseline);

        // Keep detached replies alive while requesting GC, like a slow external service.
        var late = new ArrayList<LuaTaskHost.Reply>();
        for (int i=1; i<=20; i++) {
            var pending = new Suspensions(observed, deadline);
            try {
                pending.launch();
                late.add(pending.next(pending.replies));
            } finally {
                pending.finish(1);
            }
            late.get(i-1).success(1000L);
            if (!pending.errors.isEmpty() || !pending.results.isEmpty())
                throw new AssertionError("Delivery after page close", pending.errors.peek());
            if (i % 5 == 0) sample("pending_closed=" + i, observed, baseline);
        }
        System.out.println("PRESSURE stress_done success=60 cancelled=60 closed_pending=" + late.size());
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 && !(args.length == 2 && args[1].equals("stress")))
            throw new IllegalArgumentException("RuntimePressure <root> [stress]");
        var image = PhoneBuild.compile(new File(args[0]), Map.of("main.lua", PAGE.getBytes(UTF_8)),
                ModuleSelection.VM, () -> false);
        if (image.dex() != null || !image.assets().containsKey("assets/main.luac")) throw new AssertionError(image.report());
        var bundle = ModuleBundle.packaged(path -> new ByteArrayInputStream(image.assets().get("assets/" + path)),
                RuntimePressure.class.getClassLoader());
        int baseline = LuaTable.activeGlobalsCount();
        List<WeakReference<Globals>> observed = new ArrayList<>(100);
        for (int i=0; i<5; i++) cycle(bundle, observed);
        observed.clear();
        sample(0, observed, baseline);
        for (int i=1; i<=100; i++) {
            cycle(bundle, observed);
            if (i % 20 == 0) sample(i, observed, baseline);
        }
        long[] duration = new long[7];
        for (int i=0; i<duration.length; i++) duration[i] = cancelLoop(i);
        Arrays.sort(duration);
        if (LuaTable.activeGlobalsCount() != baseline) throw new AssertionError("Worker cleanup");
        if (args.length == 2) stress(baseline);
        System.out.println("PRESSURE PASS cancel_p50_ns=" + duration[3] + " cancel_max_ns=" + duration[6]);
    }
}
