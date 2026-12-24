package com.nekolaska.probe;

import android.util.Log;
import com.nekolaska.compiler.LightTask;
import com.nekolaska.compiler.LightTaskRunner;
import com.nekolaska.async.TaskScope;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.bind.TrustedJava;
import org.luajvm.vm.LuaPlatform;

import java.util.Collections;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Fixed ART checks. Neither APK accepts a user program or a downloaded class. */
final class BackendProbe {
    static void run() throws Exception {
        var globals = LuaPlatform.bareGlobals();
        var context = new PageJavaContext(BackendProbe.class.getClassLoader(),
                event -> { throw new AssertionError("Unexpected proxy"); });
        try {
            globals.runGuarded(() -> {
                context.install(globals);
                TrustedJava.install(globals);
            });
            var out = globals.withExecutionLock(() -> DynamicCases.run(globals));
            if (out.narg() != 5 || out.arg(5).tolong() != 13L || !"点7".equals(out.arg1().toJavaString())
                    || out.arg(2).checkdouble() != 4.5 || !out.arg(3).isboolean()
                    || out.arg(3).toboolean() || !out.arg(4).isnil())
                throw new AssertionError("Dynamic DEX mixed result mismatch");
        } finally {
            globals.runGuarded(context::close);
            globals.close();
        }
        Log.i("NeLuaProbe", "DYNAMIC_DEX_OK");

        var plan = LightTask.compile("local x = 7 return x * await('number')");
        int count = 1024;
        var jobs = new LightTask[count];
        var tickets = new LightTask.Waiting[count];
        var worker = Executors.newSingleThreadExecutor();
        try {
            worker.submit(() -> {
                for (int i = 0; i < count; ++i) {
                    jobs[i] = plan.fork();
                    tickets[i] = (LightTask.Waiting) jobs[i].start();
                    if (!"number".equals(tickets[i].getOperation()) || tickets[i].getSavedSlots() != 1)
                        throw new AssertionError("Unexpected suspend state");
                }
            }).get(10, TimeUnit.SECONDS);
        } finally { worker.shutdownNow(); }
        if (!worker.awaitTermination(5, TimeUnit.SECONDS)) throw new AssertionError("Worker still live");
        if (!jobs[0].cancel()) throw new AssertionError("Cancel failed");
        try {
            jobs[0].resume(tickets[0], Collections.singletonList(1L));
            throw new AssertionError("Accepted cancelled ticket");
        } catch (IllegalStateException expected) { /* stale */ }
        for (int i = count - 1; i > 0; --i) {
            var result = (LightTask.Done) jobs[i].resume(tickets[i], Collections.singletonList((long) i));
            if (!Collections.singletonList(7L * i).equals(result.getValues()))
                throw new AssertionError("Resume mismatch: " + i);
        }
        Log.i("NeLuaProbe", "LIGHT_TASK_OK suspended=1024 resumed=1023 cancelled=1");
        scheduledLoop();
    }

    // A task may outlive any one registration. Deliver each reply on the timer
    // thread and require the next turn and cleanup to return to the same owner.
    private static void scheduledLoop() throws Exception {
        var owner = Executors.newSingleThreadExecutor();
        var timer = Executors.newSingleThreadScheduledExecutor();
        var done = new CompletableFuture<TaskScope.Result<Object[]>>();
        var releases = new AtomicInteger();
        try (var scope = new TaskScope(owner, timer, 1, 0, done::completeExceptionally)) {
            var runner = new LightTaskRunner(scope, owner, done::completeExceptionally);
            var program = LightTask.compile("local n=0 for i=1,5 do if i==3 then continue end " +
                    "n+=await('double',i) end return n,nil");
            Thread expected = owner.submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            runner.launch(program, 5000, (operation, args, reply) -> {
                if (Thread.currentThread() != expected || !"double".equals(operation))
                    throw new AssertionError("Wrong scheduler owner or operation");
                timer.execute(() -> reply.success(new Object[]{2L * (long) args[0]}));
                return () -> {
                    if (Thread.currentThread() != expected) throw new AssertionError("Wrong cleanup owner");
                    releases.incrementAndGet();
                };
            }, done::complete);
            var result = done.get(10, TimeUnit.SECONDS);
            if (result.status != TaskScope.Status.SUCCESS || result.value.length != 2 ||
                    !Long.valueOf(24).equals(result.value[0]) || result.value[1] != null || releases.get() != 4)
                throw new AssertionError("Scheduled loop failed", result.error);
            Log.i("NeLuaProbe", "SCHEDULED_FLOW_OK releases=4");
        } finally {
            owner.shutdown();
            timer.shutdownNow();
        }
    }
}
