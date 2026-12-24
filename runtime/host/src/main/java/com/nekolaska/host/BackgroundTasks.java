package com.nekolaska.host;

import java.util.function.Consumer;
import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;
import com.nekolaska.async.TaskScope;

/** Page-owned computation lane. Delivery and cancellation use the normal request lifecycle. */
final class BackgroundTasks implements AutoCloseable {
    private Consumer<Throwable> errors;
    private LuaTaskHost workers;
    BackgroundTasks(Consumer<Throwable> errors) { this.errors = errors; }

    private LuaTaskHost workers() {
        if (errors == null) throw new LuaError("Page closed");
        if (workers == null) workers = new LuaTaskHost(1, 15, errors);
        return workers;
    }

    record Job(LuaTaskHost workers, BackgroundClosure work) {
        Runnable start(LuaTaskHost.Reply reply) {
            var task = workers.submit(null, work::restore, g -> LuaValue.NONE, BackgroundClosure::pack, 0,
                    (key, ignored) -> { throw new IllegalArgumentException("后台计算不能调用页面请求"); },
                    result -> {
                        if (result.status == TaskScope.Status.SUCCESS) reply.success(result.value);
                        else if (result.error != null) reply.failure(result.error);
                    });
            return task::cancel;
        }
    }

    void install(Globals page, LuaTable api) {
        LuaFunction launch = api.get("launch").checkfunction();
        LuaFunction background = new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.narg() != 2) throw new LuaError("Task.background(work, callback)");
                var callback = LuaAsync.validateCallback(args.arg(2));
                var job = new Job(workers(), new BackgroundClosure(page, args.arg1()));
                return LuaCall.callLua(launch, Varargs.of(LuaAsync.background(job), callback));
            }
        };
        api.set("background", background);
        page.set("xTask", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                boolean table = args.arg1() instanceof LuaTable;
                if (args.narg() > (table ? 1 : 3)) throw new LuaError("Too many xTask arguments");
                LuaValue dispatcher = table ? args.arg1().get("dispatcher") : args.arg(3);
                if (!dispatcher.isnil() && !"io".equals(dispatcher.toJavaString())
                        && !"default".equals(dispatcher.toJavaString()))
                    throw new LuaError("Unsupported xTask dispatcher");
                LuaValue work = table ? args.arg1().get("task") : args.arg1();
                LuaValue callback = table ? args.arg1().get("callback") : args.arg(2);
                if (!callback.isnil()) LuaAsync.validateCallback(callback);
                return LuaCall.callLua(adapter(), Varargs.of(work, callback, valueOf(table)));
            }
            private LuaFunction wrapper;
            @Override public LuaValue[] gcRefs() { return wrapper == null ? LuaValue.NOVALS : new LuaValue[]{wrapper}; }
            private LuaFunction adapter() {
                if (wrapper == null) {
                    var factory = LuaTaskHost.load(page, "nelua/background.lua", """
                            local start, cancel, active = Task.background, Task.cancel, Task.isActive
                            return function(work, callback, firstOnly)
                                local h = start(work, function(...)
                                    if not callback then return end
                                    if firstOnly then callback((...)) else callback(...) end
                                end)
                                local function stop() return cancel(h) end
                                return {cancel=stop, gc=stop, isActive=function() return active(h) end,
                                        isGc=function() return not active(h) end}
                            end
                            """);
                    wrapper = LuaCall.callLua(factory).arg1().checkfunction();
                }
                return wrapper;
            }
        });
    }

    @Override public void close() {
        errors = null;
        if (workers != null) workers.close();
        workers = null;
    }
}
