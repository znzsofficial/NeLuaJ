package com.nekolaska.generated;

import org.luajvm.core.*;

/** Test fixture matching the generated application module ABI. */
public final class Chunk_0123456789abcdef0123456789abcdef_Dynamic {
    public static Varargs run(Globals globals) {
        if (globals.get("fail").toboolean()) throw new LuaError("module failed");
        return globals.get("seed");
    }
}
