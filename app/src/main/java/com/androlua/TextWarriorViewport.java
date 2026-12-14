package com.androlua;

import android.view.ViewTreeObserver;

import com.myopicmobile.textwarrior.android.FreeScrollingTextField;
import com.myopicmobile.textwarrior.common.DocumentProvider;

/** Translates TextWarrior visual rows to the minimap's logical lines. */
final class TextWarriorViewport implements MinimapViewport {
    private final FreeScrollingTextField editor;
    private ViewTreeObserver.OnScrollChangedListener scrollListener;
    private ViewTreeObserver.OnGlobalLayoutListener layoutListener;

    TextWarriorViewport(FreeScrollingTextField editor) {
        this.editor = editor;
    }

    @Override
    public void listen(Runnable onScroll, Runnable onLayout) {
        stopListening();
        ViewTreeObserver observer = editor.getViewTreeObserver();
        if (!observer.isAlive()) return;
        scrollListener = onScroll::run;
        layoutListener = onLayout::run;
        observer.addOnScrollChangedListener(scrollListener);
        observer.addOnGlobalLayoutListener(layoutListener);
    }

    @Override
    public void stopListening() {
        if (scrollListener == null && layoutListener == null) return;
        ViewTreeObserver observer = editor.getViewTreeObserver();
        if (observer.isAlive()) {
            if (scrollListener != null) observer.removeOnScrollChangedListener(scrollListener);
            if (layoutListener != null) observer.removeOnGlobalLayoutListener(layoutListener);
        }
        scrollListener = null;
        layoutListener = null;
    }

    @Override
    public int getScrollY() {
        return editor.getScrollY();
    }

    @Override
    public int getHeight() {
        return editor.getHeight();
    }

    @Override
    public String readText() {
        try {
            if (editor instanceof LuaEditor) {
                CharSequence text = ((LuaEditor) editor).getText();
                return text != null ? text.toString() : "";
            }
            DocumentProvider doc = editor.createDocumentProvider();
            return doc != null ? doc.toString() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private float rowHeight() {
        try {
            int y0 = editor.getPaintBaseline(0);
            int y1 = editor.getPaintBaseline(1);
            if (y1 > y0) return y1 - y0;
        } catch (Throwable ignored) {
        }
        float size = editor.getTextSize();
        return size > 0 ? size * 1.35f : 40f;
    }

    @Override
    public Range visibleRange(int logicalLineCount) {
        DocumentProvider doc = null;
        int rowCount = Math.max(1, logicalLineCount);
        try {
            doc = editor.createDocumentProvider();
            if (doc != null) rowCount = Math.max(1, doc.getRowCount());
        } catch (Throwable ignored) {
        }
        return range(doc, rowCount, logicalLineCount, getScrollY(), getHeight(), rowHeight());
    }

    static Range range(DocumentProvider doc, int rowCount, int lineCount, int y, int height, float rowHeight) {
        if (rowHeight <= 0 || rowCount <= 0 || lineCount <= 0) return null;
        height = Math.max(1, height);
        int first = clamp((int) Math.floor(y / rowHeight), 0, rowCount - 1);
        int last = clamp((int) Math.ceil((y + (float) height) / rowHeight) - 1, first, rowCount - 1);
        int middle = clamp((int) Math.floor((y + height * 0.5f) / rowHeight), first, last);
        int start = logicalLineForVisualRow(doc, first, lineCount);
        int end = Math.max(start, logicalLineForVisualRow(doc, last, lineCount));
        return new Range(start, end, logicalLineForVisualRow(doc, middle, lineCount) + 0.5f);
    }

    @Override
    public void jumpToLine(int line) {
        if (editor instanceof LuaEditor) {
            ((LuaEditor) editor).gotoLine(line + 1);
        } else {
            DocumentProvider doc = editor.createDocumentProvider();
            if (doc == null) return;
            int offset = doc.getLineOffset(line);
            if (offset >= 0) {
                editor.moveCaret(offset);
                editor.focusCaret();
            }
        }
    }

    @Override
    public void centerOnLine(float center, int logicalLineCount) {
        float rowHeight = rowHeight();
        if (rowHeight <= 0 || getHeight() <= 0 || logicalLineCount <= 0) return;
        DocumentProvider doc;
        int rowCount;
        try {
            doc = editor.createDocumentProvider();
            if (doc == null) return;
            rowCount = doc.getRowCount();
        } catch (Throwable ignored) {
            return;
        }
        if (rowCount <= 0) return;
        int y = targetY(doc, rowCount, logicalLineCount, center, getHeight(), rowHeight);
        editor.scrollTo(editor.getScrollX(), y);
    }

    static int targetY(DocumentProvider doc, int rowCount, int lineCount, float center, int height, float rowHeight) {
        float visualCenter = visualRowCenterForLogicalLine(doc, center, lineCount, rowCount);
        int maxY = Math.max(0, Math.round(rowCount * rowHeight - height));
        return clamp(Math.round(visualCenter * rowHeight - height / 2f), 0, maxY);
    }

    /** Maps a TextWarrior visual row to its source line. */
    private static int logicalLineForVisualRow(
        DocumentProvider doc, int visualRow, int logicalLineCount
    ) {
        if (logicalLineCount <= 0) return 0;
        if (doc == null) return clamp(visualRow, 0, logicalLineCount - 1);
        try {
            int offset = doc.getRowOffset(visualRow);
            if (offset >= 0) {
                return clamp(doc.findLineNumber(offset), 0, logicalLineCount - 1);
            }
        } catch (Throwable ignored) {
        }
        return clamp(visualRow, 0, logicalLineCount - 1);
    }

    /** Returns the visual-row center occupied by a fractional source-line position. */
    private static float visualRowCenterForLogicalLine(
        DocumentProvider doc, float lineCenter, int logicalLineCount, int visualRowCount
    ) {
        if (visualRowCount <= 0) return 0f;
        float linePosition = clampFloat(
            lineCenter - 0.5f, 0f, Math.max(0, logicalLineCount - 1)
        );
        int lowerLine = (int) Math.floor(linePosition);
        int upperLine = Math.min(logicalLineCount - 1, lowerLine + 1);
        float lowerRow = visualRowCenterForLogicalLine(
            doc, lowerLine, logicalLineCount, visualRowCount
        );
        float upperRow = visualRowCenterForLogicalLine(
            doc, upperLine, logicalLineCount, visualRowCount
        );
        return lowerRow + (linePosition - lowerLine) * (upperRow - lowerRow);
    }

    private static float visualRowCenterForLogicalLine(
        DocumentProvider doc, int line, int logicalLineCount, int visualRowCount
    ) {
        if (doc == null || visualRowCount <= 0) {
            return clampFloat(line + 0.5f, 0f, visualRowCount);
        }
        try {
            int startOffset = doc.getLineOffset(line);
            int startRow = startOffset >= 0 ? doc.findRowNumber(startOffset) : -1;
            if (startRow >= 0) {
                int endRow = visualRowCount;
                if (line + 1 < logicalLineCount) {
                    int nextOffset = doc.getLineOffset(line + 1);
                    int nextRow = nextOffset >= 0 ? doc.findRowNumber(nextOffset) : -1;
                    if (nextRow > startRow) endRow = nextRow;
                }
                endRow = clamp(endRow, startRow + 1, visualRowCount);
                return (startRow + endRow) * 0.5f;
            }
        } catch (Throwable ignored) {
        }
        return clampFloat(line + 0.5f, 0f, visualRowCount);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static float clampFloat(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
