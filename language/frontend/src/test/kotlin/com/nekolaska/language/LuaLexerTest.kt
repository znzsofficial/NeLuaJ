package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class LuaLexerTest {
    @Test fun sourcePositionsAndComments() {
        val source = "\uFEFF#!lua\r\n-- 😃\n\rlocal s='中😃'; s+=2 --[=[end]=]\rreturn s"
        val tokens = LuaLexer.tokenize(source)
        assertEquals(listOf("local", "s", "=", "'中😃'", ";", "s", "+", "=", "2", "return", "s"),
            tokens.map { it.text })
        for (t in tokens) assertEquals(t.text, source.substring(t.start, t.end))
        assertEquals(3, tokens.first().line)
        assertEquals("中😃", tokens[3].literal)
        assertEquals(14, tokens[4].column)
        assertEquals(4, tokens.last().line)
        assertEquals(source.length, tokens.last().end)
    }

    @Test fun hexadecimalDigitsDoNotConsumeAnArithmeticSign() {
        assertEquals(listOf("0xFe", "+", "2", "0XEE", "-", "1", "1e-2", "0x1.fp+3"),
            LuaLexer.tokenize("0xFe+2 0XEE-1 1e-2 0x1.fp+3").map { it.text })
    }

    @Test fun literalAndOperatorBoundaries() {
        val tokens = LuaLexer.tokenize("[=[\r\nok\na]=] 0x2A .5 2..3 ... == -> => :: '\\n' '\\x01'")
        assertEquals("ok\na", tokens[0].literal)
        assertEquals(42.0, tokens[1].literal)
        assertEquals(0.5, tokens[2].literal)
        assertEquals(listOf("2", "..", "3", "...", "==", "->", "=>", "::"),
            tokens.subList(3, 11).map { it.text })
        assertEquals("\n", tokens[11].literal)
        assertNull(tokens[12].literal)
    }

    @Test fun malformedInputPreservesTheFaultLocation() {
        val source = "-- 😃\r\n--[==[abc"
        val error = assertThrows(LuaLexer.Unterminated::class.java) { LuaLexer.tokenize(source) }
        assertEquals(source.indexOf('['), error.offset)
        assertEquals(2, error.row)
        assertEquals("]==]", error.delimiter)
        assertThrows(LuaLexer.Unterminated::class.java) { LuaLexer.tokenize("a='") }
        for (s in listOf("a\u00a0b", "-- \uD800", "\"\u0000\"")) {
            assertThrows(LuaLexer.Unsupported::class.java) { LuaLexer.tokenize(s) }
        }
    }

    @Test fun budgetsCountBytesAndTokensIndependently() {
        val full = ";".repeat(LuaToken.MAX_TOKENS)
        assertEquals(LuaToken.MAX_TOKENS, LuaLexer.tokenize("$full -- trailing").size)
        assertThrows(LuaLexer.LimitExceeded::class.java) { LuaLexer.tokenize("$full;") }
        val comment = "--" + "é".repeat((LuaLexer.MAX_BYTES - 2) / 2)
        assertTrue(LuaLexer.tokenize(comment).isEmpty())
        assertThrows(LuaLexer.LimitExceeded::class.java) { LuaLexer.tokenize("$comment ") }
    }
}
