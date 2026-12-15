package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.modules.ModuleBundle;
import org.luajvm.core.*;
import org.luajvm.vm.LuaPlatform;
import org.luajvm.vm.LuaCall;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * One scope per owner. VM cancellation cannot preempt blocking Java calls.
 * No host I/O, Java bridge or nested coroutine API.
 * Registration, release and result handlers run on the host thread and must not block.
 */
public final class LuaTaskHost implements AutoCloseable {
    public interface Requests {
        /** Return an optional release action, called once on completion or cancellation. */
        Runnable register(String key, Reply reply) throws Exception;

        default Runnable register(String key, Object[] args, Reply reply) throws Exception {
            if (args.length != 0) throw new IllegalArgumentException("Unexpected request arguments");
            return register(key, reply);
        }
    }

    @FunctionalInterface
    public interface Operations extends Requests {
        @Override Runnable register(String key, Object[] args, Reply reply) throws Exception;
        @Override default Runnable register(String key, Reply reply) throws Exception {
            return register(key, new Object[0], reply);
        }
    }

    public interface Reply {
        void success(Object... values);
        void failure(Throwable cause);
    }

    private final ExecutorService serial = Executors.newSingleThreadExecutor();
    private final ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1);
    private final TaskScope scope;
    private final Consumer<Throwable> errors;
    private final ModuleBundle modules;

    public LuaTaskHost(int maxActive, int maxQueued, Consumer<Throwable> errors) {
        this(maxActive, maxQueued, errors, null);
    }

    public LuaTaskHost(int maxActive, int maxQueued, Consumer<Throwable> errors, ModuleBundle modules) {
        this.modules = modules;
        this.errors = Objects.requireNonNull(errors);
        timer.setRemoveOnCancelPolicy(true);
        scope = new TaskScope(serial, timer, maxActive, maxQueued, errors);
    }

    /** Bridge for a page request. Cancelling or timing out the request releases its worker. */
    public Runnable registerWorker(Object[] args, Reply reply) {
        Objects.requireNonNull(reply);
        if (args.length == 0 || args.length > 16 || !(args[0] instanceof String name))
            throw new IllegalArgumentException("Expected worker module and up to 15 scalars");
        TaskScope.Handle job = launchModule(name, Arrays.copyOfRange(args, 1, args.length), 0, result -> {
            if (result.status == TaskScope.Status.SUCCESS) reply.success(result.value);
            else if (result.error != null) reply.failure(result.error);
        });
        return job::cancel;
    }

    /** Resolve only a packaged entry returning a function. No page request handlers
     * are inherited, so workers cannot recursively submit to their own bounded queue. */
    public TaskScope.Handle launchModule(String name, Object[] args, long timeoutMillis,
                                         Consumer<TaskScope.Result<Object[]>> done) {
        if (modules == null || !modules.contains(name)) throw new IllegalArgumentException("Unknown worker module");
        if (args.length > 15) throw new IllegalArgumentException("Too many worker arguments");
        Object[] snapshot = args.clone();
        for (Object value : snapshot)
            if (!scalar(value)) throw new IllegalArgumentException("Expected scalar worker arguments");
        return submit(null, g -> {
            modules.install(g);
            // Run the module initializer inside the managed coroutine, after its
            // cancellation probe is attached. Only the exported entry may suspend.
            LuaFunction runner = new LuaFunction() {
                @Override public Varargs call(Varargs input) {
                    LuaValue entry = LuaCall.callNoYield(g.get("require"), LuaValue.valueOf(name)).arg1();
                    return LuaCall.callLua(LuaAsync.entry(entry.checkfunction()), input);
                }
            };
            runner.bindGlobals(g);
            return runner;
        }, g -> {
            LuaValue[] input = new LuaValue[snapshot.length];
            for (int i = 0; i < input.length; i++) input[i] = toLua(snapshot[i]);
            return Varargs.of(input);
        }, false, timeoutMillis, (key, reply) -> {
            throw new IllegalArgumentException("Page requests unavailable in workers");
        }, done);
    }

    /** A slot covers the entire chunk, including every suspension. Queued jobs own no Lua state. */
    public TaskScope.Handle launch(String name, String source, long timeoutMillis,
                                   Requests requests, Consumer<TaskScope.Result<Object[]>> done) {
        Objects.requireNonNull(name);
        Objects.requireNonNull(source);
        return submit(null, g -> load(g, name, source), g -> LuaValue.NONE, false, timeoutMillis, requests, done);
    }

    static LuaFunction load(Globals g, String name, String source) {
        return (LuaFunction) g.loadBytes(source.getBytes(StandardCharsets.UTF_8), "@" + name, "t", g).arg1();
    }

    static Globals newState() {
        Globals globals = LuaPlatform.bareGlobals();
        globals.runGuarded(() -> {
            new org.luajvm.lib.BaseLib().installIterators(globals);
            globals.set("tostring", new org.luajvm.lib.BaseLib.ToStringFn());
            LuaControl.install(globals);
            LuaAsync.install(globals);
            LuaScopeFunctions.install(globals);
        });
        globals.runGuarded(() -> globals.set("await", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return globals.yield(args); }
        }));
        return globals;
    }

    // Both ownership models use the same admission, suspension and cancellation path.
    TaskScope.Handle submit(Supplier<Globals> page, Function<Globals, LuaFunction> entry,
                            Function<Globals, Varargs> args, boolean discardReturns, long timeoutMillis,
                            Requests requests, Consumer<TaskScope.Result<Object[]>> done) {
        Objects.requireNonNull(requests);
        return scope.submit(timeoutMillis, completion -> {
            Execution job = new Execution(completion, requests, page == null, discardReturns);
            try {
                Globals g = job.globals = page == null ? newState() : page.get();
                // Resolve callbacks and allocate arguments with this state's GC and Java context.
                // Release the lock before handing execution to the coroutine thread.
                Varargs input = g.withExecutionLock(() -> {
                    job.worker = new LuaThread(g, entry.apply(g));
                    job.worker.setCancellationProbe(completion::isDone);
                    g.registry.rawset(job.worker, LuaValue.TRUE);
                    return args.apply(g);
                });
                job.step(input);
            } catch (Exception e) {
                job.fail(e);
            }
            return job::close;
        }, done);
    }

    @Override public void close() { close(() -> {}); }

    /** The first close schedules cleanup; the callback executes on the serial thread. */
    public void close(Runnable afterCleanup) {
        Objects.requireNonNull(afterCleanup);
        scope.close(() -> {
            timer.shutdownNow();
            serial.shutdown();
            afterCleanup.run();
        });
    }

    private final class Execution {
        final TaskScope.Completion<Object[]> completion;
        final Requests requests;
        final boolean ownsState, discardReturns;
        Globals globals;
        LuaThread worker;
        Pending pending;
        boolean protectedRequest;
        Runnable release;

        Execution(TaskScope.Completion<Object[]> completion, Requests requests,
                  boolean ownsState, boolean discardReturns) {
            this.completion = completion;
            this.requests = requests;
            this.ownsState = ownsState;
            this.discardReturns = discardReturns;
        }

        void fail(Throwable failure) {
            // LuaError may retain frames and VM objects even after Globals.close().
            completion.failure(failure instanceof LuaError
                    ? new IllegalStateException(failure.getMessage()) : failure);
        }

        void step(Varargs input) throws Exception {
            if (completion.isDone()) return;
            Varargs out = worker.lua_resume(input);
            if (!out.arg1().toboolean()) {
                LuaValue problem = out.arg(2);
                // Do not invoke user metatables on the host executor.
                if (problem instanceof LuaTable table) {
                    LuaValue message = table.rawget(LuaValue.valueOf("message"));
                    if (message instanceof LuaString) problem = message;
                }
                var failure = new IllegalStateException(problem.toJavaString());
                // A cleanup error during cancellation must not replace the terminal status.
                if (!completion.failure(failure)) errors.accept(failure);
                return;
            }
            if (completion.isDone()) return;
            if ("suspended".equals(worker.auxstatus())) {
                RequestBatch batch;
                if (out.arg(2) instanceof LuaAsync.Suspension suspension) {
                    protectedRequest = true;
                    batch = suspension.requests;
                } else {
                    protectedRequest = false;
                    if (out.narg() < 2 || out.narg() > 18 || !(out.arg(2) instanceof LuaString))
                        throw new IllegalArgumentException("await expects a string key and up to 16 scalars");
                    Object[] args = new Object[out.narg() - 2];
                    for (int i = 0; i < args.length; i++) args[i] = toHost(out.arg(i + 3));
                    batch = RequestBatch.single(out.arg(2).toJavaString(), args);
                }
                pending = new Pending(this);
                try {
                    release = batch.start(requests, pending, errors, timer);
                } catch (Exception failure) {
                    // Registration and reply compete for the same one-shot ticket.
                    if (pending.owner.compareAndSet(this, null)) {
                        if (!protectedRequest) throw failure;
                        post(null, failure);
                    } else errors.accept(failure);
                }
            } else {
                Object[] result = new Object[discardReturns ? 0 : out.narg() - 1];
                for (int i = 0; i < result.length; i++) result[i] = toHost(out.arg(i + 2));
                completion.success(result);
            }
        }

        void deliver(Object[] values, Throwable failure) {
            if (completion.isDone()) return;
            try {
                releaseRequest();
                if (failure != null && !protectedRequest) {
                    fail(failure);
                    return;
                }
                step(globals.withExecutionLock(() -> {
                    if (failure != null) {
                        return Varargs.of(LuaValue.FALSE, LuaAsync.failure(globals, failure));
                    }
                    int offset = protectedRequest ? 1 : 0;
                    LuaValue[] args = new LuaValue[values.length + offset];
                    if (protectedRequest) args[0] = LuaValue.TRUE;
                    for (int i = 0; i < values.length; i++)
                        args[i + offset] = values[i] instanceof PageRows rows ? rows.toTable() : toLua(values[i]);
                    return Varargs.of(args);
                }));
            } catch (Exception e) {
                fail(e);
            }
        }

        void post(Object[] values, Throwable failure) {
            try {
                serial.execute(() -> deliver(values, failure));
            } catch (RejectedExecutionException closed) {
                if (!completion.isDone()) completion.failure(closed);
            }
        }

        void releaseRequest() {
            if (pending != null) pending.owner.set(null);
            pending = null;
            Runnable action = release;
            release = null;
            if (action != null) {
                try { action.run(); } catch (RuntimeException e) { errors.accept(e); }
            }
        }

        void close() {
            try {
                releaseRequest();
            } finally {
                try {
                    if (worker != null) worker.setCancellationProbe(null);
                    if (worker != null && "suspended".equals(worker.auxstatus())) {
                        Varargs result = worker.close();
                        if (!result.arg1().toboolean())
                            errors.accept(new IllegalStateException(result.arg(2).toJavaString()));
                    }
                } finally {
                    if (ownsState && globals != null) globals.close();
                    else if (worker != null) globals.runGuarded(() -> globals.registry.rawset(worker, LuaValue.NIL));
                }
            }
        }
    }

    /** Detached on first reply or release. An external listener cannot keep the owner alive afterward. */
    private static final class Pending implements Reply {
        final AtomicReference<Execution> owner;
        Pending(Execution job) { owner = new AtomicReference<>(job); }
        @Override public void success(Object... values) {
            Execution job = owner.getAndSet(null);
            if (job != null) job.post(values == null ? new Object[]{null} : values.clone(), null);
        }
        @Override public void failure(Throwable cause) {
            Objects.requireNonNull(cause);
            Execution job = owner.getAndSet(null);
            if (job != null) job.post(null, cause);
        }
    }

    private static boolean scalar(Object value) {
        return value == null || value instanceof String || value instanceof Boolean ||
                value instanceof Integer || value instanceof Long || value instanceof Double;
    }

    static LuaValue toLua(Object v) {
        if (v == null) return LuaValue.NIL;
        if (v instanceof String) return LuaValue.valueOf((String) v);
        if (v instanceof Boolean) return LuaValue.valueOf(((Boolean) v).booleanValue());
        if (v instanceof Integer || v instanceof Long) return LuaValue.valueOf(((Number) v).longValue());
        if (v instanceof Double) return LuaValue.valueOf(((Double) v).doubleValue());
        throw new IllegalArgumentException("Unsupported task reply value");
    }

    static Object toHost(LuaValue v) {
        if (v.isnil()) return null;
        if (v.isboolean()) return v.toboolean();
        if (v instanceof LuaInteger) return v.tolong();
        if (v instanceof LuaFloat) return v.todouble();
        if (v instanceof LuaString) return v.toJavaString();
        throw new IllegalArgumentException("Unsupported task return type: " + v.typeName());
    }
}
