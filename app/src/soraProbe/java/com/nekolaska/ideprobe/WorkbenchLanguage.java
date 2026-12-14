package com.nekolaska.ideprobe;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.nekolaska.editor.LuaFormat;
import com.nekolaska.editor.LuaHighlight;
import com.nekolaska.editor.LuaSyntax;

import org.luaj.LuaTable;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.rosemoe.sora.lang.EmptyLanguage;
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion;
import io.github.rosemoe.sora.lang.styling.Styles;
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
        private boolean renderingReferences;
        private int highlighted = -1;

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
            renderingReferences = false;
            highlighted = -1;
            ui.removeCallbacksAndMessages(null);
            worker.getQueue().clear();
            formatting = false;
            result = null;
            diagnostics.reset();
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
            int left = pane.getSelectionStart(), right = pane.getSelectionEnd();
            int tabWidth = pane.getTabWidth();
            worker.execute(() -> {
                try {
                    var tokens = FileHighlight.scan(ext, source, () -> generation != id);
                    boolean scoped = ext.equals("lua") && tokens.stream().anyMatch(t -> t.getBinding() >= 0);
                    int active = scoped ? LuaStyles.bindingAt(tokens, left, right) : -1;
                    Styles ready = LuaStyles.render(source, tokens, active, () -> generation != id);
                    WorkbenchStructure structure = WorkbenchStructure.scan(source, tokens, tabWidth, () -> generation != id);
                    structure.applyTo(ready);
                    if (generation == id) ui.post(() -> {
                        if (!current(id, doc, version)) return;
                        getReceiver().updateBracketProvider(this, structure);
                        if (scoped) {
                            refreshReferences = () -> refresh(id, doc, version, source, tokens, structure);
                            if (selectedBinding(tokens) != active) {
                                // Force a fresh render even when the new caret is on whitespace.
                                highlighted = -2;
                                refreshReferences.run();
                                return;
                            }
                            highlighted = active;
                        }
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
                WorkbenchCheck checked = WorkbenchCheck.run(ext, source, lineFormat, () -> generation != id);
                DiagnosticRegion region = checked.region;
                if (generation == id) ui.post(() -> {
                    if (!current(id, doc, version)) return;
                    result = checked;
                    if (region != null) {
                        diagnostics.setSyntax(region);
                        getReceiver().setDiagnostics(this, diagnostics.snapshot());
                    }
                    Runnable reply = onCheck;
                    onCheck = null;
                    if (reply != null) reply.run();
                });
            }), 300);
        }

        private int selectedBinding(List<LuaHighlight.Token> tokens) {
            return LuaStyles.bindingAt(tokens, pane.getSelectionStart(), pane.getSelectionEnd());
        }

        void selectionChanged() {
            if (refreshReferences == null || renderingReferences) return;
            ui.removeCallbacks(refreshReferences);
            ui.postDelayed(refreshReferences, 55);
        }

        private void refresh(long id, Content doc, long version, String source, List<LuaHighlight.Token> tokens,
                             WorkbenchStructure structure) {
            if (renderingReferences || !current(id, doc, version)) return;
            int active = selectedBinding(tokens);
            if (active == highlighted) return;
            renderingReferences = true;
            worker.execute(() -> {
                Styles ready = LuaStyles.render(source, tokens, active, () -> generation != id);
                structure.applyTo(ready);
                if (generation == id) ui.post(() -> {
                    if (!current(id, doc, version)) return;
                    renderingReferences = false;
                    if (selectedBinding(tokens) != active) {
                        selectionChanged();
                        return;
                    }
                    highlighted = active;
                    getReceiver().setStyles(this, ready);
                });
            });
        }

        // Explicit menu results arrive on the UI thread after project/version validation.
        // These use the module scanner's limit, independent of the smaller compiler budget.
        void setModuleDiagnostics(String source, LuaTable items, String titleFormat, String messageFormat) {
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
