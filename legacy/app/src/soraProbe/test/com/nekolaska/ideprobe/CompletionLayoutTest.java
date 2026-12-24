package com.nekolaska.ideprobe;

import org.junit.Test;

import static org.junit.Assert.*;

public class CompletionLayoutTest {
    @Test public void scrollKeepsKeyboardChoiceOnVisibleSelectableRows() {
        assertEquals(18, CompletionLayout.visibleChoice(0, 18, 4, false, true, i -> true));
        assertEquals(19, CompletionLayout.visibleChoice(18, 18, 4, true, true, i -> true));
        assertEquals(20, CompletionLayout.visibleChoice(20, 18, 4, true, true, i -> true));
        assertEquals(20, CompletionLayout.visibleChoice(0, 18, 4, true, true, i -> i == 20));
        assertEquals(18, CompletionLayout.visibleChoice(0, 18, 2, true, true, i -> true));
        assertEquals(-1, CompletionLayout.visibleChoice(0, 18, 2, false, false, i -> false));
    }

    @Test public void alignsToCaretAndFlipsAboveKeyboard() {
        var below = CompletionLayout.place(10, 20, 320, 500, 84, 100, 24, 180, 140, 6, 40);
        assertEquals(84, below.x);
        assertEquals(106, below.y);
        assertEquals(140, below.height);
        var above = CompletionLayout.place(10, 20, 320, 280, 310, 260, 24, 180, 140, 6, 40);
        assertEquals(140, above.x);
        assertEquals(90, above.y);
        assertEquals(140, above.height);
    }

    @Test public void clippedRowsRemainScrollableButOffscreenCaretIsRejected() {
        var small = CompletionLayout.place(0, 0, 300, 150, 0, 64, 24, 240, 180, 6, 40);
        assertEquals(80, small.height);
        assertNull(CompletionLayout.place(0, 0, 300, 80, 0, 52, 24, 240, 180, 6, 40));
        assertNull(CompletionLayout.place(0, 0, 300, 500, 120, 530, 24, 240, 120, 6, 40));
        assertNull(CompletionLayout.place(0, 0, 300, 500, -3, 80, 24, 240, 120, 6, 40));
    }

    @Test public void narrowPaneAfterPinningKeepsThePopupInsideItsVisibleColumn() {
        var bounds = CompletionLayout.place(36, 28, 312, 415, 307, 365, 42, 268, 180, 6, 40);
        assertNotNull(bounds);
        assertEquals(44, bounds.x);
        assertEquals(137, bounds.y);
        assertNull(CompletionLayout.place(36, 28, 312, 415, 20, 365, 42, 268, 180, 6, 40));
        assertNull(CompletionLayout.place(36, 28, 312, 415, 307, 365, 42, 280, 180, 6, 40));
    }

    @Test public void matchesTheActiveArgumentByIndexAndExactType() {
        String label = "copy(int[], int[], long...)";
        assertEquals(label.lastIndexOf("int"), CompletionLayout.activeStart(label, 2, "int[]"));
        assertEquals(label.indexOf("long"), CompletionLayout.activeStart(label, 3, "long..."));
        assertEquals(-1, CompletionLayout.activeStart(label, 1, "int"));
        assertEquals(-1, CompletionLayout.activeStart(label, 4, "long..."));
        assertEquals(-1, CompletionLayout.activeStart("getName()", 0, ""));
    }
}
