package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaSyntax;
import com.nekolaska.editor.EditorDiagnostics.Fix;
import com.nekolaska.editor.LayoutAssistance;
import com.nekolaska.config.JsonSyntax;
import com.nekolaska.config.ProjectConfig;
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
    static final WorkbenchCheck UNAVAILABLE = new WorkbenchCheck(false, null, null);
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

    /** The list and tooltip must share this very object, including the wider edit span. */
    static Fix suggestion(SemanticChecks.Finding finding, String unused, String removeInitializer) {
        String replacement = finding.getReplacement();
        if (replacement == null) return null;
        String label = switch (finding.getKind()) {
            case UNUSED -> unused;
            case REDUNDANT_NIL -> removeInitializer;
            default -> "→ " + replacement;
        };
        return new Fix(finding.getEditStart(), finding.getExpected(), replacement, label);
    }

    enum Advice {
        ERRORS_ONLY, HIDE_UNUSED, ALL;

        static Advice fromSetting(int level) {
            return level == 0 ? ERRORS_ONLY : level == 1 ? HIDE_UNUSED : ALL;
        }

        List<SemanticChecks.Finding> filter(List<SemanticChecks.Finding> findings) {
            if (this == ALL) return findings;
            List<SemanticChecks.Finding> visible = new ArrayList<>();
            for (var finding : findings)
                if (this == HIDE_UNUSED && finding.getKind() != SemanticChecks.Kind.UNUSED) visible.add(finding);
            return visible;
        }
    }

    static WorkbenchCheck run(String ext, String text, String lineFormat, BooleanSupplier cancelled) {
        return run(ext, text, lineFormat, cancelled, null, Advice.ALL, "");
    }

    static WorkbenchCheck run(String ext, String text, String lineFormat, BooleanSupplier cancelled,
                              ModernHighlight snapshot, Advice advice, String path) {
        return run(ext, text, lineFormat, cancelled, snapshot, advice, path, null);
    }

    static WorkbenchCheck run(String ext, String text, String lineFormat, BooleanSupplier cancelled,
                              ModernHighlight snapshot, Advice advice, String path,
                              com.nekolaska.editor.EditorChecks.Project project) {
        if (cancelled.getAsBoolean()) return UNAVAILABLE;
        if (ext.equals("lua")) {
            if (com.nekolaska.editor.EditorDialect.usesNeLua(text)) {
                if (text.length() > LuaSyntax.MAX_BYTES) return UNAVAILABLE;
                var result = snapshot == null ? NeLuaSource.analyze(text) : snapshot.getAnalysis();
                if (cancelled.getAsBoolean()) return UNAVAILABLE;
                if (result.getIssues().isEmpty()) {
                    if (advice == Advice.ERRORS_ONLY) return CLEAN;
                    var warnings = new ArrayList<>(LayoutAssistance.inspect(path, result.getParsed()));
                    for (var warning : advice.filter(com.nekolaska.editor.EditorChecks.inspect(text, result, project, path))) {
                        if (warnings.size() >= 32) break;
                        warnings.add(warning);
                    }
                    return new WorkbenchCheck(true, null, null, warnings);
                }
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
                return cancelled.getAsBoolean() ? UNAVAILABLE : advice == Advice.ERRORS_ONLY ? CLEAN :
                        new WorkbenchCheck(true, null, null, LuaSemanticWarnings.inspect(text));
            String prefix = result.getLine() > 0 ? result.getLine() + ": " : "";
            return new WorkbenchCheck(true, prefix + result.getMessage(), LuaDiagnostics.region(text, result, lineFormat));
        }
        if (!ext.equals("json")) return UNAVAILABLE;
        JsonSyntax.Result result;
        if ("nelua.json".equals(path) || path != null && path.endsWith("/nelua.json")) {
            result = ProjectConfig.diagnose(text);
            if (cancelled.getAsBoolean()) return UNAVAILABLE;
            if (result == null) return CLEAN;
        } else {
            result = JsonSyntax.check(text, cancelled, LuaSyntax.MAX_BYTES, false);
        }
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
