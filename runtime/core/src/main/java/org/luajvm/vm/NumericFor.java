package org.luajvm.vm;

import org.luajvm.core.Globals;
import org.luajvm.core.LuaInteger;
import org.luajvm.core.LuaThread;
import org.luajvm.core.LuaValue;

/** Keep the VM's exact preparation rules, but carry the integer state unboxed.
 * Ordinary loops materialize only the visible index. Reductions need no boxing. */
public final class NumericFor {
    private final LuaValue[] floating;
    private final LuaThread thread;
    private final long step;
    private long remaining;
    private long index;

    private NumericFor(LuaValue[] slots) {
        Globals owner = Globals.currentExecution();
        thread = owner == null ? null : owner.running;
        if (slots[1] instanceof LuaInteger stride) {
            floating = null;
            step = stride.v;
            remaining = ((LuaInteger) slots[0]).v;
            index = ((LuaInteger) slots[2]).v;
        } else {
            floating = slots;
            step = 0;
        }
    }

    /** Null represents a valid but empty loop. Invalid controls raise the normal Lua error. */
    public static NumericFor start(LuaValue initial, LuaValue limit, LuaValue step) {
        LuaValue[] slots = {initial, limit, step};
        return LuaVM.forprep(slots, 0) == 0 ? new NumericFor(slots) : null;
    }

    public boolean isInteger() { return floating == null; }

    /** Hoisted calls must not hide an observable hook or instruction callback.
     * Cancellation remains active in advance(), including on the final step. */
    public boolean canReduce(Globals globals) {
        return isInteger() && thread != null && globals == Globals.currentExecution()
                && globals.running == thread && thread.hookmask == 0 && !thread.hasInstructionProbe();
    }

    int denseLength(int max) {
        return isInteger() && index == 1 && step == 1 && remaining >= 0 && remaining < max
                ? 1 + (int) remaining : 0;
    }

    public long integerValue() {
        if (!isInteger()) throw new IllegalStateException("Not an integer loop");
        return index;
    }

    public LuaValue value() { return isInteger() ? LuaInteger.valueOf(index) : floating[2]; }

    public boolean advance() {
        if (thread != null) thread.pollCancellation();
        if (!isInteger()) return LuaVM.floatforloop(floating, 0);
        // OP_FORLOOP uses an unsigned remaining count. Even a negative Java
        // long is a valid nonzero count when the range crosses the sign bit.
        if (remaining == 0) return false;
        remaining--;
        index += step;
        return true;
    }
}
