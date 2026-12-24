package com.nekolaska.compiler;

import java.util.ArrayDeque;
import java.util.List;

/** Cleanup requirements for one function after ProtectedFlow expands its regions. */
final class CleanupFlow {
    private static final CleanupFlow NONE = new CleanupFlow(false, null);
    private static final CleanupFlow GUARDED = new CleanupFlow(true, null);

    private final boolean needsGuards;
    private final int[] depth;

    private CleanupFlow(boolean needsGuards, int[] depth) {
        this.needsGuards = needsGuards;
        this.depth = depth;
    }

    static CleanupFlow analyze(FlowGraph graph) {
        var ops = graph.getOps();
        var result = NONE;
        for (var op : ops) {
            if (op instanceof FlowOp.Exec exec) {
                if (exec.getStatement() instanceof Statement.Deferred) return new CleanupFlow(true, depths(ops));
                if (exec.getStatement() instanceof Statement.Protect) result = GUARDED;
            } else if (op instanceof FlowOp.ForStart start && !start.getLoop().getNumeric()) {
                result = GUARDED;
            }
        }
        return result;
    }

    boolean needsGuards() { return needsGuards; }
    boolean hasDefers() { return depth != null; }

    // Count defers before each operation, including the implicit return PC.
    // A generic iterator closes at ForEnd even on break; it shares the runtime
    // guard chain but never contributes to the number of defers on a jump.
    private static int[] depths(List<FlowOp> ops) {
        int[] depth = new int[ops.size() + 1];
        var scopes = new ArrayDeque<Integer>();
        for (int pc = 0; pc < ops.size(); pc++) {
            var op = ops.get(pc);
            int current = depth[pc];
            if (op instanceof FlowOp.Enter) scopes.push(current);
            else if (op instanceof FlowOp.Leave) current = scopes.pop();
            else if (op instanceof FlowOp.Exec exec && exec.getStatement() instanceof Statement.Deferred) current++;
            depth[pc + 1] = current;
        }
        return depth;
    }

    boolean sameDepth(int pc, int target) {
        return depth == null || depth[pc] == depth[target];
    }

    int leaveCount(int pc, int target) {
        int count = depth == null ? 0 : depth[pc] - depth[target];
        if (count < 0) throw new UnsupportedOperationException("Jump into deferred scope");
        return count;
    }
}
