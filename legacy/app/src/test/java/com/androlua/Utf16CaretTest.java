package com.androlua;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class Utf16CaretTest {
    @Test public void shiftLeftAndShiftRightReplaceTheWholeEmoji() {
        String line = "-- 中文 😀";
        int end = line.length();
        int start = Utf16Caret.boundary(line, end - 1, false);
        assertEquals("-- 中文 5", line.substring(0, start) + "5");
        assertEquals(end, Utf16Caret.boundary(line, start + 1, true));
    }

    @Test public void adjacentPairsStaySeparate() {
        String text = "𠀀😀";
        assertEquals(0, Utf16Caret.boundary(text, 1, false));
        assertEquals(2, Utf16Caret.boundary(text, 1, true));
        assertEquals(2, Utf16Caret.boundary(text, 2, false));
        assertEquals(2, Utf16Caret.boundary(text, 2, true));
        assertEquals(2, Utf16Caret.boundary(text, 3, false));
        assertEquals(4, Utf16Caret.boundary(text, 3, true));
    }

    @Test public void ordinaryPositionsAndIsolatedSurrogatesAreUnchanged() {
        for (String text : new String[]{"", "a中\n", "\ud83dX\ude00", "\ude00\ud83d"}) {
            for (int i = 0; i <= text.length(); i++) {
                assertEquals(i, Utf16Caret.boundary(text, i, true));
                assertEquals(i, Utf16Caret.boundary(text, i, false));
            }
        }
    }
}
