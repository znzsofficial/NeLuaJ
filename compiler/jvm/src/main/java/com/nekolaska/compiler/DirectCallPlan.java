package com.nekolaska.compiler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Pure guarded call selection. NumericPlans spends sites; the emitter reserves locals. */
interface DirectCallPlan {
    record Single(PrimitiveLeaf leaf, ModuleLeaf imported, int fixed, boolean open, boolean forwarded)
            implements DirectCallPlan {}

    // Consecutive locals store the callee followed by its fixed prefix. Only
    // the last argument can consume the previous leaf result without moving effects.
    record Link(Value.Apply call, PrimitiveLeaf leaf, int target) {
        int end() { return target + call.getArguments().size(); }
    }

    record Chain(List<Link> links, Value input, List<PrimitiveLeaf.Variant[]> variants) implements DirectCallPlan {
        int end() { return links.get(links.size() - 1).end(); }
        boolean open() { return isOpen(input); }
    }

    static DirectCallPlan plan(Value.Apply call, Map<Integer, PrimitiveLeaf> leaves,
                               Map<Integer, ModuleLeaf> imports, int sites, int base) {
        if (sites == 0 || !(call.getCallee() instanceof Value.Read read)) return null;
        var imported = imports.get(read.getSymbol());
        PrimitiveLeaf leaf = imported == null ? leaves.get(read.getSymbol()) : imported.leaf();
        var values = call.getArguments();
        if (leaf == null || values.isEmpty() || values.size() > leaf.parameters.size()) return null;
        int last = values.size() - 1;
        Value tail = values.get(last);
        if (tail instanceof Value.Apply) {
            var chain = chain(call, leaves, sites, base);
            if (chain != null) return chain;
        }
        boolean open = isOpen(tail);
        if (!open && values.size() != leaf.parameters.size()) return null;
        int fixed = open ? last : values.size();
        for (int i = 0; i < fixed; i++)
            if (values.get(i) instanceof Value.Multiple m && m.getResults() != Results.ONE) return null;
        return new Single(leaf, imported, fixed, open, open && tail instanceof Value.Varargs);
    }

    private static boolean isOpen(Value input) {
        return input instanceof Value.Multiple multiple && multiple.getResults() == Results.OPEN;
    }

    private static Chain chain(Value.Apply outer, Map<Integer, PrimitiveLeaf> leaves, int sites, int slot) {
        var chain = new ArrayList<Link>(4);
        Value input = outer;
        int limit = Math.min(4, sites);
        while (chain.size() < limit && input instanceof Value.Apply call
                && call.getCallee() instanceof Value.Read read) {
            var leaf = leaves.get(read.getSymbol());
            var args = call.getArguments();
            if (leaf == null || args.size() != leaf.parameters.size()) break;
            if (!chain.isEmpty() && (chain.get(0).leaf().uniform(PrimitiveLeaf.Kind.BOOLEAN) == null)
                    != (leaf.uniform(PrimitiveLeaf.Kind.BOOLEAN) == null)) break;
            var link = new Link(call, leaf, slot);
            chain.add(link);
            slot = link.end();
            input = args.get(args.size() - 1);
        }
        return chain.size() < 2 ? null : new Chain(chain, input, chainVariants(chain));
    }

    // Keep the original uniform paths and at most one annotated chain. Propagate
    // each inner result to the next input without enumerating a product of signatures.
    private static List<PrimitiveLeaf.Variant[]> chainVariants(List<Link> chain) {
        var paths = new ArrayList<PrimitiveLeaf.Variant[]>(3);
        PrimitiveLeaf.Variant[] annotated = null;
        for (var inner : chain.get(chain.size() - 1).leaf().variants) {
            if (inner.uniform != null) paths.add(chainPath(chain, inner, false));
            if (annotated == null) annotated = chainPath(chain, inner, true);
        }
        if (annotated != null) paths.add(0, annotated);
        return paths;
    }

    private static PrimitiveLeaf.Variant[] chainPath(List<Link> chain, PrimitiveLeaf.Variant inner, boolean useHints) {
        var path = new PrimitiveLeaf.Variant[chain.size()];
        path[path.length - 1] = inner;
        boolean mixed = inner.uniform == null;
        for (int i = path.length - 2; i >= 0; i--) {
            var leaf = chain.get(i).leaf();
            var input = path[i + 1].output;
            var candidate = leaf.variants.get(0);
            if (useHints && candidate.uniform == null && candidate.argument(leaf.parameters.size() - 1) == input) {
                path[i] = candidate;
                mixed = true;
            } else path[i] = leaf.uniform(input);
        }
        return useHints && !mixed ? null : path;
    }
}
