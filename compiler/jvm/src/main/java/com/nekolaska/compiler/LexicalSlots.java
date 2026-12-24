package com.nekolaska.compiler;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;

/** Per-method symbols. Capture slots live for the whole method. Only declarations
 * introduced by an Enter contribute to that scope's release count. */
final class LexicalSlots {
    private final HashMap<Integer, Integer> slots = new HashMap<>();
    private final ArrayList<Integer> declarations = new ArrayList<>();
    private final ArrayDeque<Integer> scopes = new ArrayDeque<>();

    int index(int symbol) {
        var index = slots.get(symbol);
        if (index == null) throw new UnsupportedOperationException("Unknown local");
        return index;
    }

    void capture(int symbol, int index) { slots.put(symbol, index); }

    void declare(int symbol, int index) {
        slots.put(symbol, index);
        declarations.add(symbol);
    }

    void enter() { scopes.push(declarations.size()); }

    // Closures retain cells, so their original slot indices can be reused.
    int leave() {
        int mark = scopes.pop();
        int count = declarations.size() - mark;
        while (declarations.size() > mark) slots.remove(declarations.remove(declarations.size() - 1));
        return count;
    }
}
