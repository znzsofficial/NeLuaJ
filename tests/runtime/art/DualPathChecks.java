package com.nekolaska.probe;

import java.util.Base64;
import org.luajvm.core.LuaFunction;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaPlatform;

/** The JVM result comes from a direct call to the D8-translated class. */
abstract class DualPathChecks {
    static void check(String name, long expected, long compiled, String encoded) {
        var g = LuaPlatform.bareGlobals();
        try {
            byte[] chunk = Base64.getDecoder().decode(encoded);
            var fn = (LuaFunction) g.loadBytes(chunk, "@" + name, "b", g).arg1();
            var out = g.invoke(fn, LuaValue.NONE);
            if (out.narg() != 1 || !(out.arg1() instanceof LuaInteger) ||
                    !Long.toString(expected).equals(out.arg1().toJavaString()) || compiled != expected) {
                throw new AssertionError(name + " expected " + expected + " VM=" + out.arg1() + " DEX=" + compiled);
            }
            System.out.println("VM_DEX_OK " + name + " " + compiled);
        } finally {
            g.close();
        }
    }
}
