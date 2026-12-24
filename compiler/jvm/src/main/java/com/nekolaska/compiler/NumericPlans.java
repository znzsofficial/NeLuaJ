package com.nekolaska.compiler;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Unit-local candidates in emission order. No slot contents or runtime values survive a call.
 * Reserve growth before visiting operands, since nested calls share the same budget. */
final class NumericPlans {
    interface Loop {}
    private final ProgramMetadata metadata;
    private final Map<Integer, NumericHint> hints;
    private final Map<Integer, PrimitiveLeaf.Kind> seeds = new HashMap<>();
    private final Map<Integer, PrimitiveLeaf> leaves = new HashMap<>();
    private final Map<Integer, ModuleLeaf> imported;
    private int directSites = 32;
    private int reductionSites = 12;

    NumericPlans(CompilerInput.Locals input, Map<String, ModuleLeaf> exports) {
        metadata = input.getMetadata();
        hints = input.getNumericHints();
        hints.forEach((id, hint) -> seeds.put(id, hint == NumericHint.FLOAT
                ? PrimitiveLeaf.Kind.FLOAT : PrimitiveLeaf.Kind.INTEGER));
        imported = ModuleLeaf.bindings(input, exports);
    }

    PrimitiveLeaf leaf(int id, List<Integer> parameters, List<Integer> captures, List<Statement> body, Integer variadic) {
        return captures.isEmpty() && variadic == null ? PrimitiveLeaf.plan(id, parameters, body, hints) : null;
    }

    void bind(int symbol, PrimitiveLeaf leaf) {
        if (leaf != null) leaves.put(symbol, leaf);
    }

    void observe(Statement.Declare declaration) {
        var symbols = declaration.getSymbols();
        var values = declaration.getInitializers();
        // Aliased closures still require identity and Globals guards at every use.
        if (symbols.size() == 1 && values.size() == 1 && values.get(0) instanceof Value.Read alias)
            bind(symbols.get(0), leaves.get(alias.getSymbol()));
        for (int i = 0; i < Math.min(symbols.size(), values.size()); i++) {
            int symbol = symbols.get(i);
            if (seeds.containsKey(symbol)) continue;
            Value init = values.get(i);
            var seed = NumericReduction.literalKind(init);
            if (init instanceof Value.Read alias && !metadata.isRebound(alias.getSymbol()))
                seed = seeds.get(alias.getSymbol());
            if (seed != null) seeds.put(symbol, seed);
        }
    }

    DirectCallPlan direct(Value.Apply call, int base) {
        var plan = DirectCallPlan.plan(call, leaves, imported, directSites, base);
        if (plan != null) directSites -= plan instanceof DirectCallPlan.Chain chain ? chain.links().size() : 1;
        return plan;
    }

    Loop loop(Statement.For loop) {
        if (reductionSites == 0) return null;
        Loop plan = NumericReduction.plan(loop, metadata, leaves, seeds);
        if (plan == null) plan = TableDotPlan.vector(loop, metadata);
        if (plan == null) plan = TableDotPlan.match(loop, metadata);
        if (plan != null) reductionSites--;
        return plan;
    }
}
