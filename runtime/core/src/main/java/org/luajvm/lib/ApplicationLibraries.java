package org.luajvm.lib;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaUserdata;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;

/** Bare page and worker states. Keep loaders, file access and Java capabilities host-owned. */
public final class ApplicationLibraries {
    private ApplicationLibraries() {}

    /** Page and worker vocabulary only. The isolated script debugger uses install()
     * and further removes the text and collection APIs. Never install all of BaseLib. */
    public static void installPage(Globals state) {
        install(state);
        state.set("pcall", new BaseLib.PcallFn());
        state.set("xpcall", new BaseLib.XpcallFn());
        state.set("rawget", new BaseLib.RawGetFn());
        state.set("rawset", new BaseLib.RawSetFn());
        state.set("rawlen", new BaseLib.RawLenFn());
        state.set("rawequal", new BaseLib.RawEqualFn());
        state.set("setmetatable", new BaseLib.SetMetatableFn());
        state.set("getmetatable", new LuaFunction() {
            private final BaseLib.GetMetatableFn inspect = new BaseLib.GetMetatableFn();
            @Override public Varargs call(Varargs args) {
                // Java wrappers may share a process-wide dispatch table. Do not let a
                // script inspect or rewrite another page's bridge through that table.
                if (args.checkvalue(1) instanceof LuaUserdata) return LuaValue.NIL;
                return inspect.call(args);
            }
        });
        state.get("string").set("rep", new StringLib.RepFn(ApplicationText.BINARY_BYTES));
    }

    public static void install(Globals state) {
        new BaseLib().installIterators(state);
        state.set("type", new BaseLib.TypeFn());
        state.set("select", new BaseLib.SelectFn());
        state.set("assert", new BaseLib.AssertFn());
        // LuaControl owns error() and preserves non-string exception objects.
        ApplicationText.install(state);
        LuaCall.callLua(new TableLib(), Varargs.of(LuaValue.valueOf("table"), state));
        LuaCall.callLua(new MathLib(), Varargs.of(LuaValue.valueOf("math"), state));
        LuaCall.callLua(new Utf8Lib(), Varargs.of(LuaValue.valueOf("utf8"), state));
    }
}
