package com.nekolaska.ideprobe;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.nekolaska.editor.LuaFormat;
import com.nekolaska.editor.LuaDiagnosticEngine;
import com.nekolaska.editor.LuaHighlight;
import com.nekolaska.editor.ModernHighlight;
import com.nekolaska.editor.LuaSyntax;
import com.nekolaska.editor.LuaSemanticWarnings;
import github.znzsofficial.neluaj.R;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticDetail;
import io.github.rosemoe.sora.lang.diagnostic.Quickfix;

import com.nekolaska.editor.EditorDiagnostics;
import com.nekolaska.editor.EditorDiagnostics.Fix;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.rosemoe.sora.lang.EmptyLanguage;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.lang.styling.inlayHint.SparseUpdateRange;
import io.github.rosemoe.sora.lang.util.BaseAnalyzeManager;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.text.ContentReference;
import io.github.rosemoe.sora.widget.SymbolPairMatch;
import io.github.rosemoe.sora.widget.component.EditorDiagnosticTooltipWindow;

/** One manager per pane. Only immutable snapshots leave the UI thread. */
final class WorkbenchLanguage extends EmptyLanguage {
    private final SymbolPairMatch pairs = new SymbolPairMatch();
    private final Analysis analysis;

    WorkbenchLanguage(SourcePane pane, String lineFormat) {
        analysis = new Analysis(pane, lineFormat);
    }

    @Override public boolean useTab() { return analysis.pane.indentWithTabs(); }
    @Override public Analysis getAnalyzeManager() { return analysis; }
    @Override public SymbolPairMatch getSymbolPairs() { return pairs; }

    @Override public int getIndentAdvance(ContentReference content, int line, int column) {
        // Sora calls this only when inserting a newline. LatinIME can still mark
        // the preceding word as composing here. Never replace or finish that word.
        if (column <= 0 || analysis.extension.isEmpty() || content.getColumnCount(line) > WorkbenchIndent.MAX_UNITS
                || WorkbenchIndent.startsInText(analysis.pane.getStyles(), line)) return 0;
        String row = content.getLine(line);
        if (column > row.length()) return 0;
        return WorkbenchIndent.increase(analysis.extension, row.substring(0, column), row.substring(column))
                ? analysis.pane.getTabWidth() : 0;
    }

    static final class Analysis extends BaseAnalyzeManager {
        private static final int MAX_LINES = 20000;
        private final SourcePane pane;
        private final String lineFormat;
        private final LuaDiagnostics diagnostics = new LuaDiagnostics();
        private final Handler ui = new Handler(Looper.getMainLooper());
        // One highlight, one syntax check and at most one explicit format per revision.
        private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 10, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(3), task -> new Thread(task, "Sora-Lua"));
        private volatile long generation;
        private String path = "";
        private String extension = "";
        private boolean lua, formatting;
        private Runnable onCheck;
        // Cache only the current scoped snapshot. Moving the caret never re-lexes the file.
        private Runnable refreshReferences;

        Analysis(SourcePane pane, String lineFormat) {
            this.pane = pane;
            this.lineFormat = lineFormat;
            worker.allowCoreThreadTimeOut(true);
        }

        void bind(String nextPath) {
            if (path.equals(nextPath)) return;
            path = nextPath;
            extension = FileHighlight.extension(path);
            lua = extension.equals("lua");
            if (getReceiver() != null) getReceiver().setStyles(this, null);
            rerun();
        }

        @Override public void insert(CharPosition start, CharPosition end, CharSequence inserted) { rerun(); }
        @Override public void delete(CharPosition start, CharPosition end, CharSequence deleted) { rerun(); }

        private void cancel() {
            generation++;
            refreshReferences = null;
            ui.removeCallbacksAndMessages(null);
            worker.getQueue().clear();
            formatting = false;
            diagnostics.reset();
            pane.publishProblemCount(-1);
            pane.folds.clear();
            onCheck = null;
        }

        @Override public void rerun() {
            cancel();
            if (getReceiver() == null || getContentRef() == null) return;
            pane.getComponent(EditorDiagnosticTooltipWindow.class).dismiss();
            getReceiver().setDiagnostics(this, null);
            getReceiver().updateBracketProvider(this, WorkbenchStructure.EMPTY);
            Content doc = getContentRef().getReference();
            if (extension.isEmpty() || doc.length() > LuaHighlight.MAX_UNITS
                    || doc.getLineCount() > MAX_LINES) {
                getReceiver().setStyles(this, null);
                return;
            }
            // Sora adjusts existing spans while typing. Coalesce delete/insert pairs.
            ui.postDelayed(this::analyze, 100);
        }

        private boolean current(long id, Content doc, long version) {
            return id == generation && getReceiver() != null && !pane.isReleased()
                    && pane.getText() == doc && doc.getDocumentVersion() == version;
        }

        private void analyze() {
            if (worker.isShutdown() || getReceiver() == null || pane.isReleased()) return;
            Content doc = pane.getText();
            long id = generation, version = doc.getDocumentVersion();
            String ext = extension;
            String source = doc.toString();
            int tabWidth = pane.getTabWidth();
            var snapshot = ext.equals("lua") && source.length() <= LuaSyntax.MAX_BYTES
                    && com.nekolaska.editor.EditorDialect.usesNeLua(source) ? new ModernHighlight(pane.sourceSnapshot(path, source)) : null;
            worker.execute(() -> {
                try {
                    var tokens = snapshot != null ? snapshot.scan(() -> generation != id)
                            : FileHighlight.scan(ext, source, () -> generation != id);
                    boolean scoped = ext.equals("lua") && tokens.stream().anyMatch(t -> t.getBinding() >= 0);
                    var refs = scoped ? new LuaStyles.References() : null;
                    Styles ready = LuaStyles.render(source, tokens, refs, () -> generation != id);
                    if (generation != id) return;
                    WorkbenchStructure structure = WorkbenchStructure.scan(source, tokens, tabWidth, () -> generation != id);
                    structure.applyTo(ready);
                    var blocks = ext.equals("lua") && generation == id
                            ? (snapshot != null ? snapshot.getBlocks() : com.nekolaska.editor.LuaOutline.blocks(source))
                            : java.util.Collections.<com.nekolaska.editor.LuaOutline.Block>emptyList();
                    if (generation == id) ui.post(() -> {
                        if (!current(id, doc, version)) return;
                        getReceiver().updateBracketProvider(this, structure);
                        if (refs != null && ready != null) {
                            refs.select(selectedBinding(tokens), ignored -> {});
                            refreshReferences = () -> {
                                if (!current(id, doc, version) || pane.getStyles() != ready) return;
                                var dirty = new SparseUpdateRange();
                                if (refs.select(selectedBinding(tokens), dirty::addLine))
                                    getReceiver().updateStyles(this, ready, dirty);
                            };
                        }
                        pane.folds.update(ready, blocks);
                        getReceiver().setStyles(this, ready);
                    });
                } catch (RuntimeException | StackOverflowError failure) {
                    Log.w("Sora-Highlight", "Highlight unavailable: " + failure.getClass().getSimpleName());
                    if (generation == id) ui.post(() -> {
                        if (current(id, doc, version)) getReceiver().setStyles(this, null);
                    });
                }
            });
            if (!WorkbenchCheck.supports(ext) || source.length() > LuaSyntax.MAX_BYTES) return;
            var advice = pane.advice();
            var project = pane.checkProject();
            String sourcePath = path;
            ui.postDelayed(() -> worker.execute(() -> {
                WorkbenchCheck checked;
                List<LuaDiagnosticEngine.Issue> errors;
                List<LuaSemanticWarnings.Issue> warnings;
                boolean modern = snapshot != null;
                try {
                    checked = WorkbenchCheck.run(ext, source, lineFormat, () -> generation != id, snapshot, advice, sourcePath, project);
                    if (generation != id) return;
                    boolean legacy = ext.equals("lua") && !modern && checked.available;
                    errors = legacy && checked.error != null
                            ? LuaDiagnosticEngine.analyze(source, () -> generation != id) : java.util.Collections.emptyList();
                    warnings = legacy && advice != WorkbenchCheck.Advice.ERRORS_ONLY && checked.error == null
                            ? LuaSemanticWarnings.scan(source) : java.util.Collections.emptyList();
                } catch (RuntimeException | StackOverflowError failure) {
                    if (generation != id) return;
                    Log.w("Sora-Check", "Check unavailable: " + failure.getClass().getSimpleName());
                    ui.post(() -> finishCheck(id, doc, version, WorkbenchCheck.UNAVAILABLE));
                    return;
                }
                if (generation == id) ui.post(() -> {
                    if (!current(id, doc, version)) return;
                    DiagnosticRegion region = checked.region;
                    if (region != null || !errors.isEmpty() || !warnings.isEmpty() || !checked.findings.isEmpty()) {
                        // Keep compiler output for the menu and as a fallback for unrecognized errors.
                        if (!checked.modern.isEmpty()) {
                            for (var issue : checked.modern) diagnostics.addLocal(issue);
                        } else if (errors.isEmpty()) diagnostics.setSyntax(region);
                        else for (var issue : errors) addSyntaxError(issue, version);
                        var context = pane.getContext();
                        String unused = context.getString(R.string.editor_unused_fix);
                        String removeInitializer = context.getString(R.string.editor_nil_fix);
                        for (var finding : checked.findings) {
                            var fix = WorkbenchCheck.suggestion(finding, unused, removeInitializer);
                            var fixes = quickfix(fix, version);
                            var detail = new DiagnosticDetail(modern ? "NeLua" : "Lua", finding.getMessage(), fixes, null);
                            diagnostics.addLocal(new DiagnosticRegion(finding.getStart(), finding.getEnd(),
                                    DiagnosticRegion.SEVERITY_WARNING, 3L * LuaSyntax.MAX_BYTES + 1 + finding.getStart(), detail), fix);
                        }
                        for (var issue : warnings) {
                            if (advice == WorkbenchCheck.Advice.HIDE_UNUSED && issue.getKind() == LuaSemanticWarnings.Kind.UNUSED) continue;
                            addWarning(issue, version);
                        }
                        getReceiver().setDiagnostics(this, diagnostics.snapshot());
                    }
                    finishCheck(id, doc, version, checked);
                });
            }), 300);
        }

        private void finishCheck(long id, Content doc, long version, WorkbenchCheck checked) {
            if (!current(id, doc, version)) return;
            diagnostics.complete(doc, version, checked);
            pane.publishProblemCount(diagnostics.problemCount());
            Runnable reply = onCheck;
            onCheck = null;
            if (reply != null) reply.run();
        }

        private void addSyntaxError(LuaDiagnosticEngine.Issue issue, long version) {
            var context = pane.getContext();
            int title, message;
            switch (issue.getKind()) {
                case MISSING_CLOSE -> {
                    title = R.string.editor_missing_close;
                    message = R.string.editor_missing_close_detail;
                }
                case MISSING_END -> {
                    title = R.string.editor_missing_end;
                    message = R.string.editor_missing_end_detail;
                }
                case MISSING_COMMA -> {
                    title = R.string.editor_missing_comma;
                    message = R.string.editor_missing_comma_detail;
                }
                case MISSING_VALUE -> {
                    title = R.string.editor_missing_value;
                    message = R.string.editor_missing_value_detail;
                }
                case MISSING_NAME -> {
                    title = R.string.editor_missing_name;
                    message = R.string.editor_missing_name_detail;
                }
                case UNEXPECTED_CLOSE -> {
                    title = R.string.editor_unexpected_close;
                    message = R.string.editor_unexpected_close_detail;
                }
                case UNFINISHED_COMMENT -> {
                    title = R.string.editor_unfinished_comment;
                    message = R.string.editor_unfinished_comment_detail;
                }
                case UNFINISHED_STRING -> {
                    title = R.string.editor_unfinished_string;
                    message = R.string.editor_unfinished_string_detail;
                }
                default -> { return; }
            }
            var fix = issue.getReplacement() == null ? null : new Fix(issue.getEditStart(), "", issue.getReplacement(),
                    context.getString(R.string.editor_insert_token, issue.getExpected()));
            var fixes = quickfix(fix, version);
            var detail = new DiagnosticDetail(context.getString(title, issue.getExpected()),
                    context.getString(message, issue.getLine(), issue.getOpener(), issue.getExpected()), fixes, null);
            diagnostics.addLocal(new DiagnosticRegion(issue.getStart(), issue.getEnd(), DiagnosticRegion.SEVERITY_ERROR,
                    2L * LuaSyntax.MAX_BYTES + 1 + issue.getStart(), detail), fix);
        }

        private List<Quickfix> quickfix(Fix fix, long version) {
            return fix == null ? null : java.util.Collections.singletonList(
                    new Quickfix(fix.getLabel(), version, () -> applyFix(fix)));
        }

        boolean applyFix(Fix fix) {
            if (pane.isReleased() || getReceiver() == null || !pane.isEditable() ||
                    pane.hasComposingText() || formatting) return false;
            var doc = pane.getText();
            if (doc.isInBatchEdit() || !diagnostics.owns(fix, doc, doc.getDocumentVersion())) return false;
            int start = fix.getStart(), end = start + fix.getExpected().length();
            if (start < 0 || end > doc.length() || !fix.getExpected().contentEquals(doc.subSequence(start, end)) ||
                    !pane.replaceOffsets(start, end, fix.getReplacement())) return false;
            int caret = start + fix.getReplacement().length();
            pane.selectOffsets(caret, caret);
            pane.notifyIMEExternalCursorChange();
            return true;
        }

        private void addWarning(LuaSemanticWarnings.Issue issue, long version) {
            var context = pane.getContext();
            int from = issue.getStart(), end = issue.getEnd();
            String title, message;
            int action;
            switch (issue.getKind()) {
                case UNUSED -> {
                    title = context.getString(R.string.editor_unused_title, issue.getExpected());
                    message = context.getString(issue.getReplacement() == null
                            ? R.string.editor_unused_conflict : R.string.editor_unused_detail);
                    action = R.string.editor_unused_fix;
                }
                case DUPLICATE_KEY -> {
                    title = context.getString(R.string.editor_duplicate_title);
                    message = context.getString(R.string.editor_duplicate_detail, issue.getFirstLine());
                    action = 0;
                }
                case REDUNDANT_NIL -> {
                    title = context.getString(R.string.editor_nil_title);
                    message = context.getString(R.string.editor_nil_detail);
                    action = R.string.editor_nil_fix;
                }
                default -> { return; }
            }
            var fix = action == 0 || issue.getReplacement() == null ? null :
                    new Fix(issue.getEditStart(), issue.getExpected(), issue.getReplacement(), context.getString(action));
            var fixes = quickfix(fix, version);
            var detail = new DiagnosticDetail(title, message, fixes, null);
            diagnostics.addLocal(new DiagnosticRegion(from, end, DiagnosticRegion.SEVERITY_WARNING,
                    LuaSyntax.MAX_BYTES + 1 + from, detail), fix);
        }

        private int selectedBinding(List<LuaHighlight.Token> tokens) {
            return LuaStyles.bindingAt(tokens, pane.getSelectionStart(), pane.getSelectionEnd());
        }

        void selectionChanged() {
            if (refreshReferences == null) return;
            ui.removeCallbacks(refreshReferences);
            ui.postDelayed(refreshReferences, 55);
        }

        // Explicit menu results arrive on the UI thread after project/version validation.
        // These use the module scanner's limit, independent of the smaller compiler budget.
        void setModuleDiagnostics(String source, List<EditorDiagnostics.MissingMember> items, String titleFormat, String messageFormat) {
            if (!lua || getReceiver() == null || getContentRef() == null || pane.isReleased()
                    || source == null || source.length() > LuaHighlight.MAX_UNITS) return;
            Content doc = pane.getText();
            if (doc != getContentRef().getReference() || doc.getLineCount() > MAX_LINES
                    || doc.length() != source.length() || !source.equals(doc.toString())) return;
            diagnostics.setModules(source, items, titleFormat, messageFormat);
            publishModuleChange();
        }

        void clearModuleDiagnostics() {
            diagnostics.clearModules();
            if (getReceiver() != null && !pane.isReleased()) publishModuleChange();
        }

        private void publishModuleChange() {
            pane.getComponent(EditorDiagnosticTooltipWindow.class).dismiss();
            getReceiver().setDiagnostics(this, diagnostics.snapshot());
            pane.publishProblemCount(checked() ? diagnostics.problemCount() : -1);
        }

        private boolean canCheck() {
            return !worker.isShutdown() && !pane.isReleased() && getReceiver() != null && getContentRef() != null
                    && getContentRef().getReference() == pane.getText()
                    && WorkbenchCheck.supports(extension) && pane.getText().length() <= LuaSyntax.MAX_BYTES
                    && pane.getLineCount() <= MAX_LINES;
        }

        void check(Runnable reply) {
            if (!canCheck() || completed() != null) reply.run();
            else onCheck = reply;
        }

        List<EditorDiagnostics.Problem> problems() {
            var index = pane.getText().getIndexer();
            return diagnostics.problems(offset -> {
                var point = index.getCharPosition(offset);
                return "L" + (point.line + 1) + ":" + (point.column + 1);
            });
        }

        private WorkbenchCheck completed() {
            if (worker.isShutdown() || pane.isReleased() || getReceiver() == null) return null;
            Content doc = pane.getText();
            return diagnostics.completed(doc, doc.getDocumentVersion());
        }

        boolean checked() {
            var result = completed();
            return result != null && result.available;
        }

        String error() {
            var result = completed();
            return result != null && result.available ? result.error : null;
        }

        void format(Runnable rejected) {
            if (formatting) return;
            if (!lua || !canCheck() || !pane.isEditable() || pane.hasComposingText() || pane.getText().isInBatchEdit()) {
                rejected.run();
                return;
            }
            Content doc = pane.getText();
            long id = generation, version = doc.getDocumentVersion();
            int left = pane.getSelectionStart(), right = pane.getSelectionEnd(), caret = pane.caretOffset();
            int spaces = pane.getTabWidth();
            boolean tabs = pane.indentWithTabs();
            String source = doc.toString();
            formatting = true;
            worker.execute(() -> {
                String formatted = LuaFormat.format(source, spaces, left, right, tabs);
                if (id != generation) return;
                int start = formatted == null ? 0 : LuaFormat.mapOffset(source, formatted, left);
                int end = formatted == null ? 0 : LuaFormat.mapOffset(source, formatted, right);
                int prefix = 0, tail = 0;
                if (formatted != null) {
                    int common = Math.min(source.length(), formatted.length());
                    while (prefix < common && source.charAt(prefix) == formatted.charAt(prefix)) prefix++;
                    while (tail < common - prefix && source.charAt(source.length() - tail - 1)
                            == formatted.charAt(formatted.length() - tail - 1)) tail++;
                }
                int from = prefix, suffix = tail;
                ui.post(() -> {
                    if (!current(id, doc, version)) return;
                    formatting = false;
                    // A save or tab handoff may now own the editor. Do not write into its frozen input.
                    if (!pane.isEditable() || doc.isInBatchEdit()) return;
                    if (left != pane.getSelectionStart() || right != pane.getSelectionEnd()
                            || caret != pane.caretOffset() || spaces != pane.getTabWidth() || tabs != pane.indentWithTabs()
                            || pane.hasComposingText() || formatted == null) {
                        rejected.run();
                        return;
                    }
                    if (source.equals(formatted)) return;
                    if (!pane.replaceOffsets(from, doc.length() - suffix,
                            formatted.substring(from, formatted.length() - suffix))) {
                        rejected.run();
                        return;
                    }
                    if (caret == left) pane.selectOffsets(end, start);
                    else pane.selectOffsets(start, end);
                    pane.notifyIMEExternalCursorChange();
                });
            });
        }

        @Override public void destroy() {
            cancel();
            worker.shutdownNow();
            super.destroy();
        }
    }
}
