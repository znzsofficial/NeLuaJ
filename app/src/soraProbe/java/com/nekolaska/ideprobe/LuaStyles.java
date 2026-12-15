package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;

import io.github.rosemoe.sora.lang.styling.TextStyle;

import io.github.rosemoe.sora.lang.styling.MappedSpans;
import io.github.rosemoe.sora.lang.styling.Span;
import io.github.rosemoe.sora.lang.styling.SpanFactory;
import io.github.rosemoe.sora.lang.styling.Styles;

import static io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*;

/** Map ordered UTF-16 token boundaries to Sora's per-line style transitions in one pass. */
final class LuaStyles {
    // Private foreground slots outside Sora 0.24.7's predefined range (1..83).
    static final int LOCAL_NAME = 101, UPVALUE_NAME = 102, GLOBAL_NAME = 103, REFERENCE = 104;

    private final MappedSpans.Builder spans = new MappedSpans.Builder();
    private int offset, line, lineStart;

    static Styles build(String text, BooleanSupplier cancelled) {
        return build("lua", text, cancelled);
    }

    static Styles build(String ext, String text, BooleanSupplier cancelled) {
        return render(text, FileHighlight.scan(ext, text, cancelled), null, cancelled);
    }

    // A tap can land just past the identifier. A selection must cover exactly one name.
    static int bindingAt(List<LuaHighlight.Token> tokens, int left, int right) {
        int lo = 0, hi = tokens.size();
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (tokens.get(mid).getStart() <= left) lo = mid + 1;
            else hi = mid;
        }
        if (lo == 0) return -1;
        var token = tokens.get(lo - 1);
        if (left != right) {
            return token.getStart() == left && token.getEnd() == right ? token.getBinding() : -1;
        }
        if (token.getBinding() >= 0 && left <= token.getEnd()) return token.getBinding();
        if (token.getStart() == left && lo > 1) {
            var previous = tokens.get(lo - 2);
            if (previous.getEnd() == left) return previous.getBinding();
        }
        return -1;
    }

    // One snapshot only. Built on the worker, then owned exclusively by the UI thread.
    static final class References {
        private record Hit(int line, Span span, int foreground) {}
        private final HashMap<Integer, List<Hit>> hits = new HashMap<>();
        private int active = -1;

        boolean select(int binding, IntConsumer dirty) {
            if (binding == active) return false;
            var old = hits.get(active);
            var next = hits.get(binding);
            // Merge in line order so sparse range insertion stays linear even for frequent names.
            int i = 0, j = 0, previous = -1;
            while (true) {
                Hit a = old != null && i < old.size() ? old.get(i) : null;
                Hit b = next != null && j < next.size() ? next.get(j) : null;
                if (a == null && b == null) break;
                Hit changed;
                if (b == null || a != null && a.line <= b.line) {
                    a.span.setStyle(a.foreground);
                    changed = a;
                    i++;
                } else {
                    b.span.setStyle(TextStyle.makeStyle(b.foreground, REFERENCE, false, false, false));
                    changed = b;
                    j++;
                }
                if (previous != changed.line) dirty.accept(changed.line);
                previous = changed.line;
            }
            active = binding;
            return previous >= 0;
        }
    }

    static Styles render(String text, List<LuaHighlight.Token> tokens, References refs, BooleanSupplier cancelled) {
        if (tokens.isEmpty() || cancelled.getAsBoolean()) return null;
        LuaStyles out = new LuaStyles();
        for (var token : tokens) {
            if (cancelled.getAsBoolean()) return null;
            if (out.offset < token.getStart()) {
                out.emit(TEXT_NORMAL);
                out.advance(text, token.getStart());
            }
            int foreground = color(token.getKind());
            if (refs != null && token.getBinding() >= 0) {
                // Each bound name owns a span even when its neighbor has the same foreground.
                Span span = SpanFactory.obtainNoExt(out.offset - out.lineStart, foreground);
                out.spans.add(out.line, span);
                refs.hits.computeIfAbsent(token.getBinding(), ignored -> new ArrayList<>())
                        .add(new References.Hit(out.line, span, foreground));
            } else out.emit(foreground);
            out.advance(text, token.getEnd());
        }
        if (out.offset < text.length()) {
            out.emit(TEXT_NORMAL);
            out.advance(text, text.length());
        }
        // A multiline span extends to following rows until the next transition.
        out.spans.determine(out.line);
        return new Styles(out.spans.build());
    }

    private static int color(LuaHighlight.Kind kind) {
        return switch (kind) {
            case KEYWORD -> KEYWORD;
            case STRING -> LITERAL;
            case COMMENT -> COMMENT;
            case NUMBER -> ATTRIBUTE_VALUE;
            case OPERATOR -> OPERATOR;
            case FUNCTION -> FUNCTION_NAME;
            case LOCAL -> LOCAL_NAME;
            case UPVALUE -> UPVALUE_NAME;
            case GLOBAL -> GLOBAL_NAME;
            case NAME -> TEXT_NORMAL;
        };
    }

    private void emit(long style) {
        spans.addIfNeeded(line, offset - lineStart, style);
    }

    private void advance(String text, int end) {
        while (offset < end) {
            char c = text.charAt(offset++);
            if (c == '\r' || c == '\n') {
                if (c == '\r' && offset < end && text.charAt(offset) == '\n') offset++;
                lineStart = offset;
                line++;
            }
        }
    }
}
