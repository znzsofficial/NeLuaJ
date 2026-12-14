package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight.Token;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.*;

public class MarkupHighlightTest {
    private String spans(String ext, String text) {
        List<Token> tokens = FileHighlight.scan(ext, text, () -> false);
        var result = new StringBuilder();
        int pos = 0;
        for (Token token : tokens) {
            assertTrue(pos <= token.getStart());
            assertTrue(token.getStart() < token.getEnd());
            pos = token.getEnd();
            if (result.length() > 0) result.append('|');
            result.append(token.getKind()).append(':').append(text, token.getStart(), pos);
        }
        return result.toString();
    }

    @Test public void xmlNamesQuotesAndOpaqueSections() {
        String text = "😀 <视图 android:id='@id/a'\r\n  v=\"a > b\">&amp; &#x4E2D; AT&T\r"
                + "<!-- <fake/> -->\n<![CDATA[<b>&amp;]]></视图>";
        assertEquals("KEYWORD:视图|FUNCTION:android:id|STRING:'@id/a'|FUNCTION:v|STRING:\"a > b\""
                + "|NUMBER:&amp;|NUMBER:&#x4E2D;|COMMENT:<!-- <fake/> -->|STRING:<![CDATA[<b>&amp;]]>|KEYWORD:视图",
                spans("xml", text));
        assertEquals("KEYWORD:svg|FUNCTION:d|STRING:'unfinished\r\n<foo>", spans("svg", "<svg d='unfinished\r\n<foo>"));
        assertEquals("COMMENT:<!-- unfinished", spans("xml", "<!-- unfinished"));
        String doctype = "<!DOCTYPE x [<!ENTITY q SYSTEM 'file:///ignored'>]>";
        assertEquals("KEYWORD:xml|FUNCTION:version|STRING:'1.0'|COMMENT:" + doctype + "|KEYWORD:x|NUMBER:&q;|KEYWORD:x",
                spans("xml", "<?xml version='1.0'?>" + doctype + "<x>&q;</x>"));
        assertTrue(spans("xml", "a < b && b > c").isEmpty());
    }

    @Test public void htmlIgnoresEmbeddedScriptAndDeclarationContents() {
        String text = "<!DOCTYPE html><ScRipt async>a <b; '<i>'</script><a href=https://x/y>";
        for (String ext : new String[]{"htm", "html"}) {
            assertEquals("COMMENT:<!DOCTYPE html>|KEYWORD:ScRipt|FUNCTION:async|KEYWORD:script"
                    + "|KEYWORD:a|FUNCTION:href|STRING:https://x/y", spans(ext, text));
        }
    }

    @Test public void markdownKeepsFenceLengthAndTypeAcrossMixedNewlines() {
        String text = " # 标题 😀\r\n````lua\r# hidden\n```\n~~~\n````\n- `x` [link](https://x)\r> 中文\n#no";
        for (String ext : new String[]{"md", "markdown"}) {
            assertEquals("KEYWORD:# 标题 😀|STRING:````lua|STRING:# hidden|STRING:```|STRING:~~~|STRING:````"
                    + "|OPERATOR:-|STRING:`x`|FUNCTION:https://x|OPERATOR:>", spans(ext, text));
        }
        assertEquals("STRING:~~~|STRING:# unfinished", spans("md", "~~~\n\n# unfinished"));
        assertEquals("OPERATOR:1.|FUNCTION:doc(1)", spans("md", "1. [help](doc(1)) plain](oops)"));
        assertTrue(spans("md", "plain \\`escaped\\`").isEmpty());
    }

    @Test public void cancelledLongTokensDropEarlierStyles() {
        for (String ext : new String[]{"xml", "md"}) {
            int[] checks = {0};
            String text = (ext.equals("md") ? "# head\n~~~\n" : "<v><!--") + "x".repeat(64000);
            assertTrue(FileHighlight.scan(ext, text, () -> ++checks[0] >= 8).isEmpty());
            assertTrue(checks[0] >= 8);
        }
    }
}
