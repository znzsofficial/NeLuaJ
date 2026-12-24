package com.androlua;

import com.myopicmobile.textwarrior.common.Document;
import com.myopicmobile.textwarrior.common.DocumentProvider;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public class TextWarriorViewportTest {
    // Three source lines. The first occupies four visual rows, the others one each.
    private final DocumentProvider wrapped = new DocumentProvider((Document) null) {
        @Override public int getRowOffset(int row) { return row * 10; }
        @Override public int findLineNumber(int offset) { return Math.max(0, offset / 10 - 3); }
        @Override public int getLineOffset(int line) { return line == 0 ? 0 : (line + 3) * 10; }
        @Override public int findRowNumber(int offset) { return offset / 10; }
    };

    @Test public void viewportCenterUsesTheMiddleVisualRowInsteadOfAveragingLines() {
        MinimapViewport.Range r = TextWarriorViewport.range(wrapped, 6, 3, 0, 60, 10f);
        assertEquals(0, r.first);
        assertEquals(2, r.last);
        assertEquals(0.5f, r.center, 0f);
    }

    @Test public void bottomEdgeExcludesTheNextRowUntilItIsVisible() {
        MinimapViewport.Range exact = TextWarriorViewport.range(wrapped, 6, 3, 20, 20, 10f);
        assertEquals(0, exact.first);
        assertEquals(0, exact.last);
        MinimapViewport.Range partial = TextWarriorViewport.range(wrapped, 6, 3, 21, 20, 10f);
        assertEquals(0, partial.first);
        assertEquals(1, partial.last);
    }

    @Test public void draggingInterpolatesBetweenWrappedLineCentersAndClampsScroll() {
        assertEquals(10, TextWarriorViewport.targetY(wrapped, 6, 3, 0.5f, 20, 10f));
        assertEquals(23, TextWarriorViewport.targetY(wrapped, 6, 3, 1f, 20, 10f));
        assertEquals(35, TextWarriorViewport.targetY(wrapped, 6, 3, 1.5f, 20, 10f));
        assertEquals(40, TextWarriorViewport.targetY(wrapped, 6, 3, 99f, 20, 10f));
        assertEquals(0, TextWarriorViewport.targetY(wrapped, 6, 3, 1.5f, 100, 10f));
    }

    @Test public void fallbackWithoutLayoutHandlesLongFilesAndOverscroll() {
        MinimapViewport.Range r = TextWarriorViewport.range(null, 100000, 100000, 999985, 30, 10f);
        assertEquals(99998, r.first);
        assertEquals(99999, r.last);
        assertEquals(99999.5f, r.center, 0f);
        assertEquals(0, TextWarriorViewport.range(null, 1, 1, -10, 1, 10f).first);
        assertNull(TextWarriorViewport.range(null, 1, 1, 0, 0, 0f));
    }
}
