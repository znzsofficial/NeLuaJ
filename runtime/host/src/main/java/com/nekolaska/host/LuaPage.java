package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import com.nekolaska.runtime.PageJavaContext;
import org.luajvm.bind.Coercion;
import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;

import java.util.Objects;
import java.util.function.Supplier;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** One serially entered state per page. Tasks interleave only across suspensions. */
public final class LuaPage implements AutoCloseable {
    /** Optional page-local request decorator. The host owns the scope and executor.
     * Binding must not start work. Only scalar requests and replies cross this boundary. */
    @FunctionalInterface
    public interface RequestExtension {
        LuaTaskHost.Requests bind(TaskScope children, Executor owner, Consumer<Throwable> errors,
                                  LuaTaskHost.Requests requests);
    }

    private final LuaTaskHost host;
    private final LuaTaskHost.Requests requests;
    private final Consumer<Throwable> errors;
    // Accessed only on the owner executor, including during teardown.
    private Consumer<Globals> setup;
    private Globals globals;
    private PageTasks tasks;
    private Runnable beforeStateClose;
    private volatile boolean closed;
    private final PageChanges changes = new PageChanges(this::submitEvent);

    public LuaPage(int maxActive, int maxQueued, Consumer<Throwable> errors,
                   Consumer<Globals> setup, LuaTaskHost.Requests requests) {
        this(maxActive, maxQueued, errors, setup, requests, () -> {});
    }

    public LuaPage(int maxActive, int maxQueued, Consumer<Throwable> errors,
                   Consumer<Globals> setup, LuaTaskHost.Requests requests, Runnable beforeStateClose) {
        this(maxActive, maxQueued, errors, setup, requests, beforeStateClose, null);
    }

    public LuaPage(int maxActive, int maxQueued, Consumer<Throwable> errors,
                   Consumer<Globals> setup, LuaTaskHost.Requests requests, Runnable beforeStateClose,
                   RequestExtension extension) {
        this.setup = Objects.requireNonNull(setup);
        this.beforeStateClose = Objects.requireNonNull(beforeStateClose);
        Objects.requireNonNull(requests);
        this.errors = Objects.requireNonNull(errors);
        host = new LuaTaskHost(maxActive, maxQueued, errors, null, changes::drain);
        try {
            this.requests = extension == null ? requests : host.extend(maxActive, maxQueued, requests, extension);
        } catch (RuntimeException | Error failure) {
            host.close();
            throw failure;
        }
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
        PageTasks owned = tasks;
        tasks = null;
        try {
            if (owned != null) state.runGuarded(owned::detach);
        } catch (Exception | StackOverflowError failure) {
            errors.accept(failure);
        } finally {
            // The Java binding must be invalidated even if a task root failed
            // to detach. Both operations still need a live VM state.
            try {
                if (cleanup != null) {
                    if (state == null) cleanup.run();
                    else state.runGuarded(cleanup);
                }
            } catch (Exception | StackOverflowError failure) {
                errors.accept(failure);
            } finally {
                if (state != null) state.close();
            }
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
        return host.submit(this::state, g -> LuaTaskHost.moduleEntry(g, name),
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
    public void post(PageJavaContext.Event event) {
        Objects.requireNonNull(event);
        if (closed) return;
        try {
            if (event.latestKey() != null) changes.offer(event);
            else submitEvent(() -> event, () -> {});
        } catch (RejectedExecutionException rejected) {
            // A UI listener might have read its target just before invalidation.
            if (!closed) errors.accept(rejected);
        }
    }

    private void submitEvent(Supplier<PageJavaContext.Event> start, Runnable finished) {
        class Delivery {
            PageJavaContext.Event event;
            LuaFunction resolve(Globals g) {
                event = start.get();
                LuaValue handler = event.handler(g);
                if (handler == null) return new LuaFunction() {
                    @Override public Varargs call(Varargs args) { return LuaValue.NONE; }
                };
                String method = event.method();
                return function(handler.isfunction() ? handler : handler.get(method), method);
            }
        }
        Delivery delivery = new Delivery();
        host.submit(this::state, delivery::resolve, g -> delivery.event.detached() ? LuaValue.NONE :
                arguments(g, delivery.event.arguments(), true), true, 0, requests, result -> {
            finished.run();
            if (result.error != null) errors.accept(result.error);
        });
    }

    private static LuaFunction function(LuaValue target, String name) {
        if (target instanceof LuaFunction fn) return LuaAsync.entry(fn);
        throw new IllegalArgumentException("Missing Lua function: " + name);
    }

    static Varargs arguments(Globals g, Object[] args, boolean javaCallback) {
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
        changes.close();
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
