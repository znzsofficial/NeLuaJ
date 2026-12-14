package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;

import java.util.function.BooleanSupplier;

import io.github.rosemoe.sora.lang.styling.MappedSpans;
import io.github.rosemoe.sora.lang.styling.Styles;

import static io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*;

/** Map ordered UTF-16 token boundaries to Sora's per-line style transitions in one pass. */
final class LuaStyles {
    // Private foreground slots outside Sora 0.24.7's predefined range (1..83).
    static final int LOCAL_NAME = 101, UPVALUE_NAME = 102, GLOBAL_NAME = 103;

    private final MappedSpans.Builder spans = new MappedSpans.Builder();
    private int offset, line, lineStart;

    static Styles build(String text, BooleanSupplier cancelled) {
        return build("lua", text, cancelled);
    }

    static Styles build(String ext, String text, BooleanSupplier cancelled) {
        var tokens = FileHighlight.scan(ext, text, cancelled);
        if (tokens.isEmpty() || cancelled.getAsBoolean()) return null;
        LuaStyles out = new LuaStyles();
        for (var token : tokens) {
            if (cancelled.getAsBoolean()) return null;
            if (out.offset < token.getStart()) {
                out.emit(TEXT_NORMAL);
                out.advance(text, token.getStart());
            }
            out.emit(color(token.getKind()));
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

    private void emit(int style) {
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
