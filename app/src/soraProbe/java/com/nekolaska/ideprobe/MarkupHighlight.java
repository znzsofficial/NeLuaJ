package com.nekolaska.ideprobe;

import static com.nekolaska.editor.LuaHighlight.Kind.*;

/** Presentation only. No XML parser, entity expansion, link loading or embedded language execution. */
final class MarkupHighlight {
    private final HighlightTokens out;
    private final String text;
    private final int size;
    private int reads;

    static void scan(String ext, HighlightTokens out) {
        var scanner = new MarkupHighlight(out);
        switch (ext) {
            case "md", "markdown" -> scanner.markdown();
            case "html", "htm" -> scanner.tags(true);
            case "xml", "svg" -> scanner.tags(false);
        }
    }

    private MarkupHighlight(HighlightTokens out) {
        this.out = out;
        text = out.text;
        size = text.length();
    }

    private char at(int i) {
        if ((reads++ & 1023) == 0) out.check();
        return text.charAt(i);
    }

    private boolean space(int i) {
        return Character.isWhitespace(at(i));
    }

    private static boolean nameStart(char c) {
        return Character.isLetter(c) || c == ':' || c == '_';
    }

    private int nameEnd(int i) {
        while (i < size) {
            char c = at(i);
            if (!nameStart(c) && !Character.isDigit(c) && c != '-' && c != '.') break;
            i++;
        }
        return i;
    }

    private int through(int i, String delimiter) {
        while (i < size) {
            if (at(i) == delimiter.charAt(0) && text.startsWith(delimiter, i)) return i + delimiter.length();
            i++;
        }
        return size;
    }

    private int entity(int start) {
        int i = start + 1;
        if (i < size && at(i) == '#') {
            i++;
            int radix = i < size && at(i) == 'x' ? 16 : 10;
            if (radix == 16) i++;
            int digits = i;
            while (i < size && Character.digit(at(i), radix) >= 0) i++;
            if (digits == i) return i;
        } else if (i < size && nameStart(at(i))) {
            i = nameEnd(i);
        } else return i;
        if (i < size && at(i) == ';') out.add(start, ++i, NUMBER);
        return i;
    }

    private void tags(boolean html) {
        int i = 0;
        while (i < size) {
            int start = i;
            char c = at(i++);
            if (c == '&') {
                i = entity(start);
            } else if (c == '<') {
                if (text.startsWith("<!--", start)) {
                    i = through(start + 4, "-->");
                    out.add(start, i, COMMENT);
                } else if (text.startsWith("<![CDATA[", start)) {
                    i = through(start + 9, "]]>");
                    out.add(start, i, STRING);
                } else if (i < size && at(i) == '!') {
                    i = declaration(i + 1);
                    out.add(start, i, COMMENT);
                } else {
                    boolean closing = i < size && at(i) == '/';
                    if (closing || (i < size && at(i) == '?')) i++;
                    if (i == size || !nameStart(at(i))) continue;
                    int name = i;
                    i = nameEnd(i);
                    out.add(name, i, KEYWORD);
                    int end = attributes(i);
                    if (html && !closing && end > i && at(end - 1) == '>' && at(end - 2) != '/') {
                        for (String tag : RAW_HTML) {
                            if (i - name == tag.length() && text.regionMatches(true, name, tag, 0, tag.length())) {
                                end = rawEnd(end, tag);
                                break;
                            }
                        }
                    }
                    i = end;
                }
            }
        }
    }

    private static final String[] RAW_HTML = {"script", "style", "textarea", "title"};

    private int rawEnd(int i, String tag) {
        while (i < size) {
            int end = i + 2 + tag.length();
            if (at(i) == '<' && end < size && at(i + 1) == '/'
                    && text.regionMatches(true, i + 2, tag, 0, tag.length())
                    && (at(end) == '>' || space(end))) break;
            i++;
        }
        return i;
    }

    private int declaration(int i) {
        int depth = 0;
        while (i < size) {
            char c = at(i++);
            if (c == '\'' || c == '"') i = through(i, String.valueOf(c));
            else if (c == '[') depth++;
            else if (c == ']' && depth > 0) depth--;
            else if (c == '>' && depth == 0) break;
        }
        return i;
    }

    private int attributes(int i) {
        while (i < size) {
            char c = at(i);
            if (c == '>') return i + 1;
            if (c == '<') break;
            int start = i++;
            if (nameStart(c)) {
                i = nameEnd(i);
                out.add(start, i, FUNCTION);
            } else if (c == '=') {
                while (i < size && space(i)) i++;
                if (i == size) break;
                start = i;
                char quote = at(i);
                if (quote == '\'' || quote == '"') {
                    i = through(i + 1, String.valueOf(quote));
                } else {
                    while (i < size && !space(i) && at(i) != '>' && at(i) != '<') i++;
                }
                if (i > start) out.add(start, i, STRING);
            }
        }
        return i;
    }

    private int run(int i, int end, char c) {
        while (i < end && at(i) == c) i++;
        return i;
    }

    private void markdown() {
        char fence = 0;
        int width = 0;
        for (int start = 0, end; start < size; start = end + 1) {
            end = start;
            while (end < size && at(end) != '\r' && at(end) != '\n') end++;
            if (start == end) continue;
            int i = run(start, end, ' ');
            if (fence != 0) {
                out.add(start, end, STRING);
                if (i - start <= 3) {
                    int j = run(i, end, fence);
                    if (j - i >= width) {
                        while (j < end && space(j)) j++;
                        if (j == end) fence = 0;
                    }
                }
                continue;
            }
            if (i == end) continue;
            char c = at(i);
            if ((c == '`' || c == '~') && i - start <= 3) {
                width = run(i, end, c) - i;
                if (width >= 3) {
                    fence = c;
                    out.add(start, end, STRING);
                    continue;
                }
            }
            if (c == '#' && i - start <= 3) {
                int j = run(i, end, c);
                if (j - i <= 6 && (j == end || space(j))) {
                    out.add(i, end, KEYWORD);
                    continue;
                }
            }
            int marker = i;
            if (c == '>') marker = run(i, end, '>');
            else if (c == '+' || c == '-' || c == '*') marker++;
            else if (Character.isDigit(c)) {
                int j = i + 1;
                while (j < end && Character.isDigit(at(j))) j++;
                if (j < end && (at(j) == '.' || at(j) == ')')) marker = j + 1;
            }
            if (marker > i && (c == '>' || marker == end || space(marker))) {
                out.add(i, marker, OPERATOR);
                i = marker;
            }
            inline(i, end);
        }
    }

    private void inline(int i, int end) {
        boolean label = false;
        while (i < end) {
            int start = i;
            char c = at(i++);
            if (c == '\\') i++;
            else if (c == '[') label = true;
            else if (c == '`') {
                i = run(i, end, c);
                int width = i - start;
                while (i < end) {
                    if (at(i++) != c) continue;
                    int close = i - 1;
                    i = run(i, end, c);
                    if (i - close == width) {
                        out.add(start, i, STRING);
                        break;
                    }
                }
            } else if (label && c == ']') {
                label = false;
                if (i == end || at(i) != '(') continue;
                int dest = ++i;
                int depth = 0;
                while (i < end && !space(i)) {
                    if (at(i) == '(') depth++;
                    if (at(i) == ')') {
                        if (depth == 0) break;
                        depth--;
                    }
                    i++;
                }
                if (i > dest && i < end && at(i) == ')') out.add(dest, i, FUNCTION);
            }
        }
    }
}
