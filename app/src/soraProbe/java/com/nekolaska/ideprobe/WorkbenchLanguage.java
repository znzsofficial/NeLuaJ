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

    WorkbenchLanguage(SoraPane pane, String lineFormat) {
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
        private final SoraPane pane;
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
        private WorkbenchCheck result;
        private Runnable onCheck;
        // Cache only the current scoped snapshot. Moving the caret never re-lexes the file.
        private Runnable refreshReferences;

        Analysis(SoraPane pane, String lineFormat) {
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
            result = null;
            diagnostics.reset();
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
            Content doc = pane.getText();
            long id = generation, version = doc.getDocumentVersion();
            String ext = extension;
            String source = doc.toString();
            int tabWidth = pane.getTabWidth();
            var snapshot = ext.equals("lua") && source.length() <= LuaSyntax.MAX_BYTES
                    && com.nekolaska.language.NeLuaSource.enabled(source) ? new ModernHighlight(source) : null;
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
                            ? com.nekolaska.editor.LuaOutline.blocks(source)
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
                } catch (RuntimeException failure) {
                    Log.w("Sora-Highlight", "Highlight unavailable: " + failure.getClass().getSimpleName());
                    if (generation == id) ui.post(() -> {
                        if (current(id, doc, version)) getReceiver().setStyles(this, null);
                    });
                }
            });
            if (!WorkbenchCheck.supports(ext) || source.length() > LuaSyntax.MAX_BYTES) return;
            ui.postDelayed(() -> worker.execute(() -> {
                WorkbenchCheck checked = WorkbenchCheck.run(ext, source, lineFormat, () -> generation != id, snapshot);
                DiagnosticRegion region = checked.region;
                boolean modern = com.nekolaska.language.NeLuaSource.enabled(source);
                List<LuaDiagnosticEngine.Issue> errors = generation == id && ext.equals("lua")
                        && !modern && checked.available && checked.error != null
                        ? LuaDiagnosticEngine.analyze(source, () -> generation != id) : java.util.Collections.emptyList();
                List<LuaSemanticWarnings.Issue> warnings = generation == id && ext.equals("lua")
                        && !modern && checked.available && checked.error == null
                        ? LuaSemanticWarnings.scan(source) : java.util.Collections.emptyList();
                if (generation == id) ui.post(() -> {
                    if (!current(id, doc, version)) return;
                    result = checked;
                    if (region != null || !errors.isEmpty() || !warnings.isEmpty() || !checked.findings.isEmpty()) {
                        // Keep compiler output for the menu and as a fallback for unrecognized errors.
                        if (!checked.modern.isEmpty()) {
                            for (var issue : checked.modern) diagnostics.addModern(issue);
                        } else if (errors.isEmpty()) diagnostics.setSyntax(region);
                        else for (var issue : errors) addSyntaxError(issue, id, doc, version);
                        for (var finding : checked.findings) {
                            String replacement = finding.getReplacement();
                            var fixes = replacement == null ? null : quickfix("→ " + replacement, id, doc, version,
                                    finding.getStart(), finding.getText(), replacement);
                            var detail = new DiagnosticDetail(modern ? "NeLua" : "Lua", finding.getMessage(), fixes, null);
                            diagnostics.addModern(new DiagnosticRegion(finding.getStart(), finding.getEnd(),
                                    DiagnosticRegion.SEVERITY_WARNING, 3L * LuaSyntax.MAX_BYTES + 1 + finding.getStart(), detail));
                        }
                        for (var issue : warnings) addWarning(issue, id, doc, version);
                        getReceiver().setDiagnostics(this, diagnostics.snapshot());
                    }
                    Runnable reply = onCheck;
                    onCheck = null;
                    if (reply != null) reply.run();
                });
            }), 300);
        }

        private void addSyntaxError(LuaDiagnosticEngine.Issue issue, long id, Content doc, long version) {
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
            var fixes = quickfix(context.getString(R.string.editor_insert_token, issue.getExpected()),
                    id, doc, version, issue.getEditStart(), "", issue.getReplacement());
            var detail = new DiagnosticDetail(context.getString(title, issue.getExpected()),
                    context.getString(message, issue.getLine(), issue.getOpener(), issue.getExpected()), fixes, null);
            diagnostics.addLocal(new DiagnosticRegion(issue.getStart(), issue.getEnd(), DiagnosticRegion.SEVERITY_ERROR,
                    2L * LuaSyntax.MAX_BYTES + 1 + issue.getStart(), detail));
        }

        private List<Quickfix> quickfix(String label, long id, Content doc, long version, int start,
                                       String expected, String replacement) {
            if (replacement == null) return null;
            int end = start + expected.length();
            return java.util.Collections.singletonList(new Quickfix(label, version, () -> {
                if (!current(id, doc, version) || !pane.isEditable() || formatting
                        || start < 0 || end > doc.length() || !expected.contentEquals(doc.subSequence(start, end))) return;
                if (pane.replaceOffsets(start, end, replacement)) {
                    int caret = start + replacement.length();
                    pane.selectOffsets(caret, caret);
                    pane.notifyIMEExternalCursorChange();
                }
            }));
        }

        private void addWarning(LuaSemanticWarnings.Issue issue, long id, Content doc, long version) {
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
            var fixes = action == 0 ? null : quickfix(context.getString(action), id, doc, version,
                    issue.getEditStart(), issue.getExpected(), issue.getReplacement());
            var detail = new DiagnosticDetail(title, message, fixes, null);
            diagnostics.addLocal(new DiagnosticRegion(from, end, DiagnosticRegion.SEVERITY_WARNING,
                    LuaSyntax.MAX_BYTES + 1 + from, detail));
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
        }

        private boolean canCheck() {
            return WorkbenchCheck.supports(extension) && getReceiver() != null && pane.getText().length() <= LuaSyntax.MAX_BYTES
                    && pane.getLineCount() <= MAX_LINES;
        }

        void check(Runnable reply) {
            if (!canCheck() || result != null) reply.run();
            else onCheck = reply;
        }

        List<EditorDiagnostics.Problem> problems() {
            var index = pane.getText().getIndexer();
            return diagnostics.problems(offset -> {
                var point = index.getCharPosition(offset);
                return "L" + (point.line + 1) + ":" + (point.column + 1);
            });
        }

        boolean checked() {
            return result != null && result.available;
        }

        String error() {
            return checked() ? result.error : null;
        }

        void format(Runnable rejected) {
            if (formatting) return;
            if (!lua || !canCheck() || pane.hasComposingText()) {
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
