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
    private static final class Task extends LuaUserdata {
        boolean used;
        RequestBatch requests;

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
            used = true;
            if (requests != null) {
                Suspension call = new Suspension(requests);
                requests = null;
                Varargs reply = g.yield(call);
                if (!reply.arg1().toboolean()) throw new LuaError(reply.arg(2));
                return reply.subargs(2);
            }
            LuaFunction body = getuservalue(1).checkfunction();
            LuaValue[] args = new LuaValue[nuvalue - 1];
            for (int i = 0; i < args.length; i++) args[i] = getuservalue(i + 2);
            for (int i = 1; i <= nuvalue; i++) setuservalue(i, NIL);
            return LuaCall.callLua(body, Varargs.of(args));
        }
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
    static LuaValue claim(LuaValue value) { return new Task(ready(value)); }

    private static long millis(LuaValue value, int minimum) {
        if (!(value instanceof LuaInteger) || value.tolong() < minimum)
            throw new LuaError("expected integer milliseconds >= " + minimum);
        return value.tolong();
    }

    // Do not retain an exception or its Java object graph in the page.
    static LuaValue failure(Globals g, Throwable cause) {
        LuaTable error = new LuaTable(g);
        String message = cause.getMessage();
        error.set("kind", LuaValue.valueOf(cause instanceof TimeoutException ? "Timeout" : "Request"));
        error.set("message", LuaValue.valueOf(message == null ? cause.getClass().getSimpleName() : message));
        LuaTable meta = new LuaTable(g);
        meta.set("__tostring", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return args.arg1().get("message"); }
        });
        return error.setmetatable(meta);
    }

    static void install(Globals g) {
        g.set("__nl_async", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaFunction factory = new Factory(args.checkfunction(1));
                factory.bindGlobals(g);
                return factory;
            }
        });
        g.set("__nl_await", new LuaFunction() {
            @Override public Varargs call(Varargs args) { return ready(args.arg1()).run(g); }
        });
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
                Object[] values = new Object[args.narg() - 1];
                try {
                    for (int i = 0; i < values.length; i++) values[i] = LuaTaskHost.toHost(args.arg(i + 2));
                } catch (IllegalArgumentException invalid) {
                    throw new LuaError("Task.request arguments must be scalars");
                }
                return new Task(RequestBatch.single(args.arg1().toJavaString(), values));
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
    }
}
