package com.nekolaska.ideprobe;

import android.graphics.*;
import android.graphics.drawable.Drawable;
import com.nekolaska.editor.LuaOutline;
import io.github.rosemoe.sora.event.SideIconClickEvent;
import io.github.rosemoe.sora.event.SubscriptionReceipt;
import io.github.rosemoe.sora.lang.styling.Styles;
import io.github.rosemoe.sora.lang.styling.line.LineSideIcon;
import io.github.rosemoe.sora.widget.FoldLayout;
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme;
import java.util.List;

final class EditorFolds {
    private final SourcePane pane;
    private final SubscriptionReceipt<SideIconClickEvent> clicks;
    private FoldRows rows;

    EditorFolds(SourcePane pane) {
        this.pane = pane;
        clicks = pane.subscribeEvent(SideIconClickEvent.class, (event, receipt) -> {
            var icon = event.getClickedIcon();
            if (!(icon.getDrawable() instanceof Chevron arrow) || rows == null || rows != arrow.owner
                    || pane.isWordwrap() || pane.isSelectText()) return;
            event.intercept();
            int line = icon.getLine();
            rows.toggle(line);
            if (rows.hidden(pane.getCursor().getLeftLine())) pane.setSelection(line, 0);
            FoldLayout.restore(pane);
            if (rows.active() && !FoldLayout.install(pane, rows)) { clear(); return; }
            pane.hideCompletionRows();
            pane.invalidate();
            pane.requestLayout();
            pane.ensurePositionVisible(line, 0, false);
        });
    }

    boolean hidden(int line) { return rows != null && rows.active() && rows.hidden(line); }

    void clear() {
        FoldLayout.restore(pane);
        rows = null;
    }

    void dispose() { clear(); clicks.unsubscribe(); }

    void expand() {
        if (rows == null || !rows.active()) return;
        FoldLayout.restore(pane);
        rows.openAll();
        pane.invalidate();
    }

    void revealSelection() {
        if (rows == null || !rows.active()) return;
        var cursor = pane.getCursor();
        if (rows.hidden(cursor.getLeftLine()) || rows.hidden(cursor.getRightLine()) || cursor.isSelected())
            expand();
    }

    void update(Styles styles, List<LuaOutline.Block> blocks) {
        clear();
        if (styles == null || blocks.isEmpty() || pane.isWordwrap()) return;
        int[] ends = new int[pane.getLineCount()];
        var index = pane.getText().getIndexer();
        for (var block : blocks) {
            int start = index.getCharPosition(block.getStart()).line;
            int end = index.getCharPosition(block.getEnd() - 1).line;
            // Keep the closing line, which may also contain further statements.
            if (end > start + 1) ends[start] = Math.max(ends[start], end - 1);
        }
        rows = new FoldRows(ends);
        for (int i = 0; i < ends.length; i++) if (ends[i] > i)
            styles.addLineStyle(new LineSideIcon(i, new Chevron(rows, i)));
        styles.finishBuilding();
    }

    private final class Chevron extends Drawable {
        final FoldRows owner;
        final int line;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        Chevron(FoldRows owner, int line) {
            this.owner = owner;
            this.line = line;
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(1.6f * pane.getDpUnit());
        }

        @Override public void draw(Canvas canvas) {
            if (owner != rows || pane.isWordwrap()) return;
            var rect = getBounds();
            float x = rect.exactCenterX(), y = rect.exactCenterY(), r = rect.height() * .18f;
            paint.setColor(pane.getColorScheme().getColor(owner.closed(line)
                    ? EditorColorScheme.LINE_NUMBER_CURRENT : EditorColorScheme.LINE_NUMBER));
            int save = canvas.save();
            if (owner.closed(line)) canvas.rotate(-90, x, y);
            canvas.drawLine(x-r, y-r/2, x, y+r/2, paint);
            canvas.drawLine(x, y+r/2, x+r, y-r/2, paint);
            canvas.restoreToCount(save);
        }
        @Override public void setAlpha(int value) { paint.setAlpha(value); }
        @Override public void setColorFilter(ColorFilter value) { paint.setColorFilter(value); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
