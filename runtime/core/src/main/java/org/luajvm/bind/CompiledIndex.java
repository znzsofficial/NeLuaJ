package org.luajvm.bind;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaBoolean;
import org.luajvm.core.LuaFloat;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;
import org.luajvm.vm.LuaIndex;

/** Dynamic Class ABI for bracket operations. Short-circuit just the built-in
 * collection metamethod on a known primitive array in the current Lua state. */
public final class CompiledIndex {
    private CompiledIndex() {}

    private static boolean eligible(JavaCollection value) {
        if (value.getClass() != JavaCollection.class) return false;
        Object array = value.udatamem;
        if (!(array instanceof int[] || array instanceof double[] || array instanceof long[] ||
                array instanceof float[] || array instanceof byte[] || array instanceof short[] ||
                array instanceof char[] || array instanceof boolean[])) return false;
        Globals globals = Globals.currentExecution();
        LuaThread thread = globals == null ? null : globals.running;
        if (thread == null || thread.hookmask != 0 || thread.nCcalls >= Globals.LUAI_MAXCCALLS - 1)
            return false;
        if (value.owner() == null) LuaTable.bindValue(globals, value);
        return value.owner() == globals;
    }

    public static LuaValue get(LuaValue receiver, LuaValue key) {
        if (receiver.getClass() == LuaTable.class && key instanceof LuaInteger index) {
            LuaTable table = (LuaTable) receiver;
            LuaValue item = table.getInt(index.v);
            if (!item.isnil() || table.getmetatable() == null) return item;
        }
        if (receiver instanceof JavaCollection value && key instanceof LuaInteger index &&
                index.v >= 0 && eligible(value) && value.hasDefaultIndex()) {
            Object array = value.udatamem;
            if (array instanceof int[] a && index.v < a.length)
                return LuaInteger.valueOf(a[(int) index.v]);
            if (array instanceof double[] a && index.v < a.length)
                return LuaFloat.valueOf(a[(int) index.v]);
            if (array instanceof long[] a && index.v < a.length)
                return LuaInteger.valueOf(a[(int) index.v]);
            if (array instanceof float[] a && index.v < a.length)
                return LuaFloat.valueOf(a[(int) index.v]);
            if (array instanceof byte[] a && index.v < a.length)
                return LuaInteger.valueOf(a[(int) index.v]);
            if (array instanceof short[] a && index.v < a.length)
                return LuaInteger.valueOf(a[(int) index.v]);
            if (array instanceof char[] a && index.v < a.length)
                return LuaInteger.valueOf(a[(int) index.v]);
            if (array instanceof boolean[] a && index.v < a.length)
                return LuaValue.valueOf(a[(int) index.v]);
        }
        return LuaIndex.finishGet(receiver, key);
    }

    public static void set(LuaValue receiver, LuaValue key, LuaValue item) {
        if (receiver.getClass() == LuaTable.class && key instanceof LuaInteger index) {
            LuaIndex.finishSeti(receiver, index.v, item);
            return;
        }
        if (receiver instanceof JavaCollection value && key instanceof LuaInteger index &&
                index.v >= 0 && eligible(value) && value.hasDefaultNewIndex()) {
            Object array = value.udatamem;
            // Only bypass NumericCoercion for representable integers. In particular
            // char is an unsigned UTF-16 code unit, byte and short are signed.
            if (item instanceof LuaInteger n) {
                if (array instanceof int[] a && index.v < a.length && n.v == (int) n.v) {
                    a[(int) index.v] = (int) n.v;
                    return;
                }
                if (array instanceof long[] a && index.v < a.length) {
                    a[(int) index.v] = n.v;
                    return;
                }
                if (array instanceof byte[] a && index.v < a.length && n.v == (byte) n.v) {
                    a[(int) index.v] = (byte) n.v;
                    return;
                }
                if (array instanceof short[] a && index.v < a.length && n.v == (short) n.v) {
                    a[(int) index.v] = (short) n.v;
                    return;
                }
                if (array instanceof char[] a && index.v < a.length && n.v == (char) n.v) {
                    a[(int) index.v] = (char) n.v;
                    return;
                }
            }
            if (item instanceof LuaFloat || item instanceof LuaInteger) {
                if (array instanceof double[] a && index.v < a.length) {
                    a[(int) index.v] = item.todouble();
                    return;
                }
                if (array instanceof float[] a && index.v < a.length) {
                    // Match NumericTarget.FLOAT, including integer -> double -> float rounding.
                    a[(int) index.v] = (float) item.todouble();
                    return;
                }
            }
            if (array instanceof boolean[] a && index.v < a.length && item instanceof LuaBoolean) {
                a[(int) index.v] = item.toboolean();
                return;
            }
        }
        // Preserve the normal bounds errors, checked conversions and user hooks.
        LuaIndex.finishSet(receiver, key, item);
    }
}
