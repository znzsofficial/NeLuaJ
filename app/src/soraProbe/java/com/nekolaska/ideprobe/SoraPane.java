package com.nekolaska.ideprobe;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import androidx.drawerlayout.widget.DrawerLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;

import com.androlua.MinimapViewport;
import com.nekolaska.editor.LuaVocabulary;
import com.nekolaska.editor.EditorDiagnostics;
import com.nekolaska.editor.LegacyDiagnostics;
import java.util.List;

import org.luaj.LuaTable;

import github.znzsofficial.neluaj.R;
import io.github.rosemoe.sora.event.ContentChangeEvent;
import io.github.rosemoe.sora.event.SelectionChangeEvent;
import io.github.rosemoe.sora.event.SubscriptionReceipt;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Cursor;
import io.github.rosemoe.sora.text.TextRange;
import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.component.EditorTextActionWindow;
import io.github.rosemoe.sora.widget.component.EditorDiagnosticTooltipWindow;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;

/** Shared by the IDE and standalone workbench. Offsets are UTF-16, ends exclusive. */
public final class SoraPane extends CodeEditor {
    private final SubscriptionReceipt<ContentChangeEvent> changes;
    private final SubscriptionReceipt<SelectionChangeEvent> selections;
    private final LuaVocabulary vocabulary = new LuaVocabulary();
    private int wordEnd = -1;
    private boolean replacing, revealAfterLayout;
    private boolean codeWords;
    private String commentStyle = "";
    private DrawerLayout drawer;
    private CompletionPopup completions;
    private Runnable completionRequest;
    private boolean caretTapped;
    private long tapSequence;
    private final Runnable requestAfterInput = () -> {
        if (completionRequest != null && canShowRows(caretTapped)) completionRequest.run();
    };
    private final DrawerLayout.DrawerListener drawerListener = new DrawerLayout.SimpleDrawerListener() {
        @Override public void onDrawerSlide(View view, float offset) {
            if (offset > 0 && !disposed) {
                hideCompletionRows();
                getComponent(EditorTextActionWindow.class).dismiss();
                getComponent(EditorDiagnosticTooltipWindow.class).dismiss();
            }
        }
    };
    private Runnable listener;
    private Runnable selectionListener;
    private final SoraSelection selection = new SoraSelection();
    private ImageButton commentButton;
    private Runnable commentAction;
    final EditorFolds folds;
    private boolean disposed;
    private WorkbenchLanguage.Analysis analysis;
    private boolean indentWithTabs;

    boolean indentWithTabs() { return indentWithTabs; }

    public void applySoraMotion(boolean fling, boolean overScroll, boolean scalable,
                                int linePercent, int widthDp, int blinkMs) {
        getProps().scrollFling = fling;
        getProps().overScrollEnabled = overScroll;
        setScalable(scalable);
        setCursorWidth(widthDp * getResources().getDisplayMetrics().density);
        setCursorBlinkPeriod(blinkMs);
        float multiplier = linePercent / 100f;
        if (getLineSpacingMultiplier() != multiplier) {
            setLineSpacingMultiplier(multiplier);
            createLayout();
            requestLayout();
            invalidate();
        }
    }

    public void applySoraIndent(int width, boolean tabs, boolean guides, boolean brackets) {
        indentWithTabs = tabs;
        setBlockLineEnabled(guides);
        setHighlightBracketPair(brackets);
        if (getTabWidth() != width) {
            setTabWidth(width);
            if (analysis != null) analysis.rerun();
        }
    }

    @Override protected void createLayout(boolean clearCache) {
        // CodeEditor also calls this during construction and when changing wrap mode.
        if (folds != null) folds.expand();
        super.createLayout(clearCache);
    }

    public SoraPane(Context context) {
        super(context);
        setTypefaceText(Typeface.MONOSPACE);
        setTextSize(16);
        setLineNumberEnabled(true);
        folds = new EditorFolds(this);
        getComponent(EditorDiagnosticTooltipWindow.class).setLayout(new DiagnosticCard(this));
        changes = subscribeEvent(ContentChangeEvent.class, (event, unsubscribe) -> {
            hideCompletionRows();
            caretTapped = false;
            wordEnd = -1;
            if (analysis != null && !replacing && event.getAction() == ContentChangeEvent.ACTION_INSERT
                    && !event.isCausedByUndoManager() && event.getChangedText().length() <= 80) {
                wordEnd = event.getChangeEnd().index;
            }
            if (event.getAction() != ContentChangeEvent.ACTION_SET_NEW_TEXT) queueCompletion();
            if (listener != null && event.getAction() != ContentChangeEvent.ACTION_SET_NEW_TEXT) {
                listener.run();
            }
            // setText resets the cursor without sending a SelectionChangeEvent.
            if (event.getAction() == ContentChangeEvent.ACTION_SET_NEW_TEXT) {
                getComponent(EditorTextActionWindow.class).dismiss();
                updateSelectionActions();
            }
        });
        selections = subscribeEvent(SelectionChangeEvent.class, (event, receipt) -> {
            if (completions != null && completions.isShowing()) hideCompletionRows();
            caretTapped = event.getCause() == SelectionChangeEvent.CAUSE_TAP;
            if (caretTapped) tapSequence++;
            folds.revealSelection();
            if (analysis != null) analysis.selectionChanged();
            queueCompletion();
            // Moving away and back must not reopen a suggestion for an old insertion.
            if (isSelectText() || caretOffset() != wordEnd) wordEnd = -1;
            updateSelectionActions();
        });
    }

    /** The popup is outside the view hierarchy and would cover rows in the file drawer. */
    public void watchDrawer(DrawerLayout host) {
        if (drawer != null) drawer.removeDrawerListener(drawerListener);
        drawer = host;
        if (drawer != null) drawer.addDrawerListener(drawerListener);
    }

    public String blockCommentStyle() { return commentStyle; }

    public void setSelectionListener(Runnable value) {
        if (disposed) return;
        selectionListener = value;
        selection.update(0, 0, 0);
        updateSelectionActions();
    }

    private void updateSelectionActions() {
        if (commentButton != null) {
            commentButton.setVisibility(!commentStyle.isEmpty() && commentAction != null && isSelectText() ? VISIBLE : GONE);
        }
        if (selectionListener != null && selection.update(getSelectionStart(), getSelectionEnd(), caretOffset())) {
            selectionListener.run();
        }
    }

    /** Append one action to Sora's scrollable toolbar. Leave its handlers and sizing intact. */
    public void setCommentAction(String label, Runnable action) {
        if (disposed) return;
        commentAction = action;
        if (commentButton == null && action == null) return;
        var window = getComponent(EditorTextActionWindow.class);
        if (commentButton == null) {
            // 0.24.7 exposes the popup root. Keep the stock menu on incompatible layouts.
            if (!(window.getView().getChildAt(0) instanceof HorizontalScrollView scroll)
                    || !(scroll.getChildAt(0) instanceof LinearLayout row)) return;
            commentButton = new ImageButton(getContext(), null, 0);
            // Keep the 20dp glyph centered in the same 45dp target as the stock actions.
            commentButton.setScaleType(ImageButton.ScaleType.CENTER);
            commentButton.setImageResource(R.drawable.ic_block_comment);
            var ripple = new TypedValue();
            if (getContext().getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                commentButton.setBackgroundResource(ripple.resourceId);
            }
            commentButton.setOnClickListener(view -> {
                if (disposed || commentStyle.isEmpty() || commentAction == null || !isEditable() || !isSelectText()
                        || hasComposingText() || !window.isShowing()) return;
                window.dismiss();
                commentAction.run();
            });
            int side = (int) (getDpUnit() * 45);
            row.addView(commentButton, side, side);
        }
        commentButton.setContentDescription(label);
        commentButton.setTooltipText(label);
        commentButton.setColorFilter(getColorScheme().getColor(EditorColorScheme.TEXT_ACTION_WINDOW_ICON_COLOR));
        updateSelectionActions();
    }

    public LuaVocabulary wordList() { return vocabulary; }

    @FunctionalInterface
    public interface CompletionChoice {
        void choose(int index);
    }

    // LatinIME can mark an existing word as composing just after a tap.
    // A read-only inspection survives until the first actual content change.
    boolean canShowRows(boolean inspection) {
        return !disposed && isAttachedToWindow() && isShown() && hasWindowFocus() && hasFocus()
                && isEditable() && !isSelectText() && (inspection ? caretTapped : !hasComposingText())
                && (drawer == null || !drawer.isDrawerVisible(Gravity.START))
                && !getComponent(EditorTextActionWindow.class).isShowing();
    }

    /** One-based row indices go back to the Lua controller for final version checks. */
    public void showCompletionRows(LuaTable rows, CompletionChoice callback) {
        hideCompletionRows();
        if (rows == null || rows.rawlen() == 0) return;
        var first = rows.rawget(1);
        boolean inspection = rows.rawlen() == 1 && first.istable()
                && "local".equals(first.rawget("kind").optjstring(""))
                && !first.rawget("selectable").toboolean();
        if (!canShowRows(inspection)) return;
        var diagnostic = getComponent(EditorDiagnosticTooltipWindow.class);
        if (diagnostic.isShowing()) {
            if (caretTapped) return;
            diagnostic.dismiss();
        }
        if (completions == null) completions = new CompletionPopup(this);
        completions.showRows(rows, callback, inspection);
    }

    // One pending request for both selection and text changes. The slower shared
    // ticker still handles late IME commits, index publication and busy workers.
    public void setCompletionRequest(Runnable request) {
        removeCallbacks(requestAfterInput);
        completionRequest = disposed ? null : request;
    }

    private void queueCompletion() {
        if (completionRequest == null) return;
        removeCallbacks(requestAfterInput);
        if (!isSelectText() && hasFocus()) postDelayed(requestAfterInput, 65);
    }

    public void hideCompletionRows() {
        if (completions != null) completions.dismiss();
    }

    @Override public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (completions != null && event.hasNoModifiers() && completions.handleKey(keyCode)) return true;
        return super.onKeyDown(keyCode, event);
    }

    @Override protected void onFocusChanged(boolean gain, int direction, Rect previous) {
        if (!gain) {
            caretTapped = false;
            hideCompletionRows();
        }
        super.onFocusChanged(gain, direction, previous);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        if (!hasFocus) {
            caretTapped = false;
            hideCompletionRows();
        }
        super.onWindowFocusChanged(hasFocus);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(requestAfterInput);
        hideCompletionRows();
        super.onDetachedFromWindow();
    }

    /** Distinguish repeated taps at the same offset from text input or navigation. */
    public long symbolTap() {
        if (!caretTapped || !canShowRows(true)) return 0;
        int at = caretOffset();
        var text = getText();
        boolean adjacent = at > 0 && Character.isJavaIdentifierPart(text.charAt(at - 1))
                || at < text.length() && Character.isJavaIdentifierPart(text.charAt(at));
        return adjacent ? tapSequence : 0;
    }

    public LuaVocabulary wordsForInput() {
        return !disposed && wordEnd >= 2 && caretOffset() == wordEnd && !isSelectText()
                && !hasComposingText() && vocabulary.isReady() ? vocabulary : null;
    }

    public void setBufferEditListener(Runnable value) {
        listener = value;
    }

    /** The private sample has no project binding. Only the workbench calls this. */
    public void setSourcePath(String path) {
        setSourcePath(path, "%d · %s");
    }

    public void setSourcePath(String path, String lineFormat) {
        if (disposed) return;
        hideCompletionRows();
        if (analysis == null) {
            // Keep a real text input connection for tablets and external keyboards.
            // Android controls whether to show the IME alongside a physical keyboard.
            setDisableSoftKbdIfHardKbdAvailable(false);
            WorkbenchLanguage language = new WorkbenchLanguage(this, lineFormat);
            analysis = language.getAnalyzeManager();
            setEditorLanguage(language);
        }
        wordEnd = -1;
        String ext = FileHighlight.extension(path);
        codeWords = FileHighlight.codeWords(ext);
        commentStyle = FileHighlight.blockComment(ext);
        updateSelectionActions();
        analysis.bind(path);
    }

    @Override public TextRange getWordRange(int line, int column) {
        // ICU can group "Tasks.load" into one word. Use Sora's identifier
        // boundaries for code and retain normal segmentation for other text.
        if (codeWords && column >= 0 && column < getText().getColumnCount(line)) {
            char c = getText().charAt(line, column);
            if (c < 128 && Character.isJavaIdentifierPart(c)) {
                return super.getWordRange(line, column, false);
            }
        }
        return super.getWordRange(line, column);
    }

    public String getError() { return analysis == null ? null : analysis.error(); }
    /** A missing check result is distinct from a completed check with no findings. */
    public List<EditorDiagnostics.Problem> problemSnapshot() {
        return !disposed && hasSyntaxResult() ? analysis.problems() : null;
    }

    public LuaTable syntaxProblems() {
        return LegacyDiagnostics.problems(problemSnapshot());
    }

    public boolean hasSyntaxResult() { return analysis != null && analysis.checked(); }

    public void setModuleDiagnostics(String source, LuaTable items, String titleFormat, String messageFormat) {
        if (!disposed && analysis != null) {
            analysis.setModuleDiagnostics(source, LegacyDiagnostics.members(items), titleFormat, messageFormat);
        }
    }

    public void clearModuleDiagnostics() {
        if (!disposed && analysis != null) analysis.clearModuleDiagnostics();
    }

    public void checkSyntax(Runnable reply) {
        if (analysis == null) reply.run();
        else analysis.check(reply);
    }

    public void formatLua(Runnable rejected) {
        if (analysis == null) rejected.run();
        else analysis.format(rejected);
    }

    public void applyNameColors(int global, int local, int upvalue) {
        EditorColorScheme scheme = getColorScheme();
        scheme.setColor(LuaStyles.GLOBAL_NAME, global);
        scheme.setColor(LuaStyles.LOCAL_NAME, local);
        scheme.setColor(LuaStyles.UPVALUE_NAME, upvalue);
    }

    public void applyLuaColors(int keyword, int string, int comment, int number, int function, int operator) {
        EditorColorScheme scheme = getColorScheme();
        scheme.setColor(EditorColorScheme.KEYWORD, keyword);
        scheme.setColor(EditorColorScheme.LITERAL, string);
        scheme.setColor(EditorColorScheme.COMMENT, comment);
        scheme.setColor(EditorColorScheme.ATTRIBUTE_VALUE, number);
        scheme.setColor(EditorColorScheme.FUNCTION_NAME, function);
        scheme.setColor(EditorColorScheme.OPERATOR, operator);
    }

    public MinimapViewport minimapViewport() {
        return new SoraViewport(this);
    }

    public void applyWorkbenchColors(int background, int foreground, int muted, int primary, int caret) {
        releaseCompletions();
        EditorColorScheme scheme = getColorScheme();
        scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, background);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, background);
        scheme.setColor(EditorColorScheme.TEXT_NORMAL, foreground);
        scheme.setColor(EditorColorScheme.LINE_NUMBER, muted);
        scheme.setColor(EditorColorScheme.LINE_NUMBER_CURRENT, primary);
        scheme.setColor(EditorColorScheme.LINE_DIVIDER, muted & 0x00ffffff | 0x40000000);
        scheme.setColor(EditorColorScheme.CURRENT_LINE, primary & 0x00ffffff | 0x12000000);
        scheme.setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, primary & 0x00ffffff | 0x40000000);
        scheme.setColor(EditorColorScheme.BLOCK_LINE, muted & 0x00ffffff | 0x42000000);
        scheme.setColor(EditorColorScheme.BLOCK_LINE_CURRENT, primary & 0x00ffffff | 0x92000000);
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_BACKGROUND, primary & 0x00ffffff | 0x30000000);
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_BORDER, primary);
        scheme.setColor(EditorColorScheme.SELECTION_INSERT, caret);
        scheme.setColor(EditorColorScheme.SELECTION_HANDLE, caret);
    }

    public void applySoraPreferences(boolean numbers, boolean currentLine, boolean animate, int reference) {
        setLineNumberEnabled(numbers);
        setHighlightCurrentLine(currentLine);
        setCursorAnimationEnabled(animate);
        getColorScheme().setColor(LuaStyles.REFERENCE, reference & 0x00ffffff | 0x38000000);
    }

    public void setShowWhitespace(boolean show) {
        setNonPrintablePaintingFlags(show ? FLAG_DRAW_WHITESPACE_LEADING | FLAG_DRAW_WHITESPACE_INNER
                | FLAG_DRAW_WHITESPACE_TRAILING | FLAG_DRAW_LINE_SEPARATOR : 0);
    }

    public boolean isSelectText() { return getCursor().isSelected(); }
    public int getSelectionStart() { return getCursor().getLeft(); }
    public int getSelectionEnd() { return getCursor().getRight(); }

    public String getSelectedText() {
        return getText().subSequence(getSelectionStart(), getSelectionEnd()).toString();
    }

    public void paste(String text) {
        // Symbol bar and block comments supply the exact text, including pairs.
        commitText(text, false, false);
    }

    public void gotoLine(int oneBased) {
        setSelection(Math.max(0, Math.min(getLineCount() - 1, oneBased - 1)), 0);
    }

    public int caretOffset() {
        Cursor cursor = getCursor();
        return cursor.isSelected() && cursor.right().equals(selectionAnchor)
                ? cursor.getLeft() : cursor.getRight();
    }

    private CharPosition position(int offset) {
        int index = Math.max(0, Math.min(getText().length(), offset));
        if (index > 0 && index < getText().length()) {
            char before = getText().charAt(index - 1);
            char after = getText().charAt(index);
            if (Character.isSurrogatePair(before, after) || (before == '\r' && after == '\n')) index--;
        }
        return getText().getIndexer().getCharPosition(index);
    }

    @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        super.onSizeChanged(width, height, oldWidth, oldHeight);
        if (revealAfterLayout && !disposed && width > 0 && height > 0) {
            revealAfterLayout = false;
            ensureSelectingTargetVisible();
        }
    }

    public void selectOffsets(int start, int end) {
        CharPosition left = position(Math.min(start, end));
        CharPosition right = position(Math.max(start, end));
        // Restoring a cursor before measurement would scroll by the entire
        // prefix width, even if the completed view fits the whole line.
        revealAfterLayout = getWidth() == 0 || getHeight() == 0;
        if (left.index == right.index) {
            setSelection(left.line, left.column, !revealAfterLayout);
        } else {
            // Sora expects ordered endpoints and preserves an anchor at either edge.
            // Set the anchor before it synchronously dispatches the selection event.
            selectionAnchor = start > end ? right : left;
            setSelectionRegion(left.line, left.column, right.line, right.column, false);
            if (!revealAfterLayout) ensureSelectingTargetVisible();
        }
    }

    public boolean replaceOffsets(int start, int end, String replacement) {
        if (disposed || start < 0 || end < start || end > getText().length()
                || position(start).index != start || position(end).index != end) return false;
        replacing = true;
        try {
            getText().replace(start, end, replacement);
            return true;
        } finally {
            replacing = false;
        }
    }

    private void releaseCompletions() {
        if (completions == null) return;
        completions.dismiss();
        completions.unregister();
        completions = null;
    }

    public void disposePane() {
        if (disposed) return;
        disposed = true;
        setCompletionRequest(null);
        releaseCompletions();
        watchDrawer(null);
        listener = null;
        selectionListener = null;
        commentAction = null;
        if (commentButton != null) commentButton.setOnClickListener(null);
        folds.dispose();
        changes.unsubscribe();
        selections.unsubscribe();
        release();
    }
}
