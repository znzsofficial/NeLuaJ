package org.luajvm.bind;

import com.nekolaska.rules.JavaIntegral;
import org.junit.Test;
import org.luajvm.core.LuaError;
import org.luajvm.core.LuaFloat;
import org.luajvm.core.LuaValue;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class FloatingOverloadCostTest {
    private static void cost(Class<?> type, double value, int expected) {
        String label = type.getName() + " <- " + value;
        assertEquals(label, expected, JavaIntegral.target(type.getName()).scoreFloating(value));
        assertEquals(label, expected, Coercion.getCoercion(type).score(LuaFloat.valueOf(value)));
    }

    @Test public void rangeIsCheckedBeforeTruncation() {
        cost(Byte.class, -128, 32);
        cost(byte.class, -127.5, 33);
        cost(byte.class, -128.5, 288);
        cost(short.class, 32767, 32);
        cost(Short.class, 32767.5, 288);
        cost(char.class, -0.0, 34);
        cost(char.class, 65534.5, 35);
        cost(Character.class, 65535, 34);
        cost(char.class, -0.5, 288);
        cost(int.class, Integer.MIN_VALUE, 32);
        cost(int.class, 2147483647.5, 288);
        cost(long.class, -0x1p63, 32);
        // Long.MAX_VALUE rounds up to 2^63 in the original double comparison.
        cost(long.class, 0x1p63, 32);
        cost(long.class, Math.nextUp(0x1p63), 288);
        cost(long.class, Math.nextDown(-0x1p63), 288);
    }

    @Test public void floatingPrecisionAndSpecialValues() {
        cost(float.class, 1.5, 0);
        cost(double.class, 1.5, 1);
        cost(Float.class, 0.1, 256);
        cost(Double.class, 0.1, 0);
        cost(float.class, 16777217.0, 256);
        cost(double.class, 16777217.0, 1);
        cost(float.class, Double.NaN, 0);
        cost(double.class, Double.NaN, 0);
        cost(int.class, Double.NaN, 288);
        cost(float.class, Double.POSITIVE_INFINITY, 0);
        cost(double.class, Double.NEGATIVE_INFINITY, 1);
        cost(long.class, Double.POSITIVE_INFINITY, 288);
    }

    @Test public void penaltiesStillAllowConversionWhileIntegerOverflowRejects() {
        assertTrue(256 < JavaIntegral.REJECT && 288 < JavaIntegral.REJECT);
        cost(byte.class, 128.0, 288);
        assertEquals((byte) -128, Coercion.toJava(LuaFloat.valueOf(128.0), byte.class));
        assertEquals(0.1f, Coercion.toJava(LuaFloat.valueOf(0.1), float.class));
        assertEquals(JavaIntegral.REJECT, Coercion.getCoercion(byte.class).score(LuaValue.valueOf(128)));
        assertThrows(LuaError.class, () -> Coercion.toJava(LuaValue.valueOf(128), byte.class));
    }
}
