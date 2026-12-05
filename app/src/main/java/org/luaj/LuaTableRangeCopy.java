package org.luaj;

/** Raw range copying for cases that cannot use the bundled LuaTable's array fast path. */
final class LuaTableRangeCopy {
    // LuaTable.presize rounds up to a power of two in a signed int.
    private static final int MAX_ARRAY_CAPACITY = 1 << 30;

    private LuaTableRangeCopy() {}

    // The original method has already clamped the inclusive source range and returned if empty.
    static boolean copyIfNeeded(LuaTable source, int from, int to, LuaTable target, int start) {
        if (target.i) {
            throw new LuaError("can not be set a const table");
        }
        boolean targetIsList = target instanceof LuaList;
        // LuaList.d() is the backing size, including nil slots that rawlen() can exclude.
        if (targetIsList && (start < 1 || start > (long) target.d() + 1)) {
            throw new LuaError("array insert position out of bounds");
        }

        int count = to - from + 1;
        long last = (long) start + count - 1;
        if (last > Integer.MAX_VALUE) {
            throw new LuaError("array copy position out of bounds");
        }

        boolean overlaps = source == target && start <= to && from <= last;
        // The bundled loop reads after writing, but its arraycopy already handles overlap.
        boolean mightUseOverlappingLoop = overlaps && to >= source.e.length;
        // Weak slots need unwrapping/wrapping, and __len may overstate the destination storage.
        if (!targetIsList && !(source instanceof LuaList) && !mightUseOverlappingLoop
                && last <= MAX_ARRAY_CAPACITY && !hasWeakValues(source) && !hasWeakValues(target)
                && !(target.h != null && target.metatag(LuaValue.LEN).toboolean())) {
            return false;
        }

        LuaValue[] snapshot = null;
        if (overlaps) {
            snapshot = new LuaValue[count];
            for (int offset = 0; offset < count; offset++) {
                snapshot[offset] = source.rawget(from + offset);
            }
        }
        for (int offset = 0; offset < count; offset++) {
            target.rawset(start + offset, snapshot == null ? source.rawget(from + offset) : snapshot[offset]);
        }
        return true;
    }

    private static boolean hasWeakValues(LuaTable table) {
        return table.h != null && table.h.useWeakValues();
    }
}
