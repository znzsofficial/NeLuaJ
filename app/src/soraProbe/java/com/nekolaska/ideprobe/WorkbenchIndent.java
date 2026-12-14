package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;
import com.nekolaska.editor.LuaHighlight.Token;

import java.util.List;

import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.lang.styling.TextStyle;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;

import static com.nekolaska.editor.LuaHighlight.Kind.*;

/** One optional step on Enter. Sora already inherits the current indentation. */
final class WorkbenchIndent {
    static final int MAX_UNITS = 1024;

    // Use the editor's adjusted spans as a veto, never scan earlier lines on the IME thread.
    static boolean startsInText(Styles styles, int line) {
        if (styles == null || styles.getSpans() == null || line < 0 || line >= styles.getSpans().getLineCount())
            return false;
        var row = styles.getSpans().read().getSpansOnLine(line);
        if (row.isEmpty() || row.get(0).getColumn() != 0) return false;
        int color = TextStyle.getForegroundColorId(row.get(0).getStyle());
        return color == EditorColorScheme.COMMENT || color == EditorColorScheme.LITERAL;
    }

    static boolean increase(String ext, String beforeCaret, String afterCaret) {
        if (beforeCaret.isEmpty() || beforeCaret.length() > MAX_UNITS - afterCaret.length()
                || !blank(afterCaret, 0, afterCaret.length())
                || beforeCaret.indexOf('\r') >= 0 || beforeCaret.indexOf('\n') >= 0
                || beforeCaret.indexOf('\0') >= 0) return false;
        boolean lua = ext.equals("lua") || ext.equals("aly");
        boolean json = ext.equals("json") || ext.equals("jsonc");
        if (!lua && !json && !FileHighlight.blockComment(ext).equals("c")) return false;

        // Keep semantic analysis off the input path, even for small documents.
        List<Token> tokens = lua ? LuaHighlight.scan(beforeCaret, () -> false)
                : FileHighlight.scan(ext, beforeCaret, () -> false);
        int last = tokens.size() - 1, stop = beforeCaret.length();
        if (last < 0) return false;
        Token tail = tokens.get(last);
        if (tail.getKind() == COMMENT) {
            stop = tail.getStart();
            if (last == 0 || !beforeCaret.startsWith(lua ? "--" : "//", stop)
                    || beforeCaret.startsWith("--[", stop)) return false;
            tail = tokens.get(--last);
        }
        // Code highlighters omit unstyled words. A token preceding such a word
        // cannot act as the end of the line.
        if (!blank(beforeCaret, tail.getEnd(), stop)) return false;
        String end = word(beforeCaret, tail);
        if (tail.getKind() == OPERATOR && (end.equals("{") || !lua && end.equals("[")
                || !json && end.equals("("))) return true;
        if (!lua) return false;
        String first = word(beforeCaret, tokens.get(0));
        return switch (end) {
            case "then" -> last >= 2 && (first.equals("if") || first.equals("elseif"));
            case "do" -> last == 0 || first.equals("for") || first.equals("while") || first.equals("switch");
            case "else", "repeat", "try", "finally", "default" -> last == 0;
            case ")" -> functionHeader(beforeCaret, tokens, last);
            default -> last == 1 && (first.equals("case") || first.equals("switch") || first.equals("when"))
                    && (tail.getKind() == NAME || tail.getKind() == NUMBER);
        };
    }

    private static boolean blank(String line, int from, int to) {
        for (int i = from; i < to; i++) {
            if (line.charAt(i) != ' ' && line.charAt(i) != '\t') return false;
        }
        return true;
    }

    private static String word(String line, Token token) {
        return line.substring(token.getStart(), token.getEnd());
    }

    private static boolean functionHeader(String line, List<Token> tokens, int last) {
        int p = last - 1;
        while (p >= 0 && !word(line, tokens.get(p)).equals("(")) {
            Token arg = tokens.get(p--);
            if (arg.getKind() != NAME && !word(line, arg).equals(",") && !word(line, arg).equals("..."))
                return false;
        }
        if (--p < 0) return false;
        String name = word(line, tokens.get(p));
        if (name.equals("function")) return true;
        if (name.equals("catch")) return p == 0;
        if (tokens.get(p).getKind() != FUNCTION) return false;
        if (p == 1 && word(line, tokens.get(0)).equals("local")) return true;
        while (p >= 2 && tokens.get(p - 2).getKind() == NAME
                && (word(line, tokens.get(p - 1)).equals(".") || word(line, tokens.get(p - 1)).equals(":"))) p -= 2;
        return p > 0 && word(line, tokens.get(p - 1)).equals("function");
    }
}
