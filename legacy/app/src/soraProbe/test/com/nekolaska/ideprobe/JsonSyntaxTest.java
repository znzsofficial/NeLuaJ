package com.nekolaska.ideprobe;

import com.nekolaska.editor.LuaSyntax;
import com.nekolaska.config.JsonSyntax;

import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public class JsonSyntaxTest {
    private static JsonSyntax.Result check(String source) {
        return JsonSyntax.check(source, () -> false, LuaSyntax.MAX_BYTES, false);
    }

    private static void valid(String source) {
        var result = check(source);
        assertNotNull(result);
        assertEquals(0, result.line);
        assertEquals(0, result.start);
        assertEquals(0, result.end);
        assertEquals("", result.message);
    }

    @Test public void acceptsBomContainersAndRootScalars() {
        valid("\uFEFF {\t\"😀中文\" : [ true, false, null, -0, 1.02e-3, 12E+4, {}, [] ],\r\n\"x\": \"//\" }\n");
        valid("\"\\\"\\\\\\/\\b\\f\\n\\r\\t\\u4e2D\\uD83D\\uDE00\"");
        valid(" null ");
        valid("42");
        valid("true");
    }

    @Test public void rejectsJsoncExtensionsMalformedScalarsAndIncompleteInput() {
        for (String source : new String[]{"", " \r\n", "\uFEFF", " \uFEFF1", "true false", "[1,]", "[,1]",
                "{\"x\":1,}", "{x:2}", "{\"x\" 2}", "{\"x\":}", "[1 2]", "[}", "// hi\n{}", "[/* hi */]",
                "'a'", "\"bad\nstring\"", "\"\u0000\"", "\"\\x41\"", "\"\\u00AF", "\"\\u3P45\"",
                "\"\\", "True", "nULl", "NaN", "-Infinity", "00", "-01", "+1", ".2", "1.", "-",
                "1e", "1e+", "1e-4.2", "1_000", "١", "\u00a0null"}) {
            var error = check(source);
            assertNotNull(source, error);
            assertTrue(source, error.line > 0 && !error.message.isEmpty());
            assertTrue(error.start >= 0 && error.start <= error.end && error.end <= source.length());
        }
    }

    @Test public void keepsFirstErrorAndUtf16IntervalsAcrossMixedLineBreaks() {
        String text = "[\r\n\"猫😀\",\rnull,\n😀, broken]";
        var error = check(text);
        assertEquals(4, error.line);
        assertEquals(text.lastIndexOf("😀"), error.start);
        assertEquals("😀", text.substring(error.start, error.end));
        String trailing = "{\"n\":1,\r\n}";
        error = check(trailing);
        assertEquals(2, error.line);
        assertEquals("}", trailing.substring(error.start, error.end));
    }

    @Test public void eofKeepsReportedLineAndUsesLastVisibleCodePoint() {
        String text = "[null,\r\n  ";
        var error = check(text);
        assertEquals(2, error.line);
        assertEquals(",", text.substring(error.start, error.end));
        text = "\"unfinished 😀";
        error = check(text);
        assertEquals("😀", text.substring(error.start, error.end));
        assertEquals(0, check("").end);
    }

    @Test public void byteDepthAndEncodingLimitsAreUnavailableEvenWithAnEarlyError() {
        String full = "\"" + "😀".repeat(32767) + "ab\"";
        valid(full);
        assertNull(check(full + " "));
        assertNull(check("\uFEFF" + full));
        assertNull(check("!" + full));
        assertNull(check("x".repeat(131073)));
        assertNull(check("\"\uD800\""));
        assertNull(check(null));
        String nested = "[".repeat(64) + "]".repeat(64);
        valid(nested);
        assertNull(check("[" + nested + "]"));
    }

    @Test public void cancellationStopsInsideLargeStringsAndNumbers() {
        assertNull(JsonSyntax.check("{}", () -> true, LuaSyntax.MAX_BYTES, false));
        for (String text : new String[]{"\"" + "😀".repeat(10000) + "\"", "1".repeat(50_000)}) {
            AtomicInteger calls = new AtomicInteger();
            assertNull(JsonSyntax.check(text, () -> calls.incrementAndGet() >= 4, LuaSyntax.MAX_BYTES, false));
            assertTrue(calls.get() >= 4);
        }
    }
}
