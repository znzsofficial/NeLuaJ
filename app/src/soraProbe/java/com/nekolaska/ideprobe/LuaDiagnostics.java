package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;
import com.nekolaska.editor.LuaSyntax;

import org.luaj.LuaTable;
import org.luaj.LuaValue;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer;

/** UI-owned diagnostics for one document revision. Never retain the Lua report or source. */
final class LuaDiagnostics {
    // LuaMembers.diagnose bounds its report to 64 issues and 128-character names.
    private static final int MAX_ISSUES = 64;
    private static final Pattern NAME = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]{0,127}");
    private final ArrayList<DiagnosticRegion> modules = new ArrayList<>();
    private DiagnosticRegion syntax;

    void setSyntax(DiagnosticRegion region) {
        syntax = region;
    }

    void reset() {
        syntax = null;
        clearModules();
    }

    void clearModules() {
        modules.clear();
    }

    void setModules(String source, LuaTable items, String lineFormat, String messageFormat) {
        clearModules();
        if (items == null || source.length() > LuaHighlight.MAX_UNITS) return;
        // A partial report may still have proven issues. Do not infer any others.
        int count = Math.min(items.rawlen(), MAX_ISSUES);
        for (int i = 1; i <= count; i++) {
            LuaValue item = items.rawget(i);
            if (!item.istable()) continue;
            LuaValue position = item.rawget("offset"), row = item.rawget("line");
            LuaValue name = item.rawget("symbol"), path = item.rawget("relative");
            if (!position.isint() || !row.isint() || name.type() != LuaValue.TSTRING
                    || path.type() != LuaValue.TSTRING || path.rawlen() == 0 || path.rawlen() > 4096) continue;
            int start = position.toint(), line = row.toint();
            String symbol = name.tojstring();
            if (line < 1 || line > source.length() || start < 1 || !NAME.matcher(symbol).matches()
                    || !source.startsWith(symbol, start)) continue;
            int end = start + symbol.length();
            if (word(source.charAt(start - 1)) || end < source.length() && word(source.charAt(end))) continue;
            String title = String.format(Locale.ROOT, lineFormat, line, "LuaJ++");
            String message = String.format(Locale.ROOT, messageFormat, path.tojstring(), symbol);
            var detail = new DiagnosticDetail(title, message, null, null);
            // Syntax ids are positive line numbers. Module ids are negative offsets.
            modules.add(new DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR, -start, detail));
        }
    }

    private static boolean word(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    DiagnosticsContainer snapshot() {
        if (modules.isEmpty() && syntax == null) return null;
        // An edit discards both sources. Never shift old diagnostics into the new text.
        var all = new DiagnosticsContainer(false);
        if (syntax != null) all.addDiagnostic(syntax);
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
