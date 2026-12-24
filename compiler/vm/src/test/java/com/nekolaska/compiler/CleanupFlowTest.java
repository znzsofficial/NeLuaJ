package com.nekolaska.compiler;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class CleanupFlowTest {
    private static final Span SPAN = new Span(0, 1);
    private static final Value TEST = new Value.Host("done", SPAN);

    @Test public void leavingTheInnerScopeReleasesOnlyItsOwnSymbols() {
        var slots = new LexicalSlots();
        slots.capture(10, 3);
        slots.declare(11, 4);
        slots.enter();
        slots.declare(12, 6);
        slots.enter();
        slots.declare(13, 7);
        assertEquals(1, slots.leave());
        assertThrows(UnsupportedOperationException.class, () -> slots.index(13));
        slots.declare(14, 7);
        assertEquals(6, slots.index(12));
        assertEquals(2, slots.leave());
        assertEquals(4, slots.index(11));
        assertEquals(3, slots.index(10));
    }

    private static Statement.Deferred defer() {
        return new Statement.Deferred(new Value.Lambda(List.of(), List.of(), List.of(), SPAN, false, null), SPAN);
    }

    @Test public void genericIteratorAndTryNeedGuardsWithoutDefers() {
        var plain = CleanupFlow.analyze(FlowGraph.lower(List.of()));
        assertFalse(plain.needsGuards());
        assertFalse(plain.hasDefers());
        var iterator = new Statement.For(false, List.of(1), List.of(TEST), List.of(), SPAN, null);
        var protect = new Statement.Protect(List.of(), null, List.of(), null, SPAN);
        for (Statement statement : List.<Statement>of(iterator, protect)) {
            var graph = FlowGraph.lower(List.of(statement));
            var flow = CleanupFlow.analyze(graph);
            assertTrue(flow.needsGuards());
            assertFalse(flow.hasDefers());
            assertEquals(0, flow.leaveCount(0, graph.getOps().size()));
        }
    }

    @Test public void repeatContinueKeepsBodyDefersUntilTest() {
        var inner = new Statement.Scope(List.of(defer(), new Statement.Jump(0, true, SPAN)), SPAN);
        var repeat = new Statement.Repeat(List.of(defer(), inner), TEST, SPAN, null);
        var graph = FlowGraph.lower(List.of(defer(), repeat));
        var flow = CleanupFlow.analyze(graph);
        assertTrue(flow.needsGuards());
        assertTrue(flow.hasDefers());
        var ops = graph.getOps();
        var jump = (FlowOp.Go) ops.get(5);
        int test = jump.getTarget();
        var branch = (FlowOp.TestFalse) ops.get(test);
        assertEquals(1, flow.leaveCount(5, test));
        assertFalse(flow.sameDepth(test, branch.getTarget()));
        assertEquals(1, flow.leaveCount(test, branch.getTarget()));
        assertEquals(1, flow.leaveCount(test + 1, ops.size()));
        assertTrue(flow.sameDepth(branch.getTarget(), ops.size()));
        assertEquals(1, flow.leaveCount(ops.size(), 0));
    }

    @Test public void breakLeavesDefersButKeepsIteratorForForEnd() {
        var loop = new Statement.For(false, List.of(1), List.of(TEST),
                List.of(defer(), defer(), new Statement.Jump(0, false, SPAN)), SPAN, null);
        var graph = FlowGraph.lower(List.of(loop));
        var flow = CleanupFlow.analyze(graph);
        var jump = (FlowOp.Go) graph.getOps().get(5);
        assertTrue(graph.getOps().get(jump.getTarget()) instanceof FlowOp.ForEnd);
        assertEquals(2, flow.leaveCount(5, jump.getTarget()));
        assertEquals(0, flow.leaveCount(jump.getTarget(), graph.getOps().size()));
    }

    @Test(expected = UnsupportedOperationException.class)
    public void cannotJumpPastRegistration() {
        CleanupFlow.analyze(FlowGraph.lower(List.of(defer()))).leaveCount(0, 1);
    }
}
