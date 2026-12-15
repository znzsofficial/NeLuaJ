package com.nekolaska.runtime;

import org.junit.Test;
import org.luajvm.LuaStandard;
import org.luajvm.bind.Coercion;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaCall;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** The same Lua integer class can require different Java signatures on every call. */
public class OverloadResolutionTest {
    public static final class Target {
        private final String signature;

        public Target(int n) { signature = "int " + n; }
        public Target(long n) { signature = "long " + n; }
        public String signature() { return signature; }
        public String pick(int n) { return "int " + n; }
        public String pick(long n) { return "long " + n; }
        public int narrow(int n) { return n; }
        public String boxed(Object value) { return value.getClass().getSimpleName(); }
    }

    private static void check(String script, String... expected) {
        var g = LuaStandard.standardGlobalsWithJava();
        try {
            String source = "local name='" + Target.class.getName() + "'\n" + script;
            var input = new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
            var chunk = g.load(input, "@overload.lua", "t", g).arg(1);
            var results = LuaCall.callLua(chunk);
            assertEquals(expected.length, results.narg());
            for (int i = 0; i < expected.length; i++) {
                assertEquals("return " + (i + 1), expected[i], results.arg(i + 1).toJavaString());
            }
        } finally {
            g.close();
        }
    }

    @Test public void checkedIntegerConversionIncludesBoxedAndUnsignedCharTargets() {
        assertEquals((byte) -128, Coercion.toJava(LuaValue.valueOf(-128), Byte.class));
        assertEquals((short) 32767, Coercion.toJava(LuaValue.valueOf(32767), short.class));
        assertEquals((char) 65535, Coercion.toJava(LuaValue.valueOf(65535), char.class));
        assertThrows(LuaError.class, () -> Coercion.toJava(LuaValue.valueOf(128), byte.class));
        assertThrows(LuaError.class, () -> Coercion.toJava(LuaValue.valueOf(-32769), Short.class));
        assertThrows(LuaError.class, () -> Coercion.toJava(LuaValue.valueOf(-1), Character.class));
    }

    @Test public void integerBoundariesAndSingleSignatureGuard() {
        check("""
                local t = luajava.newInstance(name, 0)
                local ok = pcall(function() t.narrow(2147483648) end)
                return t.pick(2147483647), t.pick(-2147483648), t.pick(-2147483649),
                    t.boxed(2147483647), t.boxed(2147483648), ok, t.narrow(9)
                """, "int 2147483647", "int -2147483648", "long -2147483649", "Integer", "Long", "false", "9");
    }

    @Test public void methodRescoresBothDirections() {
        String setup = "local t=luajava.newInstance(name,1)\n";
        check(setup + "return t.pick(1), t.pick(4294967297), t.pick(1)",
                "int 1", "long 4294967297", "int 1");
        check(setup + "return t.pick(4294967297), t.pick(1)", "long 4294967297", "int 1");
    }

    @Test public void constructorRescoresBothDirections() {
        String setup = "local function make(n) return luajava.newInstance(name,n).signature() end\n";
        check(setup + "return make(1), make(4294967297)", "int 1", "long 4294967297");
        check(setup + "return make(4294967297), make(1)", "long 4294967297", "int 1");
    }

    @Test public void stringBuilderPreservesWideIntegerAfterNarrowAppend() {
        check("""
                local b = luajava.newInstance('java.lang.StringBuilder')
                b.append(1)
                b.append(4294967297)
                return b.toString()
                """, "14294967297");
    }
}
