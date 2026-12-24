package com.nekolaska.ideprobe;

import org.junit.Test;
import static org.junit.Assert.*;

public class FoldRowsTest {
    @Test public void nestedFoldsPreserveChildStateAndDocumentLines() {
        var rows = new FoldRows(new int[]{5, 3, 0, 0, 0, 0, 0, 0});
        rows.toggle(1);
        assertEquals(6, rows.count());
        assertEquals(4, rows.line(2));
        rows.toggle(0);
        assertEquals(3, rows.count());
        assertEquals(6, rows.line(1));
        assertEquals(0, rows.row(3));
        rows.toggle(0);
        assertTrue(rows.closed(1));
        assertTrue(rows.hidden(3));
        assertEquals(2, rows.row(4));
        rows.openAll();
        for (int i=0; i<8; i++) assertEquals(i, rows.line(rows.row(i)));
    }

    @Test public void invalidOrEmptyRangesDoNotHideRows() {
        var rows = new FoldRows(new int[]{4, 0, 2});
        for (int i=-1; i<4; i++) rows.toggle(i);
        assertEquals(3, rows.count());
        assertFalse(rows.active());
    }
}
