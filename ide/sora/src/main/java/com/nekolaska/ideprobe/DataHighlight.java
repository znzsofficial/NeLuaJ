package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight.Kind;

import static com.nekolaska.editor.LuaHighlight.Kind.*;

/** Lexical colors only. Never resolve properties, YAML tags, aliases or embedded expressions. */
final class DataHighlight {
    private final HighlightTokens out;
    private final String text;
    private final int size;

    static void scan(String ext, HighlightTokens out) {
        var scanner = new DataHighlight(out);
        switch (ext) {
            case "json", "jsonc" -> scanner.json(ext.equals("jsonc"));
            case "properties", "ini", "cfg", "toml", "yaml", "yml" -> scanner.config(ext);
        }
    }

    private DataHighlight(HighlightTokens out) {
        this.out = out;
        text = out.text;
        size = text.length();
    }

    private int lineEnd(int i) {
        while (i < size && text.charAt(i) != '\r' && text.charAt(i) != '\n') {
            if ((i & 1023) == 0) out.check();
            i++;
        }
        return i;
    }

    private int spaces(int i, int end) {
        while (i < end && Character.isWhitespace(text.charAt(i))) {
            if ((i & 1023) == 0) out.check();
            i++;
        }
        return i;
    }

    private int quoted(int i, int end, boolean yaml) {
        char quote = text.charAt(i++);
        while (i < end) {
            if ((i & 1023) == 0) out.check();
            char c = text.charAt(i);
            if (c == '\r' || c == '\n') break;
            i++;
            if (c == quote) {
                if (yaml && c == '\'' && i < end && text.charAt(i) == '\'') i++;
                else break;
            } else if (quote == '"' && c == '\\' && i < end && "\r\n".indexOf(text.charAt(i)) < 0) {
                i++;
            }
        }
        return i;
    }

    private void json(boolean comments) {
        int i = 0;
        while ((i = spaces(i, size)) < size) {
            out.check();
            char c = text.charAt(i);
            int start = i;
            if (c == '"') {
                i = quoted(i, size, false);
                int next = spaces(i, size);
                out.add(start, i, next < size && text.charAt(next) == ':' ? FUNCTION : STRING);
            } else if (comments && text.startsWith("//", i)) {
                i = lineEnd(i + 2);
                out.add(start, i, COMMENT);
            } else if (comments && text.startsWith("/*", i)) {
                i += 2;
                while (i < size && !text.startsWith("*/", i)) {
                    if ((i & 1023) == 0) out.check();
                    i++;
                }
                i = Math.min(size, i + 2);
                out.add(start, i, COMMENT);
            } else if ("{}[],:".indexOf(c) >= 0) {
                out.add(start, i + 1, OPERATOR);
                i++;
            } else {
                do {
                    if ((i & 1023) == 0) out.check();
                    i++;
                } while (i < size && !Character.isWhitespace(text.charAt(i))
                        && "{}[],:\"/".indexOf(text.charAt(i)) < 0);
                Kind kind = scalar(start, i);
                if (kind != STRING) out.add(start, i, kind);
            }
        }
    }

    // Only complete decimal literals. Keep malformed exponents and identifier suffixes uncolored in JSON.
    private Kind scalar(int i, int end) {
        if ((end - i == 4 && (text.startsWith("true", i) || text.startsWith("null", i)))
                || (end - i == 5 && text.startsWith("false", i))) return KEYWORD;
        if (text.charAt(i) == '-') i++;
        int integer = digits(i, end);
        if (integer == i || (integer - i > 1 && text.charAt(i) == '0')) return STRING;
        i = integer;
        if (i < end && text.charAt(i) == '.') {
            int fraction = digits(++i, end);
            if (fraction == i) return STRING;
            i = fraction;
        }
        if (i < end && "eE".indexOf(text.charAt(i)) >= 0) {
            i++;
            if (i < end && "+-".indexOf(text.charAt(i)) >= 0) i++;
            int exponent = digits(i, end);
            if (exponent == i) return STRING;
            i = exponent;
        }
        return i == end ? NUMBER : STRING;
    }

    private int digits(int i, int end) {
        while (i < end && text.charAt(i) >= '0' && text.charAt(i) <= '9') i++;
        return i;
    }

    private void config(String ext) {
        boolean properties = ext.equals("properties");
        boolean yaml = ext.equals("yaml") || ext.equals("yml");
        boolean ini = ext.equals("ini") || ext.equals("cfg");
        boolean continued = false;
        for (int row = 0; row < size;) {
            out.check();
            int end = lineEnd(row);
            int i = spaces(row, end);
            if (properties) continued = property(i, end, continued);
            else if (i < end) configLine(i, end, yaml, ini);
            row = end + 1;
            if (row < size && text.charAt(end) == '\r' && text.charAt(row) == '\n') row++;
        }
    }

    private boolean property(int i, int end, boolean continued) {
        if (i == end) return false;
        if (!continued) {
            if ("#!".indexOf(text.charAt(i)) >= 0) {
                out.add(i, end, COMMENT);
                return false;
            }
            int key = i;
            while (i < end && !Character.isWhitespace(text.charAt(i)) && "=:".indexOf(text.charAt(i)) < 0) {
                if (text.charAt(i++) == '\\' && i < end) i++;
            }
            if (key < i) out.add(key, i, FUNCTION);
            i = spaces(i, end);
            if (i < end && "=:".indexOf(text.charAt(i)) >= 0) {
                out.add(i, i + 1, OPERATOR);
                i++;
            }
            i = spaces(i, end);
        }
        if (i < end) out.add(i, end, STRING);
        int tail = end;
        while (tail > i && text.charAt(tail - 1) == '\\') tail--;
        return ((end - tail) & 1) != 0;
    }

    private void configLine(int i, int end, boolean yaml, boolean ini) {
        if (!yaml && text.charAt(i) == '[') {
            int section = i;
            while (i < end && text.charAt(i++) != ']') { /* section name */ }
            if (i < end && text.charAt(i) == ']') i++;
            out.add(section, i, FUNCTION);
        }
        boolean allowKey = true;
        while ((i = spaces(i, end)) < end) {
            out.check();
            char c = text.charAt(i);
            if (c == '#' || (ini && c == ';')) {
                out.add(i, end, COMMENT);
                return;
            }
            if ((allowKey && separator(i, end, yaml, ini)) || (!ini && "[]{},".indexOf(c) >= 0)
                    || (yaml && c == '-' && (i + 1 == end || Character.isWhitespace(text.charAt(i + 1))))) {
                if (ini) allowKey = false;
                out.add(i, i + 1, OPERATOR);
                i++;
                continue;
            }
            int start = i;
            if (c == '"' || c == '\'') i = quoted(i, end, yaml);
            else {
                i++;
                while (i < end) {
                    char next = text.charAt(i);
                    if ((allowKey && separator(i, end, yaml, ini)) || (!ini && "[]{},".indexOf(next) >= 0)) break;
                    if ((next == '#' || (ini && next == ';'))
                            && ((!ini && !yaml) || Character.isWhitespace(text.charAt(i - 1)))) break;
                    i++;
                }
            }
            int stop = i;
            while (stop > start && Character.isWhitespace(text.charAt(stop - 1))) stop--;
            i = spaces(i, end);
            boolean key = allowKey && separator(i, end, yaml, ini);
            out.add(start, stop, key ? FUNCTION : scalar(start, stop));
        }
    }

    private boolean separator(int i, int end, boolean yaml, boolean ini) {
        if (i >= end) return false;
        char c = text.charAt(i);
        if (yaml) return c == ':' && (i + 1 == end || Character.isWhitespace(text.charAt(i + 1)));
        return c == '=' || (ini && c == ':' && !text.startsWith("://", i));
    }
}
