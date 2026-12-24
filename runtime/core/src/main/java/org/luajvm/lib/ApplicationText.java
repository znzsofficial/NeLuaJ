package org.luajvm.lib;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaErrors;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;
import org.luajvm.core.Varargs;
import java.util.function.Function;

/** Per-state text primitives for bare application states. No loader, dump or arithmetic hooks. */
public final class ApplicationText {
    static final int BINARY_BYTES = 1024 * 1024;

    private ApplicationText() {}

    // Limit both the decoded format and the number of unpack results before parsing.
    private static LuaFunction binary(Function<Varargs, Varargs> operation) {
        return new LuaFunction() {
            @Override public Varargs call(Varargs args) {
                if (args.checkstring(1).rawlen() > 4096) throw LuaErrors.errorObject("binary format exceeds 4096 bytes");
                return operation.apply(args);
            }
        };
    }

    public static void install(Globals globals) {
        globals.set("tonumber", new BaseLib.ToNumberFn());
        globals.set("tostring", new BaseLib.ToStringFn());
        LuaTable text = new LuaTable();
        text.set("byte", new StringLib.ByteFn());
        text.set("char", new StringLib.CharFn());
        text.set("find", new StringLib.FindFn());
        text.set("format", new StringLib.FormatFn());
        text.set("gmatch", new StringLib.GmatchFn());
        text.set("gsub", new StringLib.GsubFn());
        text.set("reverse", new StringLib.ReverseFn());
        text.set("match", new StringLib.MatchFn());
        text.set("pack", binary(args -> StringFormat.strPack(args, BINARY_BYTES)));
        text.set("packsize", binary(StringFormat::strPackSize));
        text.set("unpack", binary(args -> StringFormat.strUnpack(args, BINARY_BYTES)));
        text.set("len", new StringLib.LenFn());
        text.set("lower", new StringLib.LowerFn());
        text.set("upper", new StringLib.UpperFn());
        text.set("sub", new StringLib.SubFn());
        globals.set("string", text);
        LuaTable mt = new LuaTable();
        mt.rawset(LuaValue.INDEX, text);
        globals.setTypeMetatable(LuaValue.TSTRING, mt);
    }
}
