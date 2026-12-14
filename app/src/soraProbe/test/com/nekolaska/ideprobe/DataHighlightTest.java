package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaHighlight;
import org.junit.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.nekolaska.editor.LuaHighlight.Kind.*;
import static org.junit.Assert.*;

public class DataHighlightTest {
    private String source;
    private List<LuaHighlight.Token> tokens;

    private void scan(String ext, String text) {
        source = text;
        tokens = FileHighlight.scan(ext, source, () -> false);
        int end = 0;
        for (var token : tokens) {
            assertTrue(token.getStart() >= end);
            end = token.getEnd();
            assertTrue(end > token.getStart() && end <= text.length());
        }
    }

    private void expect(String part, LuaHighlight.Kind kind) {
        int start = source.indexOf(part);
        assertTrue(start >= 0);
        assertTrue(tokens.toString(), tokens.contains(new LuaHighlight.Token(start, start + part.length(), kind)));
    }

    @Test public void jsonDistinguishesKeysEscapesAndWholeLiterals() {
        scan("json", "{\"😀中文\" \r\n : \"https://x/\\\"//\", \"n\":-1.2E+3, \"ok\":[true, null, falsehood, 12oops]}");
        expect("\"😀中文\"", FUNCTION);
        expect("\"https://x/\\\"//\"", STRING);
        expect("-1.2E+3", NUMBER);
        expect("true", KEYWORD);
        expect("null", KEYWORD);
        assertFalse(tokens.stream().anyMatch(t -> t.getKind() == COMMENT
                || t.getStart() >= source.indexOf("falsehood") && (t.getKind() == NUMBER || t.getKind() == KEYWORD)));
    }

    @Test public void commentsAreOptInAndIncompleteQuotesRecoverAtNewline() {
        String text = "// note\r/* a\nb */ \"incomplete\r\n\"name\": false /* unfinished";
        scan("jsonc", text);
        expect("// note", COMMENT);
        expect("/* a\nb */", COMMENT);
        expect("\"incomplete", STRING);
        expect("\"name\"", FUNCTION);
        expect("false", KEYWORD);
        expect("/* unfinished", COMMENT);
        scan("json", text);
        assertFalse(tokens.stream().anyMatch(t -> t.getKind() == COMMENT));
    }

    @Test public void propertiesKeepEscapedSeparatorsAndContinuedValues() {
        scan("properties", "  ! note\r\nkey\\:with\\ space : https://x/#a\\\n  #continued\r# end");
        expect("! note", COMMENT);
        expect("key\\:with\\ space", FUNCTION);
        expect("https://x/#a\\", STRING);
        expect("#continued", STRING);
        expect("# end", COMMENT);
    }

    @Test public void sectionsAndCommentsRespectQuotes() {
        for (String ext : new String[]{"ini", "cfg"}) {
            scan(ext, "[settings] ; note\nurl = \"https://x/#b;c\" # tail\nactive=true\norigin=https://x/?a=2#tab");
            expect("[settings]", FUNCTION);
            expect("; note", COMMENT);
            expect("\"https://x/#b;c\"", STRING);
            expect("# tail", COMMENT);
            expect("true", KEYWORD);
            expect("https://x/?a=2#tab", STRING);
        }
        scan("toml", "[versions]\nlibrary = { group = 'a#b', count = 42 } # note");
        expect("[versions]", FUNCTION);
        expect("library", FUNCTION);
        expect("group", FUNCTION);
        expect("'a#b'", STRING);
        expect("42", NUMBER);
        expect("# note", COMMENT);
    }

    @Test public void yamlUrlsAndQuotedScalarsDoNotStartComments() {
        for (String ext : new String[]{"yaml", "yml"}) {
            scan(ext, "- url: https://x/#b # note\r\n  '显示名': 'it''s #ok'\n  enabled: false\n  size: -15");
            expect("url", FUNCTION);
            expect("https://x/#b", STRING);
            expect("# note", COMMENT);
            expect("'显示名'", FUNCTION);
            expect("'it''s #ok'", STRING);
            expect("false", KEYWORD);
            expect("-15", NUMBER);
        }
    }

    @Test public void cancellationInsideLongInputsDiscardsAllStyles() {
        for (String ext : new String[]{"jsonc", "properties", "yaml", "ini", "toml"}) {
            AtomicInteger checks = new AtomicInteger();
            String text = "\"key\": \"" + "a".repeat(90_000);
            assertTrue(FileHighlight.scan(ext, text, () -> checks.incrementAndGet() >= 8).isEmpty());
            assertTrue(checks.get() >= 8);
        }
    }
}
