package com.nekolaska.ideprobe;

import org.junit.Test;
import static org.junit.Assert.*;

public class SoraSelectionTest {
    @Test public void ignoresCaretMotionAndReportsCollapseOnce() {
        var selection = new SoraSelection();
        assertFalse(selection.update(0, 0, 0));
        assertFalse(selection.update(9, 9, 9));
        assertTrue(selection.update(3, 9, 9));
        assertFalse(selection.update(3, 9, 9));
        assertTrue(selection.update(9, 9, 9));
        assertFalse(selection.update(0, 0, 0));
    }

    @Test public void tracksBothHandlesAndReversingTheActiveEnd() {
        var selection = new SoraSelection();
        assertTrue(selection.update(2, 6, 6));
        assertTrue(selection.update(2, 6, 2));
        assertTrue(selection.update(2, 8, 2));
        assertTrue(selection.update(4, 8, 8));
        assertTrue(selection.update(10, 14, 14));
        assertFalse(selection.update(10, 14, 14));
    }
}
