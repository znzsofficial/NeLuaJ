package com.nekolaska.host;

import org.luajvm.core.*;
import org.luajvm.vm.LuaCall;

/** Opt-in source migration for cooperative page functions. No global aliases,
 * Android thread switches, or access to the old VM's coroutine context. */
final class PageTaskCompat extends LuaFunction {
    private final Globals state;
    private LuaFunction adapters;

    PageTaskCompat(Globals state) { this.state = state; }

    // Lua owns all captures across suspension. Reuse the exact launch, error
    // recovery and cancellation paths used by ordinary compiled page code.
    private static final String SOURCE = """
            local adapt = ...
            local new, wait, protect = __nl_async, __nl_await, __nl_try
            local launch, delay, cancel, active = Task.launch, Task.delay, Task.cancel, Task.isActive
            local function handle(h)
                local function stop() return cancel(h) end
                return {cancel = stop, gc = stop,
                        isActive = function() return active(h) end,
                        isGc = function() return not active(h) end}
            end
            local timer = new(function(ms, callback, ...)
                wait(delay(ms))
                if callback then callback(...) end
            end)
            local execute = new(function(mode, pending, callback)
                local ok, unpack = protect(function() return true, wait(pending) end,
                                           function(e) return false, e end)
                if not ok then
                    local cause = unpack()
                    if callback then
                        if mode == "task" then callback(nil, tostring(cause)) else callback(nil) end
                    end
                    error(cause, 0)
                end
                if callback then
                    if mode == "table" then callback((unpack())) else callback(unpack()) end
                end
            end)
            local function schedule(mode, work, callback, ...)
                if mode == "delay" then return handle(launch(timer(work, callback, ...))) end
                return handle(launch(execute(mode, new(work)(...), callback)))
            end
            local function task(...) return schedule(adapt(false, ...)) end
            local function xTask(...) return schedule(adapt(true, ...)) end
            return function() return task, xTask end
            """;

    @Override public LuaValue[] gcRefs() {
        return adapters == null ? new LuaValue[0] : new LuaValue[]{adapters};
    }

    @Override public Varargs call(Varargs args) {
        if (args.narg() != 1 || !"page".equals(args.checkstring(1).toJavaString()))
            throw new LuaError("Task.compat requires explicit 'page' scheduling");
        if (adapters == null) {
            LuaFunction factory = LuaTaskHost.load(state, "nelua/page-compat.lua", SOURCE);
            adapters = LuaCall.callLua(state, factory, new Arguments()).arg1().checkfunction();
        }
        return LuaCall.callLua(adapters);
    }

    /** Normalize the two argument conventions without using Lua's length
     * operator on a sequence that can contain nil values. */
    private static final class Arguments extends LuaFunction {
        @Override public Varargs call(Varargs args) {
            boolean extended = args.arg1().toboolean();
            LuaValue work = args.arg(2);
            boolean table = extended && work instanceof LuaTable;
            boolean delay = !extended && work instanceof LuaInteger;
            LuaValue callback;
            if (extended) {
                if (args.narg() > (table ? 2 : 4)) throw new LuaError("Too many xTask arguments");
                LuaValue dispatcher = table ? work.get("dispatcher") : args.arg(4);
                if (!dispatcher.isnil() && !"io".equals(dispatcher.toJavaString())
                        && !"default".equals(dispatcher.toJavaString()))
                    throw new LuaError("Unsupported xTask dispatcher");
                callback = table ? work.get("callback") : args.arg(3);
                if (table) work = work.get("task");
            } else {
                callback = args.narg() > 2 ? args.arg(args.narg()) : NIL;
            }
            if (delay && work.tolong() < 0) throw new LuaError("Negative task delay");
            if (!delay) work = LuaAsync.entry(work.checkfunction());
            if (!callback.isnil()) callback = LuaAsync.entry(callback.checkfunction());
            int count = extended ? 1 : Math.max(0, args.narg() - 3);
            LuaValue[] normalized = new LuaValue[3 + count];
            normalized[0] = valueOf(extended ? (table ? "table" : "xTask") : (delay ? "delay" : "task"));
            normalized[1] = work;
            normalized[2] = callback;
            // A Kotlin CoroutineContext cannot cross the VM boundary.
            for (int i = 0; i < count; i++) normalized[3 + i] = extended ? NIL : args.arg(3 + i);
            return Varargs.of(normalized);
        }
    }
}
