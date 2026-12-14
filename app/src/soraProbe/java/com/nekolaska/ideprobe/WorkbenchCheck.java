package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaSyntax;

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
    final DiagnosticRegion region;

    private WorkbenchCheck(boolean available, String error, DiagnosticRegion region) {
        this.available = available;
        this.error = error;
        this.region = region;
    }

    static boolean supports(String ext) {
        return ext.equals("lua") || ext.equals("json");
    }

    static WorkbenchCheck run(String ext, String text, String lineFormat, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return UNAVAILABLE;
        if (ext.equals("lua")) {
            var result = LuaSyntax.check(text);
            if (result.getStatus() == LuaSyntax.Status.UNAVAILABLE) return UNAVAILABLE;
            if (result.getStatus() == LuaSyntax.Status.OK) return CLEAN;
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
