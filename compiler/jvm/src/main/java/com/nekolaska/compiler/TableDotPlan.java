package com.nekolaska.compiler;

/** Recognize C[i][j] += A[i][k] * B[k][j] by binding identity. All operands
 * except k must be stable local reads. Runtime guards prove the table shape. */
record TableDotPlan(Value.Read output, Value.Read row, Value.Read column,
                    Value.Read left, Value.Read right) implements NumericPlans.Loop {
    record Vector(int target, Value.Read left, Value.Read right) implements NumericPlans.Loop {}

    static Vector vector(Statement.For loop, ProgramMetadata metadata) {
        if (loop.getBody().size() != 1 || loop.getSymbols().size() != 1) return null;
        int k = loop.getSymbols().get(0);
        var body = loop.getBody().get(0);
        int target;
        Value rhs;
        if (body instanceof Statement.Store store) {
            target = store.getSymbol();
            rhs = store.getValue();
        } else if (body instanceof Statement.AssignList assign && assign.getTargets().size() == 1
                && assign.getTargets().get(0) instanceof Destination.Slot slot && assign.getValues().size() == 1) {
            target = slot.getSymbol();
            rhs = assign.getValues().get(0);
        } else return null;
        if (k == target || metadata.isCaptured(k) || metadata.isCaptured(target)
                || !(rhs instanceof Value.Binary add) || !add.getOperation().equals("+")
                || !(add.getLeft() instanceof Value.Read seed) || seed.getSymbol() != target) return null;
        Value term = add.getRight();
        Value.Read right = null;
        if (term instanceof Value.Binary product && product.getOperation().equals("*")) {
            right = vectorRead(product.getRight(), k, target, metadata);
            if (right == null) return null;
            term = product.getLeft();
        }
        Value.Read left = vectorRead(term, k, target, metadata);
        return left == null ? null : new Vector(target, left, right);
    }

    private static Value.Read vectorRead(Value term, int k, int target, ProgramMetadata metadata) {
        return term instanceof Value.IndexRead element && element.getKey() instanceof Value.Read key
                && key.getSymbol() == k && element.getReceiver() instanceof Value.Read base
                && base.getSymbol() != k && base.getSymbol() != target && !metadata.isCaptured(base.getSymbol())
                ? base : null;
    }

    static TableDotPlan match(Statement.For loop, ProgramMetadata metadata) {
        if (loop.getBody().size() != 1 || loop.getSymbols().size() != 1) return null;
        int k = loop.getSymbols().get(0);
        var body = loop.getBody().get(0);
        Destination.IndexSlot dest;
        Value rhs;
        if (body instanceof Statement.AssignList assign && assign.getTargets().size() == 1
                && assign.getTargets().get(0) instanceof Destination.IndexSlot target
                && assign.getValues().size() == 1 && assign.getValues().get(0) instanceof Value.Binary add
                && add.getOperation().equals("+")) {
            dest = target;
            Cell previous = cell(add.getLeft());
            Cell output = cell(dest.getReceiver(), dest.getKey());
            if (previous == null || !previous.same(output)) return null;
            rhs = add.getRight();
        } else if (body instanceof Statement.Compound update && update.getOperation().equals("+")
                && update.getTarget() instanceof Destination.IndexSlot target) {
            dest = target;
            rhs = update.getRhs();
        } else return null;
        Cell c = cell(dest.getReceiver(), dest.getKey());
        if (c == null || !(rhs instanceof Value.Binary mul) || !mul.getOperation().equals("*")) return null;
        Cell a = cell(mul.getLeft()), b = cell(mul.getRight());
        if (a == null || b == null || a.row.getSymbol() != c.row.getSymbol()
                || a.column.getSymbol() != k || b.row.getSymbol() != k
                || b.column.getSymbol() != c.column.getSymbol() || metadata.isCaptured(k)) return null;
        for (var read : new Value.Read[]{c.base, c.row, c.column, a.base, b.base})
            if (read.getSymbol() == k || metadata.isCaptured(read.getSymbol())) return null;
        return new TableDotPlan(c.base, c.row, c.column, a.base, b.base);
    }

    private record Cell(Value.Read base, Value.Read row, Value.Read column) {
        boolean same(Cell other) {
            return other != null && base.getSymbol() == other.base.getSymbol()
                    && row.getSymbol() == other.row.getSymbol() && column.getSymbol() == other.column.getSymbol();
        }
    }

    private static Cell cell(Value value) {
        return value instanceof Value.IndexRead read ? cell(read.getReceiver(), read.getKey()) : null;
    }

    private static Cell cell(Value receiver, Value key) {
        return receiver instanceof Value.IndexRead read && read.getReceiver() instanceof Value.Read base
                && read.getKey() instanceof Value.Read row && key instanceof Value.Read column
                ? new Cell(base, row, column) : null;
    }
}
