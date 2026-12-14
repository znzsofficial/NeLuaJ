package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight.Kind;
import com.nekolaska.editor.LuaHighlight.Token;

import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.nekolaska.editor.LuaHighlight.Kind.*;
import static org.junit.Assert.*;

public class CodeHighlightTest {
    private static void token(String ext, String text, String part, Kind expected) {
        int index = text.indexOf(part);
        assertTrue(index >= 0);
        List<Token> spans = FileHighlight.scan(ext, text, () -> false);
        for (Token t : spans) {
            if (t.getStart() <= index && t.getEnd() > index) {
                assertEquals(part, expected, t.getKind());
                assertEquals(index, t.getStart());
                assertEquals(index + part.length(), t.getEnd());
                return;
            }
        }
        assertNull(part, expected);
    }

    @Test public void javaQuotesAreOpaqueAndOrdinaryStringsRecoverAtNewline() {
        String url = "\"https://host/😀\\\"/*not*/\"";
        String text = "class 中文 {\r\n  String s = " + url + "; // 后缀\r\"bad\nreturn 调用 (0x2a); }";
        token("java", text, url, STRING);
        token("java", text, "// 后缀", COMMENT);
        token("java", text, "\"bad", STRING);
        token("java", text, "return", KEYWORD);
        token("java", text, "调用", FUNCTION);
        token("java", text, "0x2a", NUMBER);
        token("java", "publicly", "public", null);
        token("java", "𝒜return", "return", null);
    }

    @Test public void kotlinAndGradleDialectsKeepMultilineLiterals() {
        String raw = "\"\"\"a\r\n// b\n\"\"\"";
        String comment = "/* 文 /* inner */ end */";
        for (String ext : new String[]{"kt", "kts"}) {
            String text = "val s = " + raw + comment + "fun f() = 1..2";
            token(ext, text, raw, STRING);
            token(ext, text, comment, COMMENT);
            token(ext, text, "fun", KEYWORD);
            token(ext, text, "1", NUMBER);
        }
        for (String ext : new String[]{"gradle", "groovy"}) {
            String text = "def path = '''a\r\n//x'''; implementation('lib:1')";
            token(ext, text, "def", KEYWORD);
            token(ext, text, "'''a\r\n//x'''", STRING);
            token(ext, text, "implementation", FUNCTION);
        }
    }

    @Test public void javascriptTemplatesAreOpaqueAndTypeScriptHasItsOwnKeywords() {
        String template = "`a\\`\r\n${x /* y */}`";
        String text = "const s = " + template + "; let n = 2.5e-3; /*unfinished";
        for (String ext : new String[]{"js", "ts"}) {
            token(ext, text, "const", KEYWORD);
            token(ext, text, template, STRING);
            token(ext, text, "2.5e-3", NUMBER);
            token(ext, text, "/*unfinished", COMMENT);
        }
        token("ts", "interface I {}", "interface", KEYWORD);
        token("js", "const type = 1", "type", null);
    }

    @Test public void headersAndCssUseDifferentCommentAndHashRules() {
        for (String ext : new String[]{"c", "h", "cpp", "hpp"}) {
            String text = "#include <lib.h>\r\nstatic int n = 12; // C";
            token(ext, text, "#include", KEYWORD);
            token(ext, text, "static", KEYWORD);
            token(ext, text, "// C", COMMENT);
        }
        String text = "@media screen { .a { background-image: url(https://a.b); color: #ff00aa; /* ok */ } }";
        token("css", text, "@media", KEYWORD);
        token("css", text, "background-image", KEYWORD);
        token("css", text, "url", FUNCTION);
        token("css", text, "#ff00aa", NUMBER);
        token("css", text, "/* ok */", COMMENT);
    }

    @Test public void cancellationDropsPartialTokensEvenInsideOneLongLiteral() {
        AtomicInteger polls = new AtomicInteger();
        String text = "function run() { return `" + "a".repeat(50_000);
        assertTrue(FileHighlight.scan("js", text, () -> polls.incrementAndGet() > 8).isEmpty());
        assertTrue(polls.get() > 8);
    }
}
