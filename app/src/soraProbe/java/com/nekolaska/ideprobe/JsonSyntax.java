package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaSyntax;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** One strict JSON value. Count UTF-8 bytes while parsing the original UTF-16 snapshot. */
final class JsonSyntax {
    private static final int MAX_DEPTH = 64;
    private static final Result OK = new Result(0, 0, 0, "");

    static final class Result {
        final int line, start, end;
        final String message;

        private Result(int line, int start, int end, String message) {
            this.line = line;
            this.start = start;
            this.end = end;
            this.message = message;
        }
    }

    private final String source;
    private final BooleanSupplier cancelled;
    private int offset, bytes, lastVisibleEnd, nextPoll;
    private int line = 1;

    private JsonSyntax(String source, BooleanSupplier cancelled) {
        this.source = source;
        this.cancelled = cancelled;
    }

    /** Null means unavailable. Only a completed, valid snapshot returns line zero. */
    static Result check(String source, BooleanSupplier cancelled) {
        if (source == null || source.length() > LuaSyntax.MAX_BYTES || cancelled.getAsBoolean()) return null;
        try {
            return new JsonSyntax(source, cancelled).document();
        } catch (CancellationException unavailable) {
            return null;
        }
    }

    private Result document() {
        if (take('\uFEFF')) lastVisibleEnd = 0;
        spaces();
        Result error = value(0);
        if (error == null) {
            spaces();
            if (offset < source.length()) error = error("Unexpected text after JSON value");
        }
        // An early syntax error must not bypass the byte and encoding limits.
        while (offset < source.length()) advance();
        if (cancelled.getAsBoolean()) return null;
        return error == null ? OK : error;
    }

    private Result value(int depth) {
        int c = peek();
        if (c == '"') return string();
        if (c == 't') return literal("true");
        if (c == 'f') return literal("false");
        if (c == 'n') return literal("null");
        if (c == '-' || digit(c)) return number();
        if (c != '{' && c != '[') return error("Expected a JSON value");
        if (depth >= MAX_DEPTH) throw new CancellationException();
        boolean object = c == '{';
        char close = object ? '}' : ']';
        advance();
        spaces();
        if (take(close)) return null;
        while (true) {
            if (object) {
                if (peek() != '"') return error("Expected a double-quoted key");
                Result keyError = string();
                if (keyError != null) return keyError;
                spaces();
                if (!take(':')) return error("Expected ':' after key");
                spaces();
            }
            Result error = value(depth + 1);
            if (error != null) return error;
            spaces();
            if (take(close)) return null;
            if (!take(',')) return error(object ? "Expected ',' or '}'" : "Expected ',' or ']'");
            spaces();
        }
    }

    private Result string() {
        advance();
        while (offset < source.length()) {
            if (take('"')) return null;
            if (peek() < 0x20) return error("Unescaped control character in string");
            if (!take('\\')) {
                advance();
            } else if (take('u')) {
                for (int i = 0; i < 4; i++) {
                    int c = peek();
                    if (!digit(c) && !(c >= 'a' && c <= 'f') && !(c >= 'A' && c <= 'F')) {
                        return error("Expected four hexadecimal digits after Unicode escape");
                    }
                    advance();
                }
            } else if ("\"\\/bfnrt".indexOf(peek()) >= 0) {
                advance();
            } else return error("Invalid JSON escape");
        }
        return error("Unterminated string");
    }

    private Result literal(String name) {
        for (int i = 0; i < name.length(); i++) {
            if (!take(name.charAt(i))) return error("Expected '" + name + "'");
        }
        return null;
    }

    private Result number() {
        take('-');
        if (take('0')) {
            if (digit(peek())) return error("Leading zero in number");
        } else if (!digits()) return error("Expected a digit");
        if (take('.') && !digits()) return error("Expected a digit after decimal point");
        if (take('e') || take('E')) {
            if (!take('+')) take('-');
            if (!digits()) return error("Expected exponent digits");
        }
        return null;
    }

    private static boolean digit(int c) {
        return c >= '0' && c <= '9';
    }

    private boolean digits() {
        int start = offset;
        while (digit(peek())) advance();
        return offset > start;
    }

    private void spaces() {
        while (" \t\r\n".indexOf(peek()) >= 0) advance();
    }

    private int peek() {
        return offset < source.length() ? source.charAt(offset) : -1;
    }

    private boolean take(char c) {
        if (peek() != c) return false;
        advance();
        return true;
    }

    private void advance() {
        if (offset >= nextPoll) {
            if (cancelled.getAsBoolean()) throw new CancellationException();
            nextPoll = offset + 1024;
        }
        int cp = source.codePointAt(offset);
        if (cp >= 0xD800 && cp <= 0xDFFF) throw new CancellationException();
        bytes += cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4;
        if (bytes > LuaSyntax.MAX_BYTES) throw new CancellationException();
        if (cp == '\r' || (cp == '\n' && (offset == 0 || source.charAt(offset - 1) != '\r'))) line++;
        offset += Character.charCount(cp);
        if (!Character.isWhitespace(cp)) lastVisibleEnd = offset;
    }

    private Result error(String message) {
        int c = peek();
        if (c < 0 || c == '\r' || c == '\n') {
            int start = lastVisibleEnd == 0 ? 0 : source.offsetByCodePoints(lastVisibleEnd, -1);
            return new Result(line, start, lastVisibleEnd, message);
        }
        return new Result(line, offset, source.offsetByCodePoints(offset, 1), message);
    }
}
