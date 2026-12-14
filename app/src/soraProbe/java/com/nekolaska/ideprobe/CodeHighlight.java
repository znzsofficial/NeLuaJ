package com.nekolaska.ideprobe;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static com.nekolaska.editor.LuaHighlight.Kind.*;

/** Lexical hints only. Treat templates as strings and never evaluate embedded code. */
final class CodeHighlight {
    private static final String FLOW = "break continue do else for if return while ";
    private static final String OBJECT = FLOW + "class try catch finally throw this super true false null ";
    private static final String TYPES = "byte char double float int long short void ";
    private static final String JVM = OBJECT + TYPES + "abstract assert boolean case default enum extends final "
            + "implements import instanceof interface native new package private protected public static "
            + "switch synchronized throws transient volatile ";
    private static final String SCRIPT = OBJECT + "async await case const debugger default delete export extends "
            + "function import in instanceof let new of static switch typeof undefined var void with yield ";
    private static final String NATIVE = FLOW + "auto case char const default double enum extern float goto int "
            + "long register short signed sizeof static struct switch typedef union unsigned void volatile ";

    private enum Dialect {
        JAVA(JVM + "record sealed permits var yield strictfp"),
        GROOVY(JVM + "as def in trait var"),
        KOTLIN(OBJECT + "as by companion const constructor data enum fun "
                + "import in infix init inline interface internal is object open operator override package private "
                + "protected public sealed suspend typealias val var when abstract lateinit out vararg"),
        JS(SCRIPT),
        TS(SCRIPT + "abstract any as boolean declare enum implements infer "
                + "interface keyof namespace never number private protected public readonly string type unknown"),
        C(NATIVE + "bool true false inline restrict _Bool _Atomic"),
        CPP(NATIVE + "alignas bool catch class constexpr decltype delete "
                + "explicit false friend inline mutable namespace new noexcept nullptr operator private protected "
                + "public static_cast template this throw true try typename using virtual override"),
        CSS("");

        private final Set<String> words;
        private final int maxLength;

        Dialect(String list) {
            words = new HashSet<>(Arrays.asList(list.split(" ")));
            int longest = 0;
            for (String word : words) longest = Math.max(longest, word.length());
            maxLength = longest;
        }
    }

    private final HighlightTokens out;
    private final String text;
    private final Dialect dialect;
    private int i;

    static void scan(String ext, HighlightTokens out) {
        new CodeHighlight(ext, out).scan();
    }

    private CodeHighlight(String ext, HighlightTokens out) {
        this.out = out;
        text = out.text;
        dialect = switch (ext) {
            case "java" -> Dialect.JAVA;
            case "kt", "kts" -> Dialect.KOTLIN;
            case "gradle", "groovy" -> Dialect.GROOVY;
            case "js" -> Dialect.JS;
            case "ts" -> Dialect.TS;
            case "c", "h" -> Dialect.C;
            case "cpp", "hpp" -> Dialect.CPP;
            case "css" -> Dialect.CSS;
            default -> throw new IllegalArgumentException(ext);
        };
    }

    private char peek() {
        return i < text.length() ? text.charAt(i) : '\0';
    }

    private char take() {
        if ((i & 511) == 0) out.check();
        return text.charAt(i++);
    }

    private void scan() {
        boolean css = dialect == Dialect.CSS;
        boolean script = dialect == Dialect.JS || dialect == Dialect.TS;
        boolean nativeCode = dialect == Dialect.C || dialect == Dialect.CPP;
        int braces = 0;
        while (i < text.length()) {
            int start = i;
            char c = take();
            if (Character.isWhitespace(c)) continue;
            if (c == '/' && peek() == '*') {
                blockComment();
                out.add(start, i, COMMENT);
            } else if (!css && c == '/' && peek() == '/') {
                while (i < text.length() && peek() != '\r' && peek() != '\n') take();
                out.add(start, i, COMMENT);
            } else if (c == '"' || c == '\'' || (c == '`' && (script || dialect == Dialect.KOTLIN))) {
                quoted(c);
                out.add(start, i, STRING);
            } else if (css && c == '#') {
                while (Character.digit(peek(), 16) >= 0) take();
                int size = i - start - 1;
                if (braces > 0 && (size == 3 || size == 4 || size == 6 || size == 8)
                        && !Character.isLetterOrDigit(peek())) out.add(start, i, NUMBER);
            } else if (digit(c) || (c == '.' && digit(peek()))) {
                number(c);
                out.add(start, i, NUMBER);
            } else if ((nativeCode && c == '#') || (css && c == '@')) {
                wordEnd(css);
                out.add(start, i, KEYWORD);
            } else if (Character.isJavaIdentifierStart(text.codePointAt(start)) || (css && c == '-')) {
                if (Character.isSupplementaryCodePoint(text.codePointAt(start))) take();
                wordEnd(css);
                int end = i;
                while (peek() == ' ' || peek() == '\t') take();
                if (css ? braces > 0 && peek() == ':'
                        : end - start <= dialect.maxLength && dialect.words.contains(text.substring(start, end))) {
                    out.add(start, end, KEYWORD);
                } else if (peek() == '(') {
                    out.add(start, end, FUNCTION);
                }
            } else if ("{}[]();:.,=+-*/%!~^&|<>?".indexOf(c) >= 0) {
                if (c == '{') braces++;
                if (c == '}' && braces > 0) braces--;
                out.add(start, i, OPERATOR);
            }
        }
    }

    private void wordEnd(boolean css) {
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            if (!Character.isJavaIdentifierPart(cp) && !(css && cp == '-')) break;
            take();
            if (Character.isSupplementaryCodePoint(cp)) take();
        }
    }

    private void blockComment() {
        take();
        int depth = 1;
        while (i < text.length()) {
            char c = take();
            if (c == '*' && peek() == '/') {
                take();
                if (--depth == 0) return;
            } else if (dialect == Dialect.KOTLIN && c == '/' && peek() == '*') {
                take();
                depth++;
            }
        }
    }

    private void quoted(char quote) {
        boolean triple = (dialect == Dialect.GROOVY || (quote == '"' && (dialect == Dialect.JAVA || dialect == Dialect.KOTLIN)))
                && peek() == quote && i + 1 < text.length() && text.charAt(i + 1) == quote;
        if (triple) {
            take();
            take();
        }
        boolean multiline = triple || (quote == '`' && dialect != Dialect.KOTLIN);
        while (i < text.length()) {
            if (!multiline && (peek() == '\r' || peek() == '\n')) return;
            char c = take();
            if (c == '\\' && !(triple && dialect == Dialect.KOTLIN) && i < text.length()) {
                if (take() == '\r' && peek() == '\n') take();
            } else if (c == quote) {
                if (!triple) return;
                if (peek() == quote && i + 1 < text.length() && text.charAt(i + 1) == quote) {
                    take();
                    take();
                    return;
                }
            }
        }
    }

    private static boolean digit(char c) {
        return c >= '0' && c <= '9';
    }

    private void number(char first) {
        if (first == '0' && "xXbBoO".indexOf(peek()) >= 0) {
            char prefix = Character.toLowerCase(take());
            int radix = prefix == 'x' ? 16 : prefix == 'b' ? 2 : 8;
            while (peek() == '_' || Character.digit(peek(), radix) >= 0) take();
            return;
        }
        while (digit(peek()) || peek() == '_') take();
        if (first != '.' && peek() == '.' && i + 1 < text.length() && digit(text.charAt(i + 1))) {
            take();
            while (digit(peek()) || peek() == '_') take();
        }
        if (peek() == 'e' || peek() == 'E') {
            int exp = i + 1;
            if (exp < text.length() && "+-".indexOf(text.charAt(exp)) >= 0) exp++;
            if (exp < text.length() && digit(text.charAt(exp))) {
                while (i < exp || digit(peek())) take();
            }
        }
    }
}
