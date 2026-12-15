package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;

import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** One serially entered state per page. Tasks interleave only across suspensions. */
public final class LuaPage implements AutoCloseable {
    private final LuaTaskHost host;
    private final LuaTaskHost.Requests requests;
    private final Consumer<Throwable> errors;
    // Accessed only on the owner executor, including during teardown.
    private Consumer<Globals> setup;
    private Globals globals;
    private PageTasks tasks;
    private Runnable beforeStateClose;
    private volatile boolean closed;

    public LuaPage(int maxActive, int maxQueued, Consumer<Throwable> errors,
                   Consumer<Globals> setup, LuaTaskHost.Requests requests) {
        this(maxActive, maxQueued, errors, setup, requests, () -> {});
    }

    public LuaPage(int maxActive, int maxQueued, Consumer<Throwable> errors,
                   Consumer<Globals> setup, LuaTaskHost.Requests requests, Runnable beforeStateClose) {
        this.setup = Objects.requireNonNull(setup);
        this.beforeStateClose = Objects.requireNonNull(beforeStateClose);
        this.requests = Objects.requireNonNull(requests);
        this.errors = Objects.requireNonNull(errors);
        host = new LuaTaskHost(maxActive, maxQueued, errors);
    }

    private Globals state() {
        if (globals != null) return globals;
        if (setup == null) throw new IllegalStateException("Page setup previously failed");
        Consumer<Globals> initialize = setup;
        setup = null; // setup may have registered listeners, never retry implicitly
        Globals candidate = LuaTaskHost.newState();
        try {
            candidate.runGuarded(() -> {
                tasks = new PageTasks(candidate, host, requests, errors);
                initialize.accept(candidate);
            });
            return globals = candidate;
        } finally {
            if (globals == null) dispose(candidate);
        }
    }

    private void dispose(Globals state) {
        Runnable cleanup = beforeStateClose;
        beforeStateClose = null;
        try {
            if (tasks != null) {
                state.runGuarded(tasks::detach);
                tasks = null;
            }
            if (cleanup != null) {
                if (state == null) cleanup.run();
                else state.runGuarded(cleanup);
            }
        } catch (RuntimeException e) {
            errors.accept(e);
        } finally {
            if (state != null) state.close();
        }
    }

    public TaskScope.Handle launch(String name, String source, long timeoutMillis,
                                   Consumer<TaskScope.Result<Object[]>> done) {
        Objects.requireNonNull(name);
        Objects.requireNonNull(source);
        return host.submit(this::state, g -> LuaTaskHost.load(g, name, source), g -> LuaValue.NONE,
                false, timeoutMillis, requests, done);
    }

    /** require runs without yielding. The returned entry closure can suspend normally. */
    public TaskScope.Handle startModule(String name, long timeoutMillis,
                                        Consumer<TaskScope.Result<Object[]>> done) {
        Objects.requireNonNull(name);
        return host.submit(this::state, g -> function(
                LuaCall.callNoYield(g.get("require"), LuaValue.valueOf(name)).arg1(), name),
                g -> LuaValue.NONE, false, timeoutMillis, requests, done);
    }

    /** Scalar event arguments only. The named function is resolved when the task starts. */
    public TaskScope.Handle call(String globalFunction, Object[] args, long timeoutMillis,
                                 Consumer<TaskScope.Result<Object[]>> done) {
        Objects.requireNonNull(globalFunction);
        Object[] snapshot = args.clone();
        return host.submit(this::state, g -> function(g.rawget(LuaValue.valueOf(globalFunction)), globalFunction),
                g -> arguments(g, snapshot, false), false, timeoutMillis, requests, done);
    }

    /**
     * Void Java proxy dispatch. The registering context must keep the handler rooted in
     * this page's registry. Never inspect the handler on the caller (often UI) thread.
     */
    public void post(LuaValue handler, String method, Object[] args) {
        Objects.requireNonNull(handler);
        Objects.requireNonNull(method);
        Object[] snapshot = args == null ? new Object[0] : args.clone();
        try {
            host.submit(this::state, g -> {
                if (!PageJavaContext.owns(g, handler))
                    throw new IllegalArgumentException("Unregistered page handler");
                return function(handler.isfunction() ? handler : handler.get(method), method);
            }, g -> arguments(g, snapshot, true), true, 0, requests, result -> {
                if (result.error != null) errors.accept(result.error);
            });
        } catch (RejectedExecutionException rejected) {
            // A UI listener might have read its target just before invalidation.
            if (!closed) errors.accept(rejected);
        }
    }

    private static LuaFunction function(LuaValue target, String name) {
        if (target instanceof LuaFunction fn) return LuaAsync.entry(fn);
        throw new IllegalArgumentException("Missing Lua function: " + name);
    }

    private static Varargs arguments(Globals g, Object[] args, boolean javaCallback) {
        LuaValue[] values = new LuaValue[args.length];
        for (int i = 0; i < values.length; i++) {
            if (args[i] instanceof LuaValue) throw new IllegalArgumentException("Foreign Lua value");
            values[i] = javaCallback ? Coercion.toLua(g, args[i]) : LuaTaskHost.toLua(args[i]);
        }
        return Varargs.of(values);
    }

    @Override public void close() { close(() -> {}); }

    public void close(Runnable afterCleanup) {
        Objects.requireNonNull(afterCleanup);
        closed = true;
        host.close(() -> {
            setup = null;
            Globals state = globals;
            globals = null;
            try {
                dispose(state);
            } finally {
                afterCleanup.run();
            }
        });
    }
}
