package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

import io.github.rosemoe.sora.lang.brackets.BracketsProvider;
import io.github.rosemoe.sora.lang.brackets.PairedBracket;
import io.github.rosemoe.sora.lang.styling.CodeBlock;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.text.Content;

/** Snapshot shared by all caret-only renders of one document revision. */
final class WorkbenchStructure implements BracketsProvider {
    private static final int MAX_DEPTH = 256, MAX_LINES = 20_000;
    static final WorkbenchStructure EMPTY = new WorkbenchStructure(0, 0);
    private final int length;
    private final int[] offsets, mate;
    private int count;
    private final List<Guide> guides = new ArrayList<>();
    private record Guide(int start, int end, int indent) {}

    private WorkbenchStructure(int length, int capacity) {
        this.length = length;
        offsets = new int[capacity];
        mate = new int[capacity];
    }

    static WorkbenchStructure scan(String source, List<LuaHighlight.Token> tokens, int tabWidth,
                                   BooleanSupplier cancelled) {
        if (tokens.isEmpty() || tokens.size() > LuaHighlight.MAX_TOKENS
                || source.length() > LuaHighlight.MAX_UNITS || cancelled.getAsBoolean()) return EMPTY;
        var out = new WorkbenchStructure(source.length(), Math.min(source.length(), LuaHighlight.MAX_TOKENS));
        int[] stack = new int[MAX_DEPTH], headers = new int[MAX_DEPTH], columns = new int[MAX_DEPTH];
        int depth = 0, levels = 0, line = 0, indent = 0, previous = -1, previousIndent = 0;
        int cursor = 0;
        boolean leading = true;
        for (int i = 0; i < source.length(); i++) {
            if ((i & 1023) == 0 && cancelled.getAsBoolean()) return EMPTY;
            char c = source.charAt(i);
            if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < source.length() && source.charAt(i + 1) == '\n') i++;
                if (++line >= MAX_LINES) return EMPTY;
                leading = true;
                indent = 0;
                continue;
            }
            if (leading && (c == ' ' || c == '\t')) {
                indent += c == '\t' ? tabWidth : 1;
                continue;
            }
            while (cursor < tokens.size() && tokens.get(cursor).getEnd() <= i) cursor++;
            var token = cursor < tokens.size() ? tokens.get(cursor) : null;
            var kind = token != null && token.getStart() <= i ? token.getKind() : null;
            boolean opaque = kind == LuaHighlight.Kind.COMMENT || kind == LuaHighlight.Kind.STRING;
            if (leading) {
                leading = false;
                // A continuation inside a multiline literal must not close an outer block.
                if (!opaque || token.getStart() == i) {
                    while (levels > 0 && columns[levels - 1] >= indent) {
                        levels--;
                        out.guides.add(new Guide(headers[levels], line - 1, columns[levels]));
                    }
                    if (previous >= 0 && indent > previousIndent && levels < MAX_DEPTH) {
                        headers[levels] = previous;
                        columns[levels++] = previousIndent;
                    }
                    previous = line;
                    previousIndent = indent;
                }
            }
            if (opaque) continue;
            int symbol = "()[]{}".indexOf(c);
            if (symbol < 0 || out.count == out.offsets.length) continue;
            int slot = out.count++;
            out.offsets[slot] = i;
            if ((symbol & 1) == 0) {
                if (depth < MAX_DEPTH) stack[depth] = slot;
                depth++;
            } else if (depth > 0 && --depth < MAX_DEPTH) {
                int open = stack[depth];
                if (source.charAt(out.offsets[open]) != "()[]{}".charAt(symbol - 1)) {
                    depth = 0;
                    continue;
                }
                out.mate[slot] = open + 1;
                out.mate[open] = slot + 1;
            }
        }
        while (levels > 0) {
            levels--;
            out.guides.add(new Guide(headers[levels], line, columns[levels]));
        }
        return cancelled.getAsBoolean() ? EMPTY : out;
    }

    // Sora mutates CodeBlocks on edits. Each Styles must own its copies.
    void applyTo(Styles styles) {
        if (styles == null || guides.isEmpty()) return;
        styles.setIndentCountMode(true);
        for (var guide : guides) {
            var block = new CodeBlock();
            block.startLine = guide.start;
            block.endLine = guide.end;
            block.startColumn = block.endColumn = guide.indent;
            block.toBottomOfEndLine = true;
            styles.addCodeBlock(block);
        }
        styles.finishBuilding();
    }

    @Override public PairedBracket getPairedBracketAt(Content text, int index) {
        return text.length() == length ? pairAt(index) : null;
    }

    PairedBracket pairAt(int index) {
        if (count == 0 || index < 0 || index > length) return null;
        int slot = Arrays.binarySearch(offsets, 0, count, index - 1);
        if (slot < 0) slot = -slot - 1;
        else if (mate[slot] == 0) slot++;
        if (slot >= count || offsets[slot] > index || mate[slot] == 0) return null;
        int other = mate[slot] - 1;
        return new PairedBracket(offsets[Math.min(slot, other)], offsets[Math.max(slot, other)]);
    }
}
