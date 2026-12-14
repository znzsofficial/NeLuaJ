package com.nekolaska.ideprobe;

import android.view.ViewTreeObserver;

import com.androlua.MinimapViewport;

import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.layout.Layout;

/** Sora scrolls its own layout. Android View.getScrollY() stays at zero. */
final class SoraViewport implements MinimapViewport {
    private final CodeEditor editor;
    private ViewTreeObserver observer;
    private ViewTreeObserver.OnPreDrawListener listener;

    SoraViewport(CodeEditor editor) {
        this.editor = editor;
    }

    @Override public String readText() {
        // Only the minimap copy needs LF separators for the existing lexer.
        String text = editor.getText().toString();
        return text.indexOf('\r') < 0 ? text : text.replace("\r\n", "\n").replace('\r', '\n');
    }

    @Override public int getScrollY() {
        return editor.getOffsetY();
    }

    @Override public int getHeight() {
        return editor.getHeight();
    }

    @Override public Range visibleRange(int logicalLineCount) {
        Layout layout = editor.getLayout();
        int lines = Math.min(logicalLineCount, editor.getLineCount());
        if (layout == null || lines <= 0 || getHeight() <= 0) return null;
        int rows = layout.getRowCount();
        if (rows <= 0) return null;
        int y = Math.max(0, getScrollY());
        int rowHeight = editor.getRowHeight();
        int first = Math.min(rows - 1, y / rowHeight);
        int last = Math.min(rows - 1, (y + getHeight() - 1) / rowHeight);
        int middle = Math.min(rows - 1, (y + getHeight() / 2) / rowHeight);
        return new Range(
                Math.min(lines - 1, layout.getLineNumberForRow(first)),
                Math.min(lines - 1, layout.getLineNumberForRow(last)),
                Math.min(lines - 1, layout.getLineNumberForRow(middle)) + 0.5f);
    }

    @Override public void jumpToLine(int line) {
        if (line >= 0 && line < editor.getLineCount()) editor.setSelection(line, 0);
    }

    // Binary search the monotonic row table. A very long line may span thousands
    // of visual rows, so avoid counting its soft breaks on each drag event.
    private static int firstRow(Layout layout, int line) {
        int low = 0, high = layout.getRowCount();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (layout.getLineNumberForRow(mid) < line) low = mid + 1;
            else high = mid;
        }
        return low;
    }

    @Override public void centerOnLine(float center, int logicalLineCount) {
        Layout layout = editor.getLayout();
        int lines = Math.min(logicalLineCount, editor.getLineCount());
        if (layout == null || layout.getRowCount() <= 0 || getHeight() <= 0 || lines <= 0) return;
        float position = Math.max(0f, Math.min(lines - 1f, center - 0.5f));
        int line = (int) position;
        float row = position + 0.5f;
        if (layout.getRowCount() != editor.getLineCount()) {
            int start = firstRow(layout, line);
            int next = firstRow(layout, line + 1);
            row = (start + next) * 0.5f;
            if (position > line) {
                row += (position - line) * (firstRow(layout, line + 2) - start) * 0.5f;
            }
        }
        int y = Math.round(row * editor.getRowHeight() - getHeight() * 0.5f);
        // The Sora handler clamps to its scroll range, including any bottom inset.
        editor.getEventHandler().scrollBy(0, y - getScrollY());
    }

    @Override public void listen(Runnable onScroll, Runnable onLayout) {
        stopListening();
        // ScrollEvent reports a target before the scroller moves. Observe actual
        // offsets during flings and reflow without copying text or posting a timer.
        listener = new ViewTreeObserver.OnPreDrawListener() {
            private Layout previous;
            private int y, height, rows, rowHeight;

            @Override public boolean onPreDraw() {
                if (listener != this) return true;
                Layout layout = editor.getLayout();
                if (layout == null) return true;
                int offset = getScrollY();
                if (previous != layout || height != getHeight() || rows != layout.getRowCount()
                        || rowHeight != editor.getRowHeight()) {
                    previous = layout;
                    height = getHeight();
                    rows = layout.getRowCount();
                    rowHeight = editor.getRowHeight();
                    onLayout.run();
                } else if (y != offset) {
                    onScroll.run();
                }
                y = offset;
                return true;
            }
        };
        observer = editor.getViewTreeObserver();
        observer.addOnPreDrawListener(listener);
    }

    @Override public void stopListening() {
        if (listener == null) return;
        // An unattached editor's observer is merged into the window on attach.
        if (!observer.isAlive()) observer = editor.getViewTreeObserver();
        if (observer.isAlive()) observer.removeOnPreDrawListener(listener);
        listener = null;
        observer = null;
    }
}
