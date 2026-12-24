package org.luajvm.vm;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaFloat;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaTable;
import org.luajvm.core.LuaValue;

import static org.luajvm.vm.FlatArith.*;

/** Bounded, callback-free numeric reductions. No table or loop state is
 * changed on a miss, even if the last row is sparse or aliases the output. */
public final class TableDot {
    private TableDot() {}

    public static boolean accumulate(Globals globals, NumericFor loop, LuaValue output, LuaValue row,
                                     LuaValue column, LuaValue left, LuaValue right) {
        int i = offset(row), j = offset(column);
        if (i < 0 || j < 0 || output == left || output == right) return false;
        int length = begin(globals, loop);
        if (length == 0) return false;
        LuaTable dst = row(output, i, j);
        LuaTable a = row(left, i, length - 1);
        if (dst == null || a == null || dst == a || dst == output || dst == left || dst == right
                || !dense(right, length - 1) || !numeric(dst.array_tags[j])) return false;
        // The right column is strided, not a vector. Its outer table is already
        // checked above, but every row can have a different shape or alias dst.
        LuaTable matrix = (LuaTable) right;
        boolean integer = dst.array_tags[j] == T_INT;
        long sum = dst.array_numVals[j];
        double floating = integer ? 0 : Double.longBitsToDouble(sum);
        for (int k = 0; k < length; k++) {
            LuaTable b = checkedRow(matrix, k, j);
            if (b == null || b == dst) return false;
            byte x = a.array_tags[k], y = b.array_tags[j];
            if (!numeric(x) || !numeric(y)) return false;
            long u = a.array_numVals[k], v = b.array_numVals[j];
            if (integer && x == T_INT && y == T_INT) sum += u * v;
            else {
                if (integer) {
                    floating = sum;
                    integer = false;
                }
                floating += product(x, u, y, v);
            }
        }
        // No insertion or GC barrier for an existing non-nil numeric slot.
        dst.array_numVals[j] = integer ? sum : Double.doubleToRawLongBits(floating);
        dst.array_tags[j] = integer ? T_INT : T_FLT;
        return true;
    }

    /** Null right denotes a simple sum. A null result requests the original Lua loop. */
    public static LuaValue reduce(Globals globals, NumericFor loop, LuaValue seed, LuaValue left, LuaValue right) {
        boolean integer = seed instanceof LuaInteger;
        if (!integer && !(seed instanceof LuaFloat)) return null;
        int length = begin(globals, loop);
        if (length == 0 || !dense(left, length - 1) || right != null && !dense(right, length - 1)) return null;
        LuaTable a = (LuaTable) left, b = (LuaTable) right;
        long sum = integer ? ((LuaInteger) seed).v : 0;
        double floating = integer ? 0 : ((LuaFloat) seed).v;
        for (int k = 0; k < length; k++) {
            byte x = a.array_tags[k], y = b == null ? T_INT : b.array_tags[k];
            if (!numeric(x) || !numeric(y)) return null;
            long u = a.array_numVals[k], v = b == null ? 1 : b.array_numVals[k];
            if (integer && x == T_INT && y == T_INT) sum += u * v;
            else {
                if (integer) {
                    floating = sum;
                    integer = false;
                }
                floating += b == null ? number(x, u) : product(x, u, y, v);
            }
        }
        return integer ? LuaInteger.valueOf(sum) : LuaFloat.valueOf(floating);
    }

    private static int begin(Globals globals, NumericFor loop) {
        int length = loop.denseLength(1024);
        if (length == 0 || globals == null || Globals.currentExecution() != globals || globals.running == null
                || globals.running.hookmask != 0) return 0;
        // Poll before loading any slots. No callback may invalidate a row once hoisted.
        globals.running.pollCancellation(length);
        return globals.running.hookmask == 0 ? length : 0;
    }

    private static double product(byte x, long u, byte y, long v) {
        // Even with a floating accumulator Lua wraps an integer product first.
        if (x == T_INT && y == T_INT) return u * v;
        return number(x, u) * number(y, v);
    }

    private static int offset(LuaValue key) {
        return key instanceof LuaInteger n && n.v >= 1 && n.v <= Integer.MAX_VALUE ? (int) n.v - 1 : -1;
    }

    private static boolean dense(LuaValue value, int last) {
        return value instanceof LuaTable table && table.getClass() == LuaTable.class && table.metatable == null
                && table.array_tags != null && table.array_tags.length > last;
    }

    private static LuaTable row(LuaValue matrix, int index, int last) {
        if (!dense(matrix, index)) return null;
        return checkedRow((LuaTable) matrix, index, last);
    }

    private static LuaTable checkedRow(LuaTable table, int index, int last) {
        if (table.array_tags[index] != T_REF) return null;
        LuaValue value = (LuaValue) table.array_refs[index];
        return dense(value, last) ? (LuaTable) value : null;
    }

    private static boolean numeric(byte tag) { return tag == T_INT || tag == T_FLT; }
    private static double number(byte tag, long bits) { return tag == T_INT ? bits : Double.longBitsToDouble(bits); }
}
