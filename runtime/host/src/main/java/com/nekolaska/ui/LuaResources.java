package com.nekolaska.ui;

import com.nekolaska.layout.ResourceCatalog;
import org.luajvm.core.*;

/** Page-local views of an immutable resource catalog. Install on the Lua owner lane. */
public final class LuaResources {
    private LuaResources() {}

    public static void install(Globals g, ResourceCatalog catalog, String locale, boolean night) {
        install(g, catalog, locale, () -> night);
    }

    static void install(Globals g, ResourceCatalog catalog, String locale, java.util.function.BooleanSupplier night) {
        LuaTable res = new LuaTable(g);
        for (String type : new String[]{"string", "color", "dimen", "drawable"}) {
            LuaTable meta = new LuaTable(g);
            meta.set("__index", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    if (!(args.arg(2) instanceof LuaString name) || name.rawlen() > 64)
                        throw new LuaError("Expected a resource name for res." + type);
                    String ref = "@" + type + "/" + name.toJavaString();
                    try {
                        Object value = catalog.resolve(ref, locale, night.getAsBoolean());
                        return value instanceof Integer n ? LuaValue.valueOf(n.longValue())
                                : LuaValue.valueOf((String) value);
                    } catch (IllegalArgumentException invalid) {
                        throw new LuaError(invalid.getMessage());
                    }
                }
            });
            meta.set("__newindex", new LuaFunction() {
                @Override public Varargs call(Varargs args) {
                    throw new LuaError("res." + type + " is read-only");
                }
            });
            meta.set("__metatable", LuaValue.valueOf(false));
            res.set(type, new LuaTable(g).setmetatable(meta));
        }
        g.set("res", res);
    }
}
