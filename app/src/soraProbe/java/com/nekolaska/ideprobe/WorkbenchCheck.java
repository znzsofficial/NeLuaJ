package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaSyntax;
import com.nekolaska.editor.ModernHighlight;
import com.nekolaska.language.NeLuaSource;
import com.nekolaska.language.SemanticChecks;
import com.nekolaska.editor.LuaSemanticWarnings;
import java.util.ArrayList;
import java.util.List;

import java.util.Locale;
import java.util.function.BooleanSupplier;

import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;

/** The menu and tooltip share one result. An unavailable check must never report success. */
final class WorkbenchCheck {
    private static final WorkbenchCheck UNAVAILABLE = new WorkbenchCheck(false, null, null);
    private static final WorkbenchCheck CLEAN = new WorkbenchCheck(true, null, null);
    final boolean available;
    final String error;
    final List<SemanticChecks.Finding> findings;
    final DiagnosticRegion region;
    final List<DiagnosticRegion> modern;

    private WorkbenchCheck(String error, List<DiagnosticRegion> issues) {
        this.available = true;
        this.error = error;
        this.region = issues.get(0);
        this.modern = issues;
        this.findings = java.util.Collections.emptyList();
    }

    private WorkbenchCheck(boolean available, String error, DiagnosticRegion region) {
        this(available, error, region, java.util.Collections.emptyList());
    }

    private WorkbenchCheck(boolean available, String error, DiagnosticRegion region,
                           List<SemanticChecks.Finding> findings) {
        this.findings = findings;
        this.available = available;
        this.error = error;
        this.region = region;
        this.modern = java.util.Collections.emptyList();
    }

    static boolean supports(String ext) {
        return ext.equals("lua") || ext.equals("json");
    }

    static WorkbenchCheck run(String ext, String text, String lineFormat, BooleanSupplier cancelled) {
        return run(ext, text, lineFormat, cancelled, null);
    }

    static WorkbenchCheck run(String ext, String text, String lineFormat, BooleanSupplier cancelled,
                              ModernHighlight snapshot) {
        if (cancelled.getAsBoolean()) return UNAVAILABLE;
        if (ext.equals("lua")) {
            if (NeLuaSource.enabled(text)) {
                if (text.length() > LuaSyntax.MAX_BYTES) return UNAVAILABLE;
                var result = snapshot == null ? NeLuaSource.analyze(text) : snapshot.getAnalysis();
                if (cancelled.getAsBoolean()) return UNAVAILABLE;
                if (result.getIssues().isEmpty())
                    return new WorkbenchCheck(true, null, null, SemanticChecks.modern(text, result));
                List<DiagnosticRegion> regions = new ArrayList<>();
                String first = null;
                for (var issue : result.getIssues()) {
                    int line = NeLuaSource.line(text, issue.getOffset());
                    int start = issue.getOffset();
                    if (start == text.length()) start = text.offsetByCodePoints(start, -1);
                    int end = text.offsetByCodePoints(start, 1);
                    String title = String.format(Locale.ROOT, lineFormat, line, "NeLua");
                    var detail = new DiagnosticDetail(title, issue.getMessage(), null, null);
                    regions.add(new DiagnosticRegion(start, end, DiagnosticRegion.SEVERITY_ERROR,
                            regions.size() + 1, detail));
                    if (first == null) first = line + ": " + issue.getMessage();
                }
                return new WorkbenchCheck(first, regions);
            }
            var result = LuaSyntax.check(text);
            if (result.getStatus() == LuaSyntax.Status.UNAVAILABLE) return UNAVAILABLE;
            if (result.getStatus() == LuaSyntax.Status.OK)
                return cancelled.getAsBoolean() ? UNAVAILABLE :
                        new WorkbenchCheck(true, null, null, LuaSemanticWarnings.inspect(text));
            String prefix = result.getLine() > 0 ? result.getLine() + ": " : "";
            return new WorkbenchCheck(true, prefix + result.getMessage(), LuaDiagnostics.region(text, result, lineFormat));
        }
        if (!ext.equals("json")) return UNAVAILABLE;
        var result = JsonSyntax.check(text, cancelled);
        if (result == null) return UNAVAILABLE;
        if (result.line == 0) return CLEAN;
        DiagnosticRegion region = null;
        if (result.end > result.start) {
            String title = String.format(Locale.ROOT, lineFormat, result.line, "JSON");
            var detail = new DiagnosticDetail(title, result.message, null, null);
            region = new DiagnosticRegion(result.start, result.end, DiagnosticRegion.SEVERITY_ERROR, result.line, detail);
        }
        return new WorkbenchCheck(true, result.line + ": " + result.message, region);
    }
}
