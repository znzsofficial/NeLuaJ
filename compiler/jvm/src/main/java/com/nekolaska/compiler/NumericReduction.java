package com.nekolaska.compiler;

import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.nekolaska.compiler.PrimitiveLeaf.Kind;

/**
 * A numeric for body whose only visible effect is replacing one private local.
 * The index is a long. Starting with the guarded accumulator tag, every step
 * must produce the same tag. Never bail out or replay a partial iteration.
 */
final class NumericReduction implements NumericPlans.Loop {
    final int accumulator;
    final Kind kind;
    final int index;
    final Value expression;
    final Map<Value.Read, PrimitiveLeaf> guards = new LinkedHashMap<>();
    // Ordinal zero is the loop index. Invariants and per-step locals share
    // scratch space but only the former are loaded in the loop preheader.
    record Binding(int ordinal, Kind kind, Value value, boolean invariant) {
        int slot(int index) { return index + 2 * ordinal; }
    }
    final Map<Integer, Binding> bindings = new LinkedHashMap<>();
    private final Map<Integer, Kind> seeds;
    private final ProgramMetadata metadata;
    final Map<Value, Kind> types = new IdentityHashMap<>();
    final Map<Value.Apply, PrimitiveLeaf.Variant> calls = new IdentityHashMap<>();
    private int remaining = 16;

    private NumericReduction(int accumulator, int index, Value expression, Kind kind,
                             Map<Integer, Kind> seeds, ProgramMetadata metadata) {
        this.accumulator = accumulator;
        this.kind = kind;
        this.index = index;
        this.expression = expression;
        this.seeds = seeds;
        this.metadata = metadata;
    }

    static NumericReduction plan(Statement.For loop, ProgramMetadata metadata, Map<Integer, PrimitiveLeaf> leaves,
                                 Map<Integer, Kind> seeds) {
        var body = loop.getBody();
        if (body.isEmpty() || body.size() > 4 || loop.getSymbols().size() != 1) return null;
        Statement statement = body.get(body.size() - 1);
        int target;
        Value expression;
        if (statement instanceof Statement.Store store) {
            target = store.getSymbol();
            expression = store.getValue();
        } else if (statement instanceof Statement.AssignList list && list.getTargets().size() == 1
                && list.getTargets().get(0) instanceof Destination.Slot slot && list.getValues().size() == 1) {
            target = slot.getSymbol();
            expression = list.getValues().get(0);
        } else return null;
        int index = loop.getSymbols().get(0);
        if (target == index || metadata.isCaptured(target) || metadata.isCaptured(index)) return null;
        if (!(expression instanceof Value.Binary || expression instanceof Value.Apply ||
                (body.size() > 1 && expression instanceof Value.Read))) return null;
        // Initializers guide code size only. A later write or the loop header
        // may change the seed: the emitter always checks the live tag.
        Kind hint = seeds.get(target);
        var plan = new NumericReduction(target, index, expression, hint != null ? hint : Kind.INTEGER, seeds, metadata);
        if (plan.prove(body, leaves)) return plan;
        if (hint != null) return null;
        plan = new NumericReduction(target, index, expression, Kind.FLOAT, seeds, metadata);
        return plan.prove(body, leaves) ? plan : null;
    }

    private boolean prove(List<Statement> body, Map<Integer, PrimitiveLeaf> leaves) {
        for (int i = 0; i < body.size() - 1; i++) {
            if (!(body.get(i) instanceof Statement.Declare local) ||
                    local.getSymbols().size() != 1 || local.getInitializers().size() != 1) return false;
            int symbol = local.getSymbols().get(0);
            Value init = local.getInitializers().get(0);
            if (symbol == accumulator || metadata.isCaptured(symbol)) return false;
            Kind localKind = infer(init, leaves);
            if (localKind == null) return false;
            bindings.put(symbol, new Binding(bindings.size() + 1, localKind, init, false));
        }
        if (infer(expression, leaves) != kind) return false;
        for (var callee : guards.keySet()) {
            int id = callee.getSymbol();
            // A mutable captured function can change while the owner polls.
            if (metadata.isCaptured(id) && !metadata.isReadOnlyCapture(id)) return false;
        }
        return true;
    }

    private Kind infer(Value value, Map<Integer, PrimitiveLeaf> leaves) {
        if (--remaining < 0) return null;
        Kind result;
        if (value instanceof Value.Read read) {
            int symbol = read.getSymbol();
            if (symbol == index) result = Kind.INTEGER;
            else if (symbol == accumulator) result = kind;
            else {
                var binding = bindings.get(symbol);
                if (binding == null) {
                    // This must be an immutable lexical value, not a field or
                    // caller-owned mutable cell. Cache its tag, never its value.
                    Kind input = seeds.get(symbol);
                    if (input == null || metadata.isRebound(symbol) ||
                            metadata.isCaptured(symbol) && !metadata.isReadOnlyCapture(symbol)) return null;
                    binding = new Binding(bindings.size() + 1, input, read, true);
                    bindings.put(symbol, binding);
                }
                result = binding.kind();
            }
        } else if (value instanceof Value.Constant literal) {
            result = literalKind(literal);
        } else if (value instanceof Value.Negate negate) {
            result = infer(negate.getOperand(), leaves);
        } else if (value instanceof Value.Binary binary) {
            Kind left = infer(binary.getLeft(), leaves), right = infer(binary.getRight(), leaves);
            if (left == null || right == null) return null;
            result = switch (binary.getOperation()) {
                case "+", "-", "*" -> left == Kind.FLOAT || right == Kind.FLOAT ? Kind.FLOAT : Kind.INTEGER;
                case "/" -> Kind.FLOAT;
                default -> null;
            };
        } else if (value instanceof Value.Apply call && call.getCallee() instanceof Value.Read read) {
            PrimitiveLeaf leaf = leaves.get(read.getSymbol());
            if (leaf == null || call.getArguments().size() != leaf.parameters.size()) return null;
            // Hoist at most one check for each binding, even with repeated calls.
            if (guards.keySet().stream().noneMatch(r -> r.getSymbol() == read.getSymbol())) guards.put(read, leaf);
            if (guards.size() > 3) return null;
            for (Value arg : call.getArguments()) if (infer(arg, leaves) == null) return null;
            var variant = match(leaf, call.getArguments());
            if (variant == null) return null;
            calls.put(call, variant);
            result = variant.output;
        } else return null;
        if (result != null) types.put(value, result);
        return result;
    }

    static Kind literalKind(Value value) {
        if (value instanceof Value.Negate negate) value = negate.getOperand();
        if (!(value instanceof Value.Constant literal)) return null;
        return switch (literal.getKind()) {
            case INTEGER -> Kind.INTEGER;
            case FLOAT -> Kind.FLOAT;
            default -> null;
        };
    }

    private PrimitiveLeaf.Variant match(PrimitiveLeaf leaf, List<Value> args) {
        outer: for (var variant : leaf.variants) {
            for (int i = 0; i < args.size(); i++)
                if (types.get(args.get(i)) != variant.argument(i)) continue outer;
            return variant;
        }
        return null;
    }
}
