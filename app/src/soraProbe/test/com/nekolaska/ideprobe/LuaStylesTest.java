package com.nekolaska.ideprobe;

import org.junit.Test;

import io.github.rosemoe.sora.lang.styling.Span;
import io.github.rosemoe.sora.lang.styling.Spans;
import io.github.rosemoe.sora.lang.styling.TextStyle;

import static io.github.rosemoe.sora.widget.schemes.EditorColorScheme.*;
import static org.junit.Assert.*;

public class LuaStylesTest {
    private int color(Spans spans, int row, int col) {
        int previous = -1, color = 0;
        for (Span span : spans.read().getSpansOnLine(row)) {
            assertTrue(span.getColumn() > previous);
            previous = span.getColumn();
            if (previous <= col) color = TextStyle.getForegroundColorId(span.getStyle());
        }
        return color;
    }

    @Test public void luaBindingsKeepColorsAcrossCrLfWithoutChangingAlyOrMembers() {
        String text = "local x=global\r\nlocal f=function() return x end\r\nreturn x.member";
        Spans spans = LuaStyles.build("lua", text, () -> false).getSpans();
        assertEquals(LuaStyles.LOCAL_NAME, color(spans, 0, 6));
        assertEquals(LuaStyles.GLOBAL_NAME, color(spans, 0, 8));
        assertEquals(LuaStyles.UPVALUE_NAME, color(spans, 1, 26));
        assertEquals(LuaStyles.LOCAL_NAME, color(spans, 2, 7));
        assertEquals(TEXT_NORMAL, color(spans, 2, 9));
        assertEquals(TEXT_NORMAL, color(LuaStyles.build("aly", text, () -> false).getSpans(), 0, 6));
    }

    @Test public void referencesFollowBindingsAcrossClosuresAndExcludeKeysAndShadows() {
        String source = "-- 😀\r\nlocal x = 1\ndo local x = x; print(x) end\n" +
                "local f = function() return x end\nx = f()\nreturn {x=x, value=obj.x}";
        var tokens = FileHighlight.scan("lua", source, () -> false);
        int start = source.indexOf("x = 1"), shadow = source.indexOf("x = x");
        assertEquals(start, LuaStyles.bindingAt(tokens, start, start + 1));
        assertEquals(start, LuaStyles.bindingAt(tokens, shadow + 4, shadow + 4));
        assertEquals(shadow, LuaStyles.bindingAt(tokens, source.indexOf("x)"), source.indexOf("x)")));
        int captured = source.indexOf("x end");
        assertEquals(start, LuaStyles.bindingAt(tokens, captured + 1, captured + 1));
        assertEquals(-1, LuaStyles.bindingAt(tokens, start, start + 3));
        assertEquals(-1, LuaStyles.bindingAt(tokens, source.lastIndexOf('x'), source.lastIndexOf('x')));
        assertEquals(-1, LuaStyles.bindingAt(tokens, source.indexOf("x=x"), source.indexOf("x=x")));
        assertEquals(source.indexOf("f ="), LuaStyles.bindingAt(tokens, source.indexOf("f()"), source.indexOf("f()")));
        var spans = LuaStyles.render(source, tokens, start, () -> false).getSpans();
        assertEquals(LuaStyles.UPVALUE_NAME, color(spans, 3, 28));
        int hits = 0;
        for (int i = 0; i < spans.getLineCount(); i++) {
            for (var span : spans.read().getSpansOnLine(i)) {
                if (TextStyle.getBackgroundColorId(span.getStyle()) == LuaStyles.REFERENCE) hits++;
            }
        }
        assertEquals(5, hits);
        assertEquals(-1, LuaStyles.bindingAt(FileHighlight.scan("aly", source, () -> false), start, start));
        assertNull(LuaStyles.render(source, tokens, start, () -> true));
    }

    @Test public void dataStylesCannotLeakIntoPlainText() {
        String text = "{\r\n\"😀\":true,\n\"n\":42}";
        Spans spans = LuaStyles.build("json", text, () -> false).getSpans();
        assertEquals(FUNCTION_NAME, color(spans, 1, 0));
        assertEquals(KEYWORD, color(spans, 1, 5));
        assertEquals(ATTRIBUTE_VALUE, color(spans, 2, 4));
        assertNull(LuaStyles.build("", text, () -> false));
    }

    @Test public void mapsUtf16ColumnsAndMixedLineSeparators() {
        String text = "local x='😀'..42\r\n--[=[long\rkeep\n]=] return x\n";
        Spans spans = LuaStyles.build(text, () -> false).getSpans();
        assertEquals(5, spans.getLineCount());
        assertEquals(KEYWORD, color(spans, 0, 0));
        assertEquals(TEXT_NORMAL, color(spans, 0, 5));
        assertEquals(LITERAL, color(spans, 0, 11));
        assertEquals(OPERATOR, color(spans, 0, 12));
        assertEquals(ATTRIBUTE_VALUE, color(spans, 0, 14));
        assertEquals(COMMENT, color(spans, 1, 0));
        assertEquals(COMMENT, color(spans, 2, 2));
        assertEquals(COMMENT, color(spans, 3, 2));
        assertEquals(TEXT_NORMAL, color(spans, 3, 3));
        assertEquals(KEYWORD, color(spans, 3, 4));
        assertEquals(TEXT_NORMAL, color(spans, 4, 0));
    }

    @Test public void unfinishedStringKeepsItsStyleAndCancellationDropsTheResult() {
        String text = "return [==[a\r\n-- unfinished";
        assertEquals(LITERAL, color(LuaStyles.build(text, () -> false).getSpans(), 1, 0));
        assertNull(LuaStyles.build(text, () -> true));
    }
}
