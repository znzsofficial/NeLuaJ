package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** Explicit file types only. No content sniffing, project lookup or embedded interpreters. */
final class FileHighlight {
    private enum Family { LUA, DATA, MARKUP, CODE, SHELL, PLAIN }

    private static Family family(String ext) {
        return switch (ext) {
            case "lua", "aly" -> Family.LUA;
            case "json", "jsonc", "properties", "ini", "cfg", "toml", "yaml", "yml" -> Family.DATA;
            case "xml", "svg", "html", "htm", "md", "markdown" -> Family.MARKUP;
            case "java", "kt", "kts", "gradle", "groovy", "js", "ts", "css",
                    "c", "h", "cpp", "hpp" -> Family.CODE;
            case "sh", "bat" -> Family.SHELL;
            default -> Family.PLAIN;
        };
    }

    static String extension(String path) {
        int dot = path.lastIndexOf('.');
        if (dot <= Math.max(path.lastIndexOf('/'), path.lastIndexOf('\\'))) return "";
        String ext = path.substring(dot + 1).toLowerCase(Locale.ROOT);
        return family(ext) == Family.PLAIN ? "" : ext;
    }

    static String blockComment(String ext) {
        if (ext.equals("jsonc")) return "c";
        return switch (family(ext)) {
            case LUA -> "lua";
            case CODE -> "c";
            case MARKUP -> "xml";
            default -> "";
        };
    }

    static boolean codeWords(String ext) {
        Family family = family(ext);
        return family == Family.LUA || family == Family.CODE || family == Family.SHELL;
    }

    static List<LuaHighlight.Token> scan(String ext, String text, BooleanSupplier cancelled) {
        if (text.isEmpty() || text.length() > LuaHighlight.MAX_UNITS || cancelled.getAsBoolean()
                || text.indexOf('\0') >= 0) return Collections.emptyList();
        Family family = family(ext);
        if (family == Family.LUA) return ext.equals("lua")
                ? LuaHighlight.scanWithScopes(text, cancelled) : LuaHighlight.scan(text, cancelled);
        HighlightTokens out = new HighlightTokens(text, cancelled);
        try {
            switch (family) {
                case DATA -> DataHighlight.scan(ext, out);
                case MARKUP -> MarkupHighlight.scan(ext, out);
                case CODE -> CodeHighlight.scan(ext, out);
                case SHELL -> ShellHighlight.scan(ext, out);
                default -> { return Collections.emptyList(); }
            }
            out.check();
            return out.tokens;
        } catch (CancellationException ignored) {
            return Collections.emptyList();
        }
    }
}

/** One per immutable snapshot. Never publish a truncated prefix on cancellation or budget exhaustion. */
final class HighlightTokens {
    final String text;
    final List<LuaHighlight.Token> tokens = new ArrayList<>();
    private final BooleanSupplier cancelled;
    private int previousEnd;

    HighlightTokens(String text, BooleanSupplier cancelled) {
        this.text = text;
        this.cancelled = cancelled;
    }

    void check() {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }

    void add(int start, int end, LuaHighlight.Kind kind) {
        if (tokens.size() >= LuaHighlight.MAX_TOKENS) throw new CancellationException();
        if (start < previousEnd || end <= start || end > text.length() || splitsPair(start) || splitsPair(end))
            throw new IllegalArgumentException("Invalid token range " + start + ".." + end);
        tokens.add(new LuaHighlight.Token(start, end, kind));
        previousEnd = end;
    }

    private boolean splitsPair(int i) {
        if (i == 0 || i == text.length()) return false;
        char left = text.charAt(i - 1), right = text.charAt(i);
        return (left == '\r' && right == '\n') || Character.isSurrogatePair(left, right);
    }
}
