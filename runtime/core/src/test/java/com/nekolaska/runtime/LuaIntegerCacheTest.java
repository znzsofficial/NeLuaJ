package com.nekolaska.runtime;

import org.junit.Test;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaValue;

import java.net.URL;
import java.net.URLClassLoader;

import static org.junit.Assert.*;

public class LuaIntegerCacheTest {
    @Test public void eitherClassCanBootstrapTheSharedConstants() throws Exception {
        URL output = LuaInteger.class.getProtectionDomain().getCodeSource().getLocation();
        for (String first : new String[]{"LuaInteger", "LuaValue"}) {
            try (var loader = new URLClassLoader(new URL[]{output}, ClassLoader.getPlatformClassLoader())) {
                Class.forName("org.luajvm.core." + first, true, loader);
                Class<?> value = loader.loadClass("org.luajvm.core.LuaValue");
                var box = value.getMethod("valueOf", long.class);
                assertSame(value.getField("ZERO").get(null), box.invoke(null, 0L));
                assertSame(value.getField("ONE").get(null), box.invoke(null, 1L));
                assertSame(value.getField("MINUSONE").get(null), box.invoke(null, -1L));
            }
        }
    }

    @Test public void bothFactoriesReuseOnlyBoundedNonCollectableIntegers() {
        for (int i = -128; i <= 255; i++) {
            LuaInteger boxed = LuaInteger.valueOf(i);
            assertSame(boxed, LuaInteger.valueOf((long) i));
            assertSame(boxed, LuaValue.valueOf(i));
            assertFalse(boxed.iscollectable());
            assertEquals(i, boxed.v);
        }
        for (long i : new long[]{-129, 256, Integer.MIN_VALUE, Integer.MAX_VALUE,
                (1L << 32) + 1, -(1L << 32), Long.MIN_VALUE, Long.MAX_VALUE}) {
            var a = LuaInteger.valueOf(i);
            var b = LuaValue.valueOf(i);
            assertNotSame(a, b);
            assertEquals(i, a.v);
            assertTrue(a.raweq(b));
            assertEquals(a.hashCode(), b.hashCode());
        }
    }
}
