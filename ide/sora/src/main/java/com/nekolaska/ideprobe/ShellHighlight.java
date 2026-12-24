package com.nekolaska.ideprobe;

import java.util.Locale;

import static com.nekolaska.editor.LuaHighlight.Kind.*;

/** Basic shell and batch tokens. Quotes are opaque; no expansion, heredocs or command parsing. */
final class ShellHighlight {
    private static final String SH = " if then elif else fi for in while until do done case esac function "
            + "return break continue exit export local readonly unset set shift source echo printf cd test exec ";
    private static final String BAT = " if else for in do goto call exit set setlocal endlocal echo off on "
            + "pause shift cd pushd popd start copy move del dir mkdir rmdir type exist defined errorlevel ";

    private final HighlightTokens out;
    private final String text;
    private final boolean bat;
    private int i;

    static void scan(String ext, HighlightTokens out) {
        new ShellHighlight(out, ext.equals("bat")).scan();
    }

    private ShellHighlight(HighlightTokens out, boolean bat) {
        this.out = out;
        text = out.text;
        this.bat = bat;
    }

    private char take() {
        if ((i & 511) == 0) out.check();
        return text.charAt(i++);
    }

    private char peek() {
        return i < text.length() ? text.charAt(i) : '\0';
    }

    private static boolean word(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    private void scan() {
        boolean command = true, boundary = true;
        while (i < text.length()) {
            int start = i;
            char c = take();
            if (Character.isWhitespace(c)) {
                if (c == '\r' || c == '\n') command = true;
                boundary = true;
                continue;
            }
            if (bat && command && c == '@') continue;
            boolean comment = bat ? command && batchComment(start) : boundary && c == '#';
            if (comment) {
                while (i < text.length() && peek() != '\r' && peek() != '\n') take();
                out.add(start, i, COMMENT);
            } else if (c == '"' || (!bat && c == '\'')) {
                while (i < text.length() && !(bat && (peek() == '\r' || peek() == '\n'))) {
                    char ch = take();
                    if (ch == c) break;
                    if (!bat && c == '"' && ch == '\\' && i < text.length()) take();
                }
                out.add(start, i, STRING);
            } else if (c == (bat ? '^' : '\\')) {
                if (i < text.length()) take();
            } else if (bat ? c == '%' || c == '!' : c == '$') {
                if (variable(c)) out.add(start, i, FUNCTION);
            } else if (word(c)) {
                while (word(peek())) take();
                if (boundary && i - start <= 12) {
                    String name = text.substring(start, i);
                    if (bat) name = name.toLowerCase(Locale.ROOT);
                    if ((bat ? BAT : SH).contains(" " + name + " ")) out.add(start, i, KEYWORD);
                }
            } else if ((bat ? "|&()<>" : ";|&()<>").indexOf(c) >= 0) {
                out.add(start, i, OPERATOR);
                command = boundary = true;
                continue;
            }
            command = boundary = false;
        }
    }

    private boolean batchComment(int start) {
        if (text.startsWith("::", start)) return true;
        return text.regionMatches(true, start, "rem", 0, 3)
                && (start + 3 == text.length() || Character.isWhitespace(text.charAt(start + 3)));
    }

    private boolean variable(char prefix) {
        if (bat ? prefix == '%' && Character.isDigit(peek()) : "#$@*?!-0123456789".indexOf(peek()) >= 0) {
            take();
            return true;
        }
        boolean braces = !bat && peek() == '{';
        if (braces) take();
        if (!word(peek())) return false;
        while (word(peek())) take();
        if (!bat && !braces) return true;
        if (peek() != (braces ? '}' : prefix)) return false;
        take();
        return true;
    }
}
