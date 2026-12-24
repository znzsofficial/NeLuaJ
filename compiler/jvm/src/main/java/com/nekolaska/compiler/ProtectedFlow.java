package com.nekolaska.compiler;

import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;

import java.util.*;

/** Expose protected scopes to FlowGraph so that their jumps resolve against
 * the original loops. Nested functions are lowered separately. */
final class ProtectedFlow {
    static final int RETURN = -1;

    static final class Region {
        final Label start = new Label(), end = new Label(), done = new Label();
        final Map<Integer, Label> exits = new LinkedHashMap<>();
        final Statement.Protect statement;
        final Statement.Declare recover, finish;
        int first, last, slot;

        Region(Statement.Protect statement) {
            this.statement = statement;
            recover = marker(statement.getSpan());
            finish = marker(statement.getSpan());
        }

        // Identity markers are private to this lowering, never source locals.
        private static Statement.Declare marker(Span span) {
            return new Statement.Declare(List.of(), List.of(), span);
        }
    }

    final Map<Statement, Region> markers = new IdentityHashMap<>();
    final Deque<Region> active = new ArrayDeque<>();

    FlowGraph lower(List<Statement> body, MethodVisitor out) {
        var graph = FlowGraph.lower(body);
        if (graph.getOps().stream().noneMatch(op -> op instanceof FlowOp.Exec exec
                && exec.getStatement() instanceof Statement.Protect)) return graph;
        graph = FlowGraph.lower(expand(body));
        // Exception tables are searched in order. Register children before
        // their parent, and all regions before the method-wide unwind handler.
        var ops = graph.getOps();
        for (int pc = 0; pc < ops.size(); pc++) {
            if (!(ops.get(pc) instanceof FlowOp.Exec exec)) continue;
            Region region = markers.get(exec.getStatement());
            if (region == null) continue;
            if (exec.getStatement() == region.statement) region.first = pc;
            if (exec.getStatement() == region.recover) {
                region.last = pc;
                out.visitTryCatchBlock(region.start, region.end, region.end, "java/lang/Throwable");
            }
        }
        return graph;
    }

    private List<Statement> expand(List<Statement> body) {
        var result = new ArrayList<Statement>(body.size());
        for (var stmt : body) {
            Span span = stmt.getSpan();
            if (stmt instanceof Statement.Protect protect) {
                var scope = new ArrayList<Statement>();
                if (protect.getCleanup() != null) scope.add(new Statement.Deferred(protect.getCleanup(), span));
                region(scope, protect);
                result.add(new Statement.Scope(scope, span));
            } else if (stmt instanceof Statement.Scope scope) {
                result.add(new Statement.Scope(expand(scope.getBody()), span));
            } else if (stmt instanceof Statement.Choose choice) {
                var arms = new ArrayList<Arm>();
                for (var arm : choice.getArms()) arms.add(new Arm(arm.getTest(), expand(arm.getBody()), arm.getSpan()));
                result.add(new Statement.Choose(arms, span));
            } else if (stmt instanceof Statement.While loop) {
                result.add(new Statement.While(loop.getTest(), expand(loop.getBody()), span, loop.getEdit()));
            } else if (stmt instanceof Statement.Repeat loop) {
                result.add(new Statement.Repeat(expand(loop.getBody()), loop.getTest(), span, loop.getEdit()));
            } else if (stmt instanceof Statement.For loop) {
                result.add(new Statement.For(loop.getNumeric(), loop.getSymbols(), loop.getInputs(),
                        expand(loop.getBody()), span, loop.getEdit()));
            } else result.add(stmt);
        }
        return result;
    }

    private void region(List<Statement> scope, Statement.Protect protect) {
        var region = new Region(protect);
        markers.put(protect, region);
        markers.put(region.recover, region);
        markers.put(region.finish, region);
        scope.add(protect);
        scope.add(new Statement.Scope(expand(protect.getBody()), protect.getSpan()));
        scope.add(region.recover);
        if (protect.getHandler() != null) {
            // Catch has the same non-yieldable boundary, but its failures
            // propagate to the enclosing try after its own cleanups run.
            region(scope, new Statement.Protect(protect.getHandler(), null, null, null, protect.getSpan()));
        }
        scope.add(region.finish);
    }
}
