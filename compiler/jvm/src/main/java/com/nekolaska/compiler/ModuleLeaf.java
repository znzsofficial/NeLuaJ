package com.nekolaska.compiler;

import com.nekolaska.language.ApplicationModules;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Only a module defining exactly one pure, non-capturing function can be identified
 * by its final generated class alone. The class name hashes both path and exact source. */
record ModuleLeaf(String owner, PrimitiveLeaf leaf) {
    static Map<String, ModuleLeaf> exports(Map<String, CompilerInput.Locals> providers) {
        var exports = new HashMap<String, ModuleLeaf>();
        providers.forEach((path, input) -> {
            var leaf = export(input.getBody());
            if (leaf == null || !leaf.canInlineUnary()) return;
            String owner = PhoneClassCompiler.dynamicName(path, input.getSource()).replace('.', '/');
            exports.put(ApplicationModules.name(path), new ModuleLeaf(owner, leaf));
        });
        return exports;
    }

    private static PrimitiveLeaf export(List<Statement> body) {
        if (body.isEmpty() || !(body.get(body.size() - 1) instanceof Statement.Exit exit)
                || exit.getValues().size() != 1) return null;
        var value = exit.getValues().get(0);
        if (body.size() == 1 && value instanceof Value.Lambda fn && !fn.getAsync()
                && fn.getVariadic() == null && fn.getCaptures().isEmpty())
            return PrimitiveLeaf.plan(0, fn.getParameters(), fn.getBody());
        if (body.size() == 2 && body.get(0) instanceof Statement.LocalFunction fn
                && value instanceof Value.Read read && read.getSymbol() == fn.getSymbol()
                && !fn.getAsync() && fn.getVariadic() == null && fn.getCaptures().isEmpty())
            return PrimitiveLeaf.plan(0, fn.getParameters(), fn.getBody());
        return null;
    }

    /** These are candidates, never assumptions about package.loaded or mutable locals. */
    static Map<Integer, ModuleLeaf> bindings(CompilerInput.Locals input, Map<String, ModuleLeaf> exports) {
        if (exports.isEmpty()) return java.util.Collections.emptyMap();
        var result = new HashMap<Integer, ModuleLeaf>();
        for (var stmt : input.getBody()) {
            if (!(stmt instanceof Statement.Declare local) || local.getSymbols().size() != 1
                    || local.getInitializers().size() != 1
                    || !(local.getInitializers().get(0) instanceof Value.Module dependency)) continue;
            var leaf = exports.get(dependency.getName());
            if (leaf != null) result.put(local.getSymbols().get(0), leaf);
        }
        return result;
    }
}
