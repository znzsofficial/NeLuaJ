package com.nekolaska.ideprobe;

import org.junit.Test;

import io.github.rosemoe.sora.lang.styling.Styles;

import static org.junit.Assert.*;

public class WorkbenchStructureTest {
    private WorkbenchStructure scan(String source) {
        return WorkbenchStructure.scan(source, FileHighlight.scan("lua", source, () -> false), 4, () -> false);
    }

    @Test public void utf16PairsRespectOpaqueSpansAndEitherCaretEdge() {
        String text = "-- 😀 (\r\nf( { x = ')' }, t[1], [=[ ) ]=] )";
        var result = scan(text);
        int left = text.indexOf("f(") + 1, right = text.lastIndexOf(')');
        assertEquals(right, result.pairAt(left).rightIndex);
        assertEquals(left, result.pairAt(right + 1).leftIndex);
        assertEquals(text.indexOf(']'), result.pairAt(text.indexOf("[1") + 1).rightIndex);
        assertNull(result.pairAt(text.indexOf('(')));
        assertNull(result.pairAt(text.indexOf(')')));
        assertNull(result.pairAt(text.indexOf(") ]=")));
    }

    @Test public void malformedPairsRecoverAndCancellationDiscardsPartialWork() {
        String text = "([)]  f()";
        var result = scan(text);
        assertNull(result.pairAt(0));
        assertEquals(text.length() - 1, result.pairAt(text.length()).rightIndex);
        var tokens = FileHighlight.scan("lua", text, () -> false);
        assertSame(WorkbenchStructure.EMPTY, WorkbenchStructure.scan(text, tokens, 4, () -> true));
    }

    @Test public void nestedIndentGuidesSurviveBlankRowsAndCaretRenders() {
        var result = scan("do\r\n\tif ok then\r\n\r\n\t\tf()\r\n\tend\r\nend");
        var first = new Styles();
        var second = new Styles();
        result.applyTo(first);
        result.applyTo(second);
        assertTrue(first.isIndentCountMode());
        assertEquals(2, first.blocks.size());
        var inner = first.blocks.get(0);
        assertEquals(1, inner.startLine);
        assertEquals(3, inner.endLine);
        assertEquals(4, inner.startColumn);
        assertTrue(inner.toBottomOfEndLine);
        assertEquals(4, first.blocks.get(1).endLine);
        inner.clear();
        assertEquals(4, second.blocks.get(0).startColumn);
    }
}
