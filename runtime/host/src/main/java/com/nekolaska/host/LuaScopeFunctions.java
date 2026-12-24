package com.nekolaska.host;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import org.luajvm.vm.LuaCall;

/** Explicit receiver argument, ordinary lexical scope, no metatable changes. */
public final class LuaScopeFunctions {
    private LuaScopeFunctions() {}

    /** Install under the owning state's execution lock. */
    public static void install(Globals globals) {
        // In Lua both initialization and observation use the same explicit argument.
        LuaFunction keep = new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                LuaValue receiver = args.arg1();
                LuaCall.callLua(args.checkfunction(2), receiver);
                return receiver;
            }
        };
        globals.set("apply", keep);
        globals.set("also", keep);
        globals.set("let", new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                return LuaCall.callLua(args.checkfunction(2), args.arg1());
            }
        });
    }
}
