package com.nekolaska.ideprobe;

import java.util.BitSet;

/** Line indices never change in the document. Closed children keep their state. */
public final class FoldRows {
    private final int[] ends, lines, rows;
    private final BitSet closed = new BitSet();
    private int count;

    FoldRows(int[] ends) {
        this.ends = ends;
        lines = new int[ends.length];
        rows = new int[ends.length];
        rebuild();
    }

    private void rebuild() {
        count = 0;
        for (int line = 0; line < ends.length;) {
            int stop = closed.get(line) ? ends[line] : line;
            lines[count] = line;
            while (line <= stop) rows[line++] = count;
            count++;
        }
    }

    void toggle(int line) {
        if (line < 0 || line >= ends.length || ends[line] <= line || ends[line] >= ends.length) return;
        closed.flip(line);
        rebuild();
    }

    void openAll() { closed.clear(); rebuild(); }
    boolean closed(int line) { return closed.get(line); }
    boolean active() { return !closed.isEmpty(); }
    public int count() { return count; }
    public int line(int row) { return lines[Math.max(0, Math.min(count - 1, row))]; }
    public int row(int line) { return rows[Math.max(0, Math.min(rows.length - 1, line))]; }
    public boolean hidden(int line) { return line(row(line)) != line; }
}
