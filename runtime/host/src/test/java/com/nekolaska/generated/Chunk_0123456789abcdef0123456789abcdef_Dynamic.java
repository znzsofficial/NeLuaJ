package com.nekolaska.generated;

import org.luajvm.core.*;

/** Test fixture matching the generated application module ABI. */
public final class Chunk_0123456789abcdef0123456789abcdef_Dynamic {
    public static Varargs run(Globals globals, Varargs args) {
        globals.set("attempts", LuaValue.valueOf(globals.get("attempts").optint(0) + 1));
        if (globals.get("fail").toboolean()) throw new LuaError("module failed");
        return globals.get("seed");
    }

    public static Varargs run(Globals globals) {
        throw new AssertionError("never replay a failed module using the legacy entry point");
    }
}
