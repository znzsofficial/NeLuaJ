package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;
import com.nekolaska.editor.LuaSyntax;

import com.nekolaska.editor.EditorDiagnostics;
import com.nekolaska.editor.EditorDiagnostics.MissingMember;
import com.nekolaska.editor.EditorDiagnostics.Problem;
import com.nekolaska.editor.EditorDiagnostics.Fix;
import java.util.List;

import java.util.ArrayList;
import java.util.Locale;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer;

/** UI-owned diagnostics bound to the current buffer until reset. No copy of the source. */
final class LuaDiagnostics {
    private static final Pattern NAME = Pattern.compile("[a-zA-Z_][a-zA-Z_0-9]*");
    private final ArrayList<DiagnosticRegion> modules = new ArrayList<>();
    private final ArrayList<DiagnosticRegion> locals = new ArrayList<>();
    private final java.util.IdentityHashMap<DiagnosticRegion, Fix> fixes = new java.util.IdentityHashMap<>();
    private DiagnosticRegion syntax;
    private Object document;
    private long version;
    private WorkbenchCheck result;

    // The editor may notify listeners before rerun() clears the previous report.
    // A replacement Content may reuse the previous document's version.
    void complete(Object document, long version, WorkbenchCheck result) {
        this.document = document;
        this.version = version;
        this.result = result;
    }

    WorkbenchCheck completed(Object document, long version) {
        return this.document == document && this.version == version ? result : null;
    }

    void addLocal(DiagnosticRegion region) {
        locals.add(region);
    }

    void addLocal(DiagnosticRegion region, Fix fix) {
        addLocal(region);
        if (fix != null) fixes.put(region, fix);
    }

    boolean owns(Fix fix, Object doc, long revision) {
        var checked = completed(doc, revision);
        return checked != null && checked.available && fix != null && fixes.containsValue(fix);
    }

    void setSyntax(DiagnosticRegion region) {
        syntax = region;
    }

    void reset() {
        syntax = null;
        locals.clear();
        fixes.clear();
        document = null;
        result = null;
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
            String title = String.format(Locale.ROOT, lineFormat, line, LuaSyntax.ENGINE);
            String message = String.format(Locale.ROOT, messageFormat, item.getRelative(), symbol);
            var detail = new DiagnosticDetail(title, message, null, null);
            // Syntax ids are positive line numbers. Module ids are negative offsets.
            modules.add(new DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR, -start, detail));
        }
    }

    private static boolean word(char c) {
        return c == '_' || Character.isLetterOrDigit(c);
    }

    private boolean fallbackError() {
        return result != null && result.error != null && syntax == null && locals.isEmpty();
    }

    int problemCount() {
        if (result == null || !result.available) return -1;
        int count = fallbackError() || syntax != null && syntax.detail != null ? 1 : 0;
        for (var item : locals) if (item.detail != null) count++;
        return count + modules.size();
    }

    // Export text only. Do not pass live Quickfix callbacks to Lua.
    List<Problem> problems(java.util.function.IntFunction<String> location) {
        var items = new ArrayList<>(locals);
        if (syntax != null) items.add(syntax);
        items.addAll(modules);
        items.sort(java.util.Comparator.comparingInt(r -> r.startIndex));
        var result = new ArrayList<Problem>(items.size());
        // Empty JSON and some EOF errors have no character to underline.
        if (fallbackError()) {
            result.add(new Problem(0, this.result.error, true));
        }
        for (var item : items) {
            if (item.detail == null) continue;
            var message = item.detail.getDetailedMessage();
            result.add(new Problem(item.startIndex, location.apply(item.startIndex) + "    " +
                    (message != null && message.length() > 0 ? message : item.detail.getBriefMessage()),
                    item.severity == DiagnosticRegion.SEVERITY_ERROR, fixes.get(item)));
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
        int end = lineEnd(source, start);
        // Preserve the application front end's UTF-16 location. Legacy syntax
        // errors only have a line number, never infer a column from the message.
        int offset = result.getOffset();
        if (offset >= start && offset < end && !Character.isLowSurrogate(source.charAt(offset))) {
            start = offset;
            end = source.offsetByCodePoints(start, 1);
        }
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
        String title = String.format(Locale.ROOT, lineFormat, line, LuaSyntax.ENGINE);
        var detail = new DiagnosticDetail(title, result.getMessage(), null, null);
        return new DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR, line, detail);
    }

    private static int lineEnd(String text, int from) {
        int end = from;
        while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') end++;
        return end;
    }
}
