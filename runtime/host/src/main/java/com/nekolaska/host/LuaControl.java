package com.nekolaska.host;

import org.luajvm.core.*;
import org.luajvm.lib.BaseLib;
import org.luajvm.vm.LuaCall;

/** Private calling convention shared with the NeLua VM emitter. */
public final class LuaControl {
    private LuaControl() {}

    // Keep cleanup on the VM's close stack across yields, cancellation and failed handlers.
    // Passing the callback as __close is safe: generated closures have no formal parameters.
    private static final String FACTORY = """
            local protect, guard = ...
            return function(body, handler, cleanup)
                local finalizer <close> = cleanup and guard(cleanup)
                return protect(body, handler)
            end
            """;

    /** Call under the owning state's execution lock. */
    public static void install(Globals g) {
        BaseLib.installError(g);
        LuaFunction guard = new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaTable meta = new LuaTable(g);
                meta.set("__close", args.checkfunction(1));
                return new LuaTable(g).setmetatable(meta);
            }
        };
        LuaFunction protect = new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (g.running instanceof OwnerEvent event && event.canSuspend())
                    return event.protect(args.checkfunction(1), args.arg(2));
                return pack(g, BaseLib.tryLua(g, args.checkfunction(1), args.arg(2)));
            }
        };
        LuaFunction factory = LuaTaskHost.load(g, "nelua/control.lua", FACTORY);
        g.set("__nl_try", LuaCall.callLua(g, factory, Varargs.of(protect, guard)).arg1());
        g.set("__nl_defer", guard);
    }

    // Keep the return tuple visible to the VM collector while finally runs.
    static Varargs pack(Globals g, Varargs result) {
        LuaValue[] values = new LuaValue[Math.max(0, result.narg() - 1)];
        for (int i = 0; i < values.length; i++) values[i] = result.arg(i + 2);
        LuaFunction unpack = new LuaFunction() {
            @Override public Varargs call(Varargs ignored) { return Varargs.of(values); }
            @Override public LuaValue[] gcRefs() { return values; }
        };
        unpack.bindGlobals(g);
        return Varargs.of(result.arg1(), unpack);
    }
}
