package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;

import java.util.List;
import java.util.function.BooleanSupplier;

import io.github.rosemoe.sora.lang.styling.TextStyle;

import io.github.rosemoe.sora.lang.styling.MappedSpans;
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
        return render(text, FileHighlight.scan(ext, text, cancelled), -1, cancelled);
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

    static Styles render(String text, List<LuaHighlight.Token> tokens, int active, BooleanSupplier cancelled) {
        if (tokens.isEmpty() || cancelled.getAsBoolean()) return null;
        LuaStyles out = new LuaStyles();
        for (var token : tokens) {
            if (cancelled.getAsBoolean()) return null;
            if (out.offset < token.getStart()) {
                out.emit(TEXT_NORMAL);
                out.advance(text, token.getStart());
            }
            int foreground = color(token.getKind());
            out.emit(active >= 0 && token.getBinding() == active
                    ? TextStyle.makeStyle(foreground, REFERENCE, false, false, false) : foreground);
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
