package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.luajvm.core.*;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Page-owned launches are siblings of the caller. Only the VM owner touches
 * queued task roots. A Lua handle cannot wait for a slot held by its caller. */
final class PageTasks {
    private static final class Handle extends LuaUserdata {
        TaskScope.Handle ticket;
        Handle() { super(new Object(), 0); }
    }

    private final Globals state;
    private final Set<Handle> queued = new HashSet<>();

    PageTasks(Globals state, LuaTaskHost host, LuaTaskHost.Requests requests, Consumer<Throwable> errors) {
        this.state = state;
        LuaTable api = state.get("Task").checktable();
        api.set("compat", new PageTaskCompat(state));
        api.set("launch", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaValue task = args.arg1();
                LuaAsync.validate(task);
                Handle handle = new Handle();
                try {
                    // The owner executor is running this page. A submitted job cannot
                    // start until control returns to it, so saturation consumes nothing.
                    handle.ticket = host.submit(() -> state, g -> g.get("__nl_await").checkfunction(),
                            g -> take(handle), true, 0, requests, result -> {
                                if (queued.contains(handle)) state.runGuarded(() -> take(handle));
                                if (result.error != null) errors.accept(result.error);
                            });
                } catch (RejectedExecutionException rejected) {
                    throw new LuaError(rejected.getMessage());
                }
                try {
                    queued.add(handle);
                    state.registry.rawset(handle, LuaAsync.claim(task));
                    return handle;
                } catch (RuntimeException failure) {
                    handle.ticket.cancel();
                    throw failure;
                }
            }
        });
        api.set("cancel", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return LuaValue.valueOf(ticket(args).cancel()); }
        });
        api.set("isActive", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return LuaValue.valueOf(!ticket(args).isDone()); }
        });
    }

    private TaskScope.Handle ticket(Varargs args) {
        if (!(args.arg1() instanceof Handle handle) || handle.owner() != state)
            throw new LuaError("Expected a task handle from this page");
        return handle.ticket;
    }

    private LuaValue take(Handle handle) {
        LuaValue task = state.registry.rawget(handle);
        state.registry.rawset(handle, LuaValue.NIL);
        queued.remove(handle);
        return task;
    }

    // Scope close suppresses result handlers, including those for queued jobs.
    void detach() {
        for (Handle handle : queued) state.registry.rawset(handle, LuaValue.NIL);
        queued.clear();
    }
}
