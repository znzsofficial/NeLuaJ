package io.github.rosemoe.sora.widget;

import android.util.SparseArray;
import com.nekolaska.ideprobe.FoldRows;
import io.github.rosemoe.sora.lang.analysis.StyleUpdateRange;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.text.ContentLine;
import io.github.rosemoe.sora.util.IntPair;
import io.github.rosemoe.sora.widget.layout.*;

/** Sora 0.24.7 has package-visible layout storage and no public fold setter.
 * Keep this adapter isolated. Never install over wrapped or unknown layouts. */
public final class FoldLayout implements Layout {
    private final CodeEditor editor;
    private final Layout base;
    private final FoldRows rows;

    private FoldLayout(CodeEditor editor, FoldRows rows) {
        this.editor = editor;
        base = editor.layout;
        this.rows = rows;
    }

    public static void restore(CodeEditor editor) {
        if (editor.layout instanceof FoldLayout fold) editor.layout = fold.base;
    }

    public static boolean install(CodeEditor editor, FoldRows rows) {
        restore(editor);
        if (!(editor.layout instanceof LineBreakLayout) || editor.isWordwrap()) return false;
        editor.layout = new FoldLayout(editor, rows);
        return true;
    }

    @Override public int getRowCount() { return rows.count(); }
    @Override public int getLayoutHeight() { return rows.count() * editor.getRowHeight(); }
    @Override public int getLayoutWidth() { return base.getLayoutWidth(); }
    @Override public int getLineNumberForRow(int row) { return rows.line(row); }
    @Override public int getRowCountForLine(int line) { return rows.hidden(line) ? 0 : 1; }
    @Override public int getRowIndexForPosition(int offset) { return rows.row(base.getRowIndexForPosition(offset)); }
    @Override public Row getRowAt(int row) { return base.getRowAt(rows.line(row)); }

    @Override public RowIterator obtainRowIterator(int start, SparseArray<ContentLine> cache) {
        return new RowIterator() {
            int index = start;
            public void reset() { index = start; }
            public boolean hasNext() { return index < rows.count(); }
            public Row next() { return getRowAt(index++); }
        };
    }

    @Override public VisualLocation getVisualPositionForLayoutOffset(float x, float y) {
        int height = Math.max(1, editor.getRowHeight());
        return base.getVisualPositionForLayoutOffset(x, rows.line((int)(y / height)) * height + height / 2f);
    }

    @Override public float[] getCharLayoutOffset(int line, int column, float[] buffer) {
        float[] result = base.getCharLayoutOffset(line, column, buffer);
        result[0] = (rows.row(line) + 1) * editor.getRowHeight();
        return result;
    }

    private long move(int line, int column, int step) {
        int target = rows.row(line) + step;
        if (target < 0) return IntPair.pack(0, 0);
        if (target >= rows.count()) return IntPair.pack(line, editor.getText().getColumnCount(line));
        int next = rows.line(target);
        return IntPair.pack(next, Math.min(column, editor.getText().getColumnCount(next)));
    }

    @Override public long getUpPosition(int line, int column) { return move(line, column, -1); }
    @Override public long getDownPosition(int line, int column) { return move(line, column, 1); }
    @Override public void invalidateLines(StyleUpdateRange range) { base.invalidateLines(range); }
    @Override public void destroyLayout() { base.destroyLayout(); }
    @Override public void beforeReplace(Content text) { restore(editor); base.beforeReplace(text); }
    @Override public void afterDelete(Content doc, int l, int c, int el, int ec, CharSequence value) {
        restore(editor);
        base.afterDelete(doc, l, c, el, ec, value);
    }
    @Override public void afterInsert(Content doc, int l, int c, int el, int ec, CharSequence value) {
        restore(editor);
        base.afterInsert(doc, l, c, el, ec, value);
    }
}
