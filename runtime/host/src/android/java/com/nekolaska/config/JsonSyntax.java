package com.nekolaska.config;

import java.util.HashSet;
import org.json.JSONTokener;
import org.json.JSONException;

import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

/** One strict JSON value. Count UTF-8 bytes while parsing the original UTF-16 snapshot. */
public final class JsonSyntax {
    private static final int MAX_DEPTH = 64;
    private static final Result OK = new Result(0, 0, 0, "");

    public static final class Result {
        public final int line, start, end;
        public final String message;

        Result(int line, int start, int end, String message) {
            this.line = line;
            this.start = start;
            this.end = end;
            this.message = message;
        }
    }

    private final String source;
    private final BooleanSupplier cancelled;
    private final int limit;
    private final boolean uniqueKeys;
    private int offset, bytes, lastVisibleEnd, nextPoll;
    private int line = 1;
    private String target, member, rootKey;
    private boolean locating;
    private int targetItem = -1;
    private Result match;
    private RootValue rootValue;
    private ValueRange ranges;

    /** Post-order spans in the original UTF-16 snapshot. Non-members use a null
     * key and -1 key bounds. As for RootValue, discard all spans on failure. */
    public interface ValueRange {
        void accept(int depth, String key, int keyStart, int keyEnd, int start, int end);
    }

    public static Result inspect(String source, BooleanSupplier cancelled, int limit, ValueRange ranges) {
        if (source == null || source.length() > limit || cancelled.getAsBoolean()) return null;
        try {
            JsonSyntax parser = new JsonSyntax(source, cancelled, limit, true);
            parser.ranges = ranges;
            return parser.document();
        } catch (CancellationException unavailable) {
            return null;
        }
    }

    /** UTF-16 value ranges in source order. Discard all observations if validation fails. */
    public interface RootValue {
        void accept(String key, int start, int end);
    }

    // Only on schema errors. Keys are decoded by the same strict pass as duplicate checks.
    static Result findKey(String text, String key, String child, int item, int limit) {
        if (text == null || text.length() > limit) return null;
        JsonSyntax parser = new JsonSyntax(text, () -> false, limit, true);
        parser.locating = true;
        parser.target = key;
        parser.member = child;
        parser.targetItem = item;
        try {
            return parser.document() == OK ? parser.match : null;
        } catch (CancellationException unavailable) {
            return null;
        }
    }

    private JsonSyntax(String source, BooleanSupplier cancelled, int limit, boolean uniqueKeys) {
        this.source = source;
        this.cancelled = cancelled;
        this.limit = limit;
        this.uniqueKeys = uniqueKeys;
    }

    /** Null means unavailable. Only a completed, valid snapshot returns line zero. */
    public static Result check(String source, BooleanSupplier cancelled, int limit, boolean uniqueKeys) {
        return check(source, cancelled, limit, uniqueKeys, null);
    }

    public static Result check(String source, BooleanSupplier cancelled, int limit, boolean uniqueKeys, RootValue values) {
        if (source == null || source.length() > limit || cancelled.getAsBoolean()) return null;
        try {
            JsonSyntax parser = new JsonSyntax(source, cancelled, limit, uniqueKeys);
            parser.rootValue = values;
            return parser.document();
        } catch (CancellationException unavailable) {
            return null;
        }
    }

    private Result document() {
        if (take('\uFEFF')) lastVisibleEnd = 0;
        spaces();
        // Missing fields or an unexpected root type have no key span.
        if (locating && peek() >= 0) match = new Result(line, offset, offset + 1, "");
        int start = offset;
        Result error = value(0);
        if (error == null && ranges != null) ranges.accept(0, null, -1, -1, start, offset);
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
        HashSet<String> keys = object && uniqueKeys ? new HashSet<>() : null;
        char close = object ? '}' : ']';
        advance();
        spaces();
        if (take(close)) return null;
        int index = 0;
        while (true) {
            String decoded = null;
            int keyStart = -1, keyEnd = -1;
            if (object) {
                if (peek() != '"') return error("Expected a double-quoted key");
                int start = offset;
                Result keyError = string();
                if (keyError != null) return keyError;
                if (keys != null) {
                    try {
                        String key = new JSONTokener(source.substring(start + 1, offset)).nextString('"');
                        if (!keys.add(key)) return new Result(line, start, offset, "Duplicate JSON key");
                        decoded = key;
                        keyStart = start;
                        keyEnd = offset;
                        if (depth == 0) rootKey = key;
                        if (target != null) {
                            if (target.equals(rootKey) && (depth == 0 || depth == 1 && key.equals(member)))
                                match = new Result(line, start, offset, "");
                        }
                    } catch (JSONException invalid) {
                        return new Result(line, start, offset, "Invalid JSON key");
                    }
                }
                spaces();
                if (!take(':')) return error("Expected ':' after key");
                spaces();
            }
            int valueStart = offset, valueLine = line;
            Result error = value(depth + 1);
            if (error != null) return error;
            if (ranges != null) ranges.accept(depth + 1, decoded, keyStart, keyEnd, valueStart, offset);
            if (rootValue != null && object && depth == 0) rootValue.accept(rootKey, valueStart, offset);
            if (!object && depth == 1 && index == targetItem && target != null && target.equals(rootKey))
                match = new Result(valueLine, valueStart, offset, "");
            index++;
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
        if (bytes > limit) throw new CancellationException();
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
