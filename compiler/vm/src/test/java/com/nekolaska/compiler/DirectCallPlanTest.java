package com.nekolaska.compiler;

import org.junit.Test;

import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class DirectCallPlanTest {
    private static final Span SPAN = new Span(0, 1);
    private static final Value.Read X = new Value.Read(10, SPAN);
    private static final Value.Read Y = new Value.Read(11, SPAN);
    private static final Value.Varargs REST = new Value.Varargs(-1, Results.OPEN, SPAN);
    private static final PrimitiveLeaf ADD = PrimitiveLeaf.plan(1, List.of(10, 11),
            List.of(new Statement.Exit(List.of(new Value.Binary(X, "+", Y, SPAN)), SPAN)),
            Map.of(10, NumericHint.INTEGER, 11, NumericHint.FLOAT));
    private static final PrimitiveLeaf FLIP = PrimitiveLeaf.plan(2, List.of(10),
            List.of(new Statement.Exit(List.of(new Value.Not(X, SPAN)), SPAN)));
    private static final Map<Integer, PrimitiveLeaf> LEAVES = Map.of(1, ADD, 2, FLIP);

    private static Value.Apply call(int symbol, Value... args) {
        return new Value.Apply(new Value.Read(symbol, SPAN), List.of(args), Results.OPEN, SPAN);
    }

    private static DirectCallPlan plan(Value.Apply call, int sites) {
        return DirectCallPlan.plan(call, LEAVES, Map.of(), sites, 7);
    }

    @Test public void unitBudgetChargesOnlySelectedLinksAndDoesNotLeakBetweenUnits() {
        var input = new CompilerInput.Locals("", List.of());
        var plans = new NumericPlans(input, Map.of());
        plans.bind(1, ADD);
        var pair = call(1, X, call(1, X, Y));
        for (int i = 0; i < 16; i++) {
            assertNull(plans.direct(call(1, X), 4));
            assertTrue(plans.direct(pair, 4) instanceof DirectCallPlan.Chain);
        }
        assertNull(plans.direct(pair, 4));
        var fresh = new NumericPlans(input, Map.of());
        assertNull(fresh.direct(pair, 4));
        fresh.bind(1, ADD);
        assertTrue(fresh.direct(pair, 4) instanceof DirectCallPlan.Chain);
    }

    @Test public void openTailCanFillMissingParametersButCannotAppearInFixedPrefix() {
        assertNull(plan(call(1, X), 1));
        assertNull(plan(call(1, REST, X), 1));
        assertNull(plan(call(1, X, Y, REST), 1));
        var single = (DirectCallPlan.Single) plan(call(1, REST), 1);
        assertEquals(0, single.fixed());
        assertTrue(single.open());
        assertTrue(single.forwarded());
        var incompatible = (DirectCallPlan.Single) plan(call(1, X, call(2, Y)), 4);
        assertEquals(1, incompatible.fixed());
        assertTrue(incompatible.open());
        assertFalse(incompatible.forwarded());
    }

    @Test public void budgetCutsTheChainAtTheOriginalUnevaluatedTail() {
        var inner = call(1, X, REST);
        var third = call(1, X, call(1, X, inner));
        var outer = call(1, X, call(1, X, third));
        assertNull(plan(outer, 0));
        assertTrue(plan(outer, 1) instanceof DirectCallPlan.Single);
        var pair = (DirectCallPlan.Chain) plan(outer, 2);
        assertSame(third, pair.input());
        assertTrue(pair.open());
        assertEquals(7, pair.links().get(0).target());
        assertEquals(9, pair.links().get(1).target());
        assertEquals(11, pair.end());
        var capped = (DirectCallPlan.Chain) plan(outer, 32);
        assertEquals(4, capped.links().size());
        assertSame(inner, capped.input());
    }

    @Test public void onlyOneMixedPathPrecedesTheTwoUniformPaths() {
        var chain = (DirectCallPlan.Chain) plan(call(1, X, call(1, Y, REST)), 2);
        assertSame(REST, chain.input());
        assertEquals(3, chain.variants().size());
        for (int i = 0; i < 3; i++) {
            var path = chain.variants().get(i);
            assertSame(ADD.variants.get(i), path[0]);
            assertSame(ADD.variants.get(i), path[1]);
        }
    }
}
