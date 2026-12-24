package com.nekolaska.host;

import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;
import com.nekolaska.runtime.PageJavaContext;
import java.util.concurrent.TimeoutException;

/** A cold task is a one-shot value in this VM. Awaiting a Lua body stays on the
 * caller's coroutine, so it inherits the current deadline, cancellation and page. */
final class LuaAsync {
    private LuaAsync() {}

    private static final class Factory extends LuaFunction implements PageJavaContext.AsyncHandler {
        private final LuaFunction body;
        Factory(LuaFunction body) { this.body = body; }
        @Override public LuaValue[] gcRefs() { return new LuaValue[]{body}; }
        @Override public Varargs call(Varargs input) { return new Task(body, input); }
    }

    // A page entry already runs in its own managed coroutine. Invoke the body
    // there rather than constructing a task whose return value would be dropped.
    static LuaFunction entry(LuaFunction fn) {
        return fn instanceof Factory factory ? factory.body : fn;
    }

    // User values keep the closure and arguments visible to the VM collector.
    private static class Task extends LuaUserdata {
        boolean used;
        RequestBatch requests;

        Task(int slots) { super(new Object(), slots); }

        Task(LuaFunction body, Varargs args) {
            super(new Object(), args.narg() + 1);
            setuservalue(1, body);
            for (int i = 1; i <= args.narg(); i++) setuservalue(i + 1, args.arg(i));
        }

        Task(RequestBatch requests) {
            super(new Object(), 0);
            this.requests = requests;
        }

        Task(Task source) {
            super(new Object(), source.nuvalue);
            requests = source.requests;
            source.requests = null;
            for (int i = 1; i <= nuvalue; i++) {
                setuservalue(i, source.getuservalue(i));
                source.setuservalue(i, NIL);
            }
            source.used = true;
        }

        Varargs run(Globals g) {
            if (g.running instanceof OwnerEvent event) event.requireSuspendable();
            if (requests != null) {
                Varargs reply = awaitReply(g, this);
                if (!reply.arg1().toboolean()) throw new LuaError(reply.arg(2));
                return reply.subargs(2);
            }
            used = true;
            LuaFunction body = getuservalue(1).checkfunction();
            LuaValue[] args = new LuaValue[nuvalue - 1];
            for (int i = 0; i < args.length; i++) args[i] = getuservalue(i + 2);
            for (int i = 1; i <= nuvalue; i++) setuservalue(i, NIL);
            if (g.running instanceof OwnerEvent event) return event.await(body, Varargs.of(args));
            return LuaCall.callLua(body, Varargs.of(args));
        }
    }

    /** Child tasks and completed tuples live in GC-visible slots, never in a host reply. */
    static final class Gather extends Task implements OwnerEvent.Wait {
        final long timeout;

        private Gather(Gather source, long millis) {
            super(source);
            LuaTable.bindValue(Globals.currentExecution(), this);
            timeout = millis;
        }

        Gather(Varargs input) {
            super(input.narg());
            timeout = 0;
            // This userdata is mutated after suspension, including across full collections.
            LuaTable.bindValue(Globals.currentExecution(), this);
            for (int i = 1; i <= nuvalue; i++) {
                Task child = ready(input.arg(i));
                if (child.requests != null || child instanceof Gather || !(child.getuservalue(1) instanceof LuaClosure))
                    throw new LuaError("Task.gather expects individual Lua async tasks");
                for (int j = 1; j < i; j++) if (input.arg(j) == child) throw new LuaError("duplicate task");
                setuservalue(i, child);
            }
            for (int i = 1; i <= nuvalue; i++) ((Task) getuservalue(i)).used = true;
        }

        @Override Varargs run(Globals g) {
            if (!(g.running instanceof OwnerEvent event)) throw new LuaError("Task.gather requires a native async event");
            event.requireSuspendable();
            used = true;
            return event.gather(this);
        }

        LuaFunction body(int index) { return ((Task) getuservalue(index)).getuservalue(1).checkfunction(); }

        Varargs arguments(int index) {
            Task child = (Task) getuservalue(index);
            LuaValue[] args = new LuaValue[child.nuvalue - 1];
            for (int i = 0; i < args.length; i++) args[i] = child.getuservalue(i + 2);
            return Varargs.of(args);
        }

        void started(int index) {
            Task child = (Task) getuservalue(index);
            for (int i = 1; i <= child.nuvalue; i++) child.setuservalue(i, NIL);
            setuservalue(index, NIL);
        }

        Varargs results() {
            LuaValue[] values = new LuaValue[nuvalue];
            for (int i = 0; i < values.length; i++) values[i] = getuservalue(i + 1);
            return Varargs.of(values);
        }

        void clearSlots() {
            for (int i = 1; i <= nuvalue; i++) setuservalue(i, NIL);
        }
    }

    static void installGather(LuaTable api) {
        api.set("gather", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() < 1 || args.narg() > RequestBatch.LIMIT)
                    throw new LuaError("Task.gather expects 1 to " + RequestBatch.LIMIT + " Lua async tasks");
                return new Gather(args);
            }
        });
    }

    /** A typed suspension keeps the existing string-key await protocol unambiguous. */
    static final class Suspension extends LuaUserdata {
        final RequestBatch requests;
        private Suspension(RequestBatch requests) {
            super(new Object(), 0);
            this.requests = requests;
        }
    }

    private static Task ready(LuaValue value) {
        if (!(value instanceof Task task)) throw new LuaError("await expects a task");
        if (task.used) throw new LuaError("task already consumed");
        return task;
    }

    static void validate(LuaValue value) { ready(value); }

    static RequestBatch keyed(Varargs args) {
        if (args.narg() < 1 || args.narg() > 17 || !(args.arg1() instanceof LuaString))
            throw new IllegalArgumentException("await expects a string key and up to 16 scalars");
        String key = args.arg1().toJavaString();
        Object[] page = PageArguments.freeze(key, args, 1);
        if (page != null) return RequestBatch.single(key, page);
        Object[] values = new Object[args.narg() - 1];
        for (int i = 0; i < values.length; i++) values[i] = LuaTaskHost.toHost(args.arg(i + 2));
        return RequestBatch.single(key, values);
    }
    static LuaValue request(RequestBatch batch) { return new Task(batch); }
    static LuaValue background(BackgroundTasks.Job job) { return new Task(RequestBatch.background(job)); }
    static boolean isBackground(LuaValue task) {
        RequestBatch batch = ready(task).requests;
        return batch != null && !batch.grouped() && batch.single().job() != null;
    }
    static LuaValue claim(LuaValue value) { return new Task(ready(value)); }

    static Varargs awaitReply(Globals g, LuaValue value) {
        validateRequest(value);
        Task task = (Task) value;
        Suspension call = new Suspension(task.requests);
        task.used = true;
        task.requests = null;
        return g.yield(call);
    }

    static void validateRequest(LuaValue value) {
        if (ready(value).requests == null) throw new LuaError("Task.launch expects a request");
    }

    static LuaFunction validateCallback(LuaValue value) {
        if (!(value instanceof LuaFunction callback) || callback instanceof PageJavaContext.AsyncHandler)
            throw new LuaError("Task.launch expects a synchronous callback");
        return callback;
    }

    // Admission can fail. Move the request only after the scheduler accepts it.
    static void submitRequest(LuaValue value, java.util.function.Consumer<RequestBatch> submit) {
        validateRequest(value);
        Task task = (Task) value;
        submit.accept(task.requests);
        task.used = true;
        task.requests = null;
    }

    private static long millis(LuaValue value, int minimum) {
        if (!(value instanceof LuaInteger) || value.tolong() < minimum)
            throw new LuaError("expected integer milliseconds >= " + minimum);
        return value.tolong();
    }

    // Do not retain an exception or its Java object graph in the page.
    static final class RequestFailure extends LuaTable {
        final String trace, origin;
        RequestFailure(Globals g, LuaThread worker, Throwable cause) {
            super(g);
            trace = AwaitTrace.capture(worker);
            origin = AwaitTrace.origin(cause);
        }
        String diagnostic() {
            String message = rawget(valueOf("message")).toJavaString();
            if (!origin.isEmpty()) message = origin + "\n  request: " + message;
            return AwaitTrace.describe(message, trace);
        }
    }

    static LuaValue failure(Globals g, LuaThread worker, Throwable cause) {
        LuaTable error = new RequestFailure(g, worker, cause);
        String message = cause.getMessage();
        error.set("kind", LuaValue.valueOf(cause instanceof TimeoutException ? "Timeout" : "Request"));
        error.set("message", LuaValue.valueOf(message == null ? cause.getClass().getSimpleName() : message));
        LuaTable meta = new LuaTable(g);
        meta.set("__tostring", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return args.arg1().get("message"); }
        });
        return error.setmetatable(meta);
    }

    private static Task request(String path, Varargs args, int skip) {
        Object[] page = PageArguments.freeze(path, args, skip);
        if (page != null) return new Task(RequestBatch.single(path, page));
        int size = args.narg() - skip;
        if (size > 16) throw new LuaError("Task.request expects up to 16 scalars");
        Object[] values = new Object[size];
        try {
            for (int i = 0; i < size; i++) values[i] = LuaTaskHost.toHost(args.arg(i + skip + 1));
        } catch (IllegalArgumentException invalid) {
            throw new LuaError("Task.request arguments must be scalars");
        }
        return new Task(RequestBatch.single(path, values));
    }

    static final class Await extends LuaFunction {
        @Override public Varargs call(Varargs args) { return ready(args.arg1()).run(ownerGlobals); }
    }

    static void install(Globals g) {
        g.set("__nl_async", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaFunction factory = new Factory(args.checkfunction(1));
                factory.bindGlobals(g);
                return factory;
            }
        });
        var await = new Await();
        await.bindGlobals(g);
        g.set("__nl_await", await);
        LuaTable api = new LuaTable(g);
        api.set("ensureActive", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                g.running.checkCancellation();
                return NONE;
            }
        });
        api.set("delay", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() != 1) throw new LuaError("Task.delay expects milliseconds");
                return new Task(RequestBatch.delay(millis(args.arg1(), 0)));
            }
        });
        api.set("timeout", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() != 2) throw new LuaError("Task.timeout expects milliseconds and a request");
                long ms = millis(args.arg1(), 1);
                Task task = ready(args.arg(2));
                if (task instanceof Gather group && group.timeout == 0) return new Gather(group, ms);
                if (task.requests == null || task.requests.timed())
                    throw new LuaError("Task.timeout expects an untimed request or group");
                Task result = new Task(task.requests.timed(ms));
                task.used = true;
                task.requests = null;
                return result;
            }
        });
        api.set("request", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (!(args.arg1() instanceof LuaString) || args.narg() > 17)
                    throw new LuaError("Task.request expects a string key and up to 16 scalars");
                return request(args.arg1().toJavaString(), args, 1);
            }
        });
        api.set("all", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() < 1 || args.narg() > RequestBatch.LIMIT)
                    throw new LuaError("Task.all expects 1 to " + RequestBatch.LIMIT + " requests");
                Task[] tasks = new Task[args.narg()];
                RequestBatch.Request[] items = new RequestBatch.Request[tasks.length];
                for (int i = 0; i < tasks.length; i++) {
                    Task task = tasks[i] = ready(args.arg(i + 1));
                    if (task.requests == null || task.requests.grouped() || task.requests.timed())
                        throw new LuaError("Task.all expects individual Task.request values");
                    for (int j = 0; j < i; j++)
                        if (task == tasks[j]) throw new LuaError("duplicate request");
                    items[i] = task.requests.single();
                }
                // Move ownership only once every argument has passed validation.
                for (Task task : tasks) {
                    task.used = true;
                    task.requests = null;
                }
                return new Task(RequestBatch.all(items));
            }
        });
        g.set("Task", api);
        for (String path : new String[]{"permission.request", "file.pick", "file.read", "file.save", "asset.read",
                "page.input", "page.restored", "page.open", "page.finish",
                "store.get", "store.put", "store.remove", "http.get", "http.request", "http.cancel",
                "appfile.read", "appfile.write", "appfile.readBytes", "appfile.writeBytes",
                "appfile.exists", "appfile.list", "appfile.delete"}) {
            int dot = path.indexOf('.');
            String namespace = path.substring(0, dot);
            if (g.get(namespace).isnil()) g.set(namespace, new LuaTable(g));
            g.get(namespace).set(path.substring(dot + 1), new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    return request(path, args, 0);
                }
            });
        }
    }
}
