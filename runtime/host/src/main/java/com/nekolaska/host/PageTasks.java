package com.nekolaska.host;

import com.nekolaska.async.TaskScope;
import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/** Page-owned launches are siblings of the caller. Only the VM owner touches
 * queued task roots. A Lua handle cannot wait for a slot held by its caller. */
final class PageTasks {
    private static final class Handle extends LuaUserdata {
        TaskScope.Handle ticket;
        Handle(LuaFunction callback) {
            super(new Object(), callback == null ? 0 : 1);
            if (callback != null) setuservalue(callback);
        }
    }

    private final Globals state;
    private final BackgroundTasks background;
    private final Set<Handle> queued = new HashSet<>();

    PageTasks(Globals state, LuaTaskHost host, LuaTaskHost.Requests requests, Consumer<Throwable> errors) {
        this.state = state;
        LuaTable api = state.get("Task").checktable();
        var compat = new PageTaskCompat(state);
        api.set("compat", compat);
        background = new BackgroundTasks(errors);
        api.set("launch", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaValue task = args.arg1();
                LuaFunction callback = null;
                if (args.narg() == 1) {
                    LuaAsync.validate(task);
                } else if (args.narg() == 2) {
                    LuaAsync.validateRequest(task);
                    callback = LuaAsync.validateCallback(args.arg(2));
                } else throw new LuaError("Task.launch expects a task or a request and callback");
                Handle handle = new Handle(callback);
                try {
                    // The owner executor is running this page. A submitted job cannot
                    // start until control returns to it, so saturation consumes nothing.
                    handle.ticket = host.submit(() -> state, g -> handle.nuvalue == 0
                                    ? g.get("__nl_await").checkfunction() : callbackEntry(g),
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
        background.install(state, api);
    }

    private TaskScope.Handle ticket(Varargs args) {
        if (!(args.arg1() instanceof Handle handle) || handle.owner() != state)
            throw new LuaError("Expected a task handle from this page");
        return handle.ticket;
    }

    private static LuaFunction callbackEntry(Globals g) {
        LuaFunction entry = new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaFunction callback = args.checkfunction(2);
                boolean background = LuaAsync.isBackground(args.arg1());
                Varargs reply = LuaAsync.awaitReply(g, args.arg1());
                g.running.checkCancellation();
                Varargs values = reply.arg1().toboolean() ? reply.subargs(2)
                        : Varargs.of(NIL, reply.arg(2).checktable().rawget(valueOf("message")));
                if (background) LuaCall.callLua(callback, values);
                else LuaCall.callNoYield(callback, values);
                return NONE;
            }
        };
        entry.bindGlobals(g);
        return entry;
    }

    private Varargs take(Handle handle) {
        LuaValue task = state.registry.rawget(handle);
        state.registry.rawset(handle, LuaValue.NIL);
        queued.remove(handle);
        if (handle.nuvalue == 0) return task;
        // Move the callback from the queued registry key onto the worker's Lua stack.
        LuaValue callback = handle.getuservalue();
        handle.setuservalue(LuaValue.NIL);
        return Varargs.of(task, callback);
    }

    // Scope close suppresses result handlers, including those for queued jobs.
    void detach() {
        background.close();
        for (Handle handle : queued) {
            if (handle.nuvalue != 0) handle.setuservalue(LuaValue.NIL);
            state.registry.rawset(handle, LuaValue.NIL);
        }
        queued.clear();
    }
}
