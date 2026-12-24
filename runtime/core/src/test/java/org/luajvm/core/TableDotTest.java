package org.luajvm.core;

import org.junit.Test;
import org.luajvm.vm.LuaPlatform;
import org.luajvm.vm.NumericFor;
import org.luajvm.vm.TableDot;

import static org.junit.Assert.*;
import static org.luajvm.core.LuaValue.*;

public class TableDotTest {
    private static LuaTable array(LuaValue... values) {
        var table = new LuaTable(values.length, 0);
        for (int i = 0; i < values.length; i++) table.rawset(LuaInteger.valueOf(i + 1), values[i]);
        return table;
    }

    @Test public void boundedDotChecksEveryRowBeforeCommitting() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.inExecution(() -> {
                var loop = NumericFor.start(ONE, LuaInteger.valueOf(2), ONE);
                var cell = array(ONE);
                var out = array(cell);
                var a = array(array(LuaInteger.valueOf(Long.MAX_VALUE), ONE));
                var first = array(LuaInteger.valueOf(2));
                var last = array(LuaFloat.valueOf(0.5));
                var b = array(first, last);
                assertFalse(TableDot.accumulate(g, loop, out, ONE, ONE, a, array(first, cell)));
                assertFalse(TableDot.accumulate(g, loop, out, ONE, ONE, a, array(first, array(TRUE))));
                last.setmetatable(new LuaTable());
                assertFalse(TableDot.accumulate(g, loop, out, ONE, ONE, a, b));
                last.setmetatable(null);
                g.running.hookmask = LuaThread.LUA_MASKLINE;
                assertFalse(TableDot.accumulate(g, loop, out, ONE, ONE, a, b));
                g.running.hookmask = 0;
                assertEquals(1, loop.integerValue());
                assertEquals(1, cell.rawget(ONE).tolong());
                assertTrue(TableDot.accumulate(g, loop, out, ONE, ONE, a, b));
                assertEquals(-0.5, cell.rawget(ONE).todouble(), 0);
            });
        } finally { g.close(); }
    }

    @Test public void vectorReductionBoxesOnlyTheFinalNumericTypeOrMisses() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.inExecution(() -> {
                var two = LuaInteger.valueOf(2);
                var loop = NumericFor.start(ONE, two, ONE);
                var a = array(LuaInteger.valueOf(Long.MAX_VALUE), ONE);
                var b = array(two, LuaFloat.valueOf(0.5));
                var sum = TableDot.reduce(g, loop, ZERO, a, null);
                assertTrue(sum instanceof LuaInteger);
                assertEquals(Long.MIN_VALUE, sum.tolong());
                assertEquals(2, TableDot.reduce(g, loop, ZERO, a, a).tolong());
                var dot = TableDot.reduce(g, loop, LuaFloat.valueOf(1.0), a, b);
                assertTrue(dot instanceof LuaFloat);
                assertEquals(-0.5, dot.todouble(), 0);
                assertNull(TableDot.reduce(g, loop, ZERO, a, array(ONE, TRUE)));
                assertNull(TableDot.reduce(g, loop, TRUE, a, null));
                assertNull(TableDot.reduce(g, loop, ZERO, array(ONE), null));
                a.setmetatable(new LuaTable());
                assertNull(TableDot.reduce(g, loop, ZERO, a, null));
                assertEquals(1, loop.integerValue());
            });
        } finally { g.close(); }
    }

    @Test public void cancellationRunsBeforeWritingAnySlot() {
        var g = LuaPlatform.bareGlobals();
        try {
            g.inExecution(() -> {
                var loop = NumericFor.start(ONE, LuaInteger.valueOf(1024), ONE);
                var cell = array(ONE);
                var out = array(cell);
                var data = new LuaValue[1024];
                java.util.Arrays.fill(data, ONE);
                var a = array(array(data));
                java.util.Arrays.fill(data, array(ONE));
                var b = array(data);
                g.running.setInstructionProbe(() -> { throw new IllegalStateException("cancel"); });
                try {
                    TableDot.accumulate(g, loop, out, ONE, ONE, a, b);
                    fail("expected cancellation");
                } catch (IllegalStateException e) {
                    assertEquals("cancel", e.getMessage());
                    assertEquals(1, cell.rawget(ONE).tolong());
                } finally {
                    g.running.setInstructionProbe(null);
                }
            });
        } finally { g.close(); }
    }
}
