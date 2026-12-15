package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;
import com.nekolaska.editor.LuaSyntax;

import com.nekolaska.editor.EditorDiagnostics;
import com.nekolaska.editor.EditorDiagnostics.MissingMember;
import com.nekolaska.editor.EditorDiagnostics.Problem;
import java.util.List;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer;

/** UI-owned diagnostics for one document revision. Never retain the Lua report or source. */
final class LuaDiagnostics {
    private static final Pattern NAME = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]*");
    private final ArrayList<DiagnosticRegion> modules = new ArrayList<>();
    private final ArrayList<DiagnosticRegion> locals = new ArrayList<>();
    private DiagnosticRegion syntax;
    private final java.util.IdentityHashMap<DiagnosticRegion, String> descriptions = new java.util.IdentityHashMap<>();

    void addModern(DiagnosticRegion issue) {
        locals.add(issue);
        descriptions.put(issue, issue.detail.getDetailedMessage().toString());
    }

    void addLocal(DiagnosticRegion region) {
        locals.add(region);
    }

    void setSyntax(DiagnosticRegion region) {
        syntax = region;
    }

    void reset() {
        syntax = null;
        locals.clear();
        descriptions.clear();
        clearModules();
    }

    void clearModules() {
        modules.clear();
    }

    void setModules(String source, List<MissingMember> items, String lineFormat, String messageFormat) {
        clearModules();
        if (source.length() > LuaHighlight.MAX_UNITS) return;
        int count = Math.min(items.size(), EditorDiagnostics.MAX_MODULE_ISSUES);
        for (int i = 0; i < count; i++) {
            var item = items.get(i);
            int start = item.getOffset(), line = item.getLine();
            String symbol = item.getSymbol();
            if (symbol.length() > EditorDiagnostics.MAX_SYMBOL || item.getRelative().isEmpty()
                    || item.getRelative().length() > 4096) continue;
            if (line < 1 || line > source.length() || start < 1 || !NAME.matcher(symbol).matches()
                    || !source.startsWith(symbol, start)) continue;
            int end = start + symbol.length();
            if (word(source.charAt(start - 1)) || end < source.length() && word(source.charAt(end))) continue;
            String title = String.format(Locale.ROOT, lineFormat, line, "LuaJ++");
            String message = String.format(Locale.ROOT, messageFormat, item.getRelative(), symbol);
            var detail = new DiagnosticDetail(title, message, null, null);
            // Syntax ids are positive line numbers. Module ids are negative offsets.
            modules.add(new DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR, -start, detail));
        }
    }

    private static boolean word(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    // Export positions and titles only. Do not pass live Quickfix callbacks to Lua.
    List<Problem> problems(java.util.function.IntFunction<String> location) {
        var items = new ArrayList<>(locals);
        if (syntax != null) items.add(syntax);
        items.addAll(modules);
        items.sort(java.util.Comparator.comparingInt(r -> r.startIndex));
        var result = new ArrayList<Problem>(items.size());
        for (var item : items) {
            if (item.detail == null) continue;
            String message = descriptions.get(item);
            result.add(new Problem(item.startIndex, location.apply(item.startIndex) + "    " +
                    (message != null ? message : item.detail.getBriefMessage())));
        }
        return java.util.Collections.unmodifiableList(result);
    }

    DiagnosticsContainer snapshot() {
        if (modules.isEmpty() && locals.isEmpty() && syntax == null) return null;
        // An edit discards both sources. Never shift old diagnostics into the new text.
        var all = new DiagnosticsContainer(false);
        if (syntax != null) all.addDiagnostic(syntax);
        if (!locals.isEmpty()) all.addDiagnostics(locals);
        if (!modules.isEmpty()) all.addDiagnostics(modules);
        return all;
    }

    static DiagnosticRegion region(String source, LuaSyntax.Result result, String lineFormat) {
        int line = result.getLine();
        if (result.getStatus() != LuaSyntax.Status.ERROR || line < 1) return null;
        int start = 0;
        for (int row = 1; row < line; row++) {
            start = lineEnd(source, start);
            if (start == source.length()) return null;
            if (source.charAt(start++) == '\r' && start < source.length() && source.charAt(start) == '\n') start++;
        }
        // LuaJ++ supplies no column. Don't infer a token from the message.
        int end = lineEnd(source, start);
        while (start < end && Character.isWhitespace(source.charAt(start))) start++;
        while (end > start && Character.isWhitespace(source.charAt(end - 1))) end--;
        if (start == end) {
            // A missing terminator often reports EOF on a final empty line.
            // Keep its real line number and offer the last visible character as a handle.
            for (int i = end; i < source.length(); i++) {
                if (!Character.isWhitespace(source.charAt(i))) return null;
            }
            while (end > 0 && Character.isWhitespace(source.charAt(end - 1))) end--;
            if (end == 0) return null;
            start = source.offsetByCodePoints(end, -1);
        }
        String title = String.format(Locale.ROOT, lineFormat, line, "LuaJ++");
        var detail = new DiagnosticDetail(title, result.getMessage(), null, null);
        return new DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR, line, detail);
    }

    private static int lineEnd(String text, int from) {
        int end = from;
        while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') end++;
        return end;
    }
}
