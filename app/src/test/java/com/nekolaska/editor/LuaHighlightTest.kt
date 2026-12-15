package com.nekolaska.editor

import com.nekolaska.editor.LuaHighlight.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaHighlightTest {
    @Test fun modernBindingsRemainVisibleInsideInterpolationAndAsyncArrows() {
        val text = """--!nelua
            -- 😀
            local user: User? = nil
            local load = async x => $"name {user?.name ?? x}"
            return await load("guest")
        """.trimIndent()
        val tokens = LuaHighlight.scanWithScopes(text) { false }
        fun at(offset: Int) = tokens.single { offset in it.start until it.end }
        for (word in listOf("async", "await", "User"))
            assertEquals(word, Kind.KEYWORD, at(text.indexOf(word)).kind)
        for (op in listOf("=>", "?.", "??"))
            for (i in 0..1) assertEquals(Kind.OPERATOR, at(text.indexOf(op) + i).kind)
        assertEquals(Kind.STRING, at(text.indexOf("name")).kind)
        assertEquals(Kind.COMMENT, at(text.indexOf("😀")).kind)
        assertEquals(Kind.UPVALUE, at(text.lastIndexOf("user")).kind)
        assertEquals(text.indexOf("user"), at(text.lastIndexOf("user")).binding)
        assertEquals(text.indexOf("x"), at(text.lastIndexOf("x")).binding)
        assertTrue(tokens.zipWithNext().all { (a, b) -> a.end <= b.start })
    }

    @Test fun modernContextWordsAndIncompleteSnapshotsKeepLexicalColors() {
        val text = "--!nelua\nlocal async = 1 local await = async return await"
        val tokens = LuaHighlight.scanWithScopes(text) { false }
        assertEquals(4, tokens.count { it.kind == Kind.LOCAL })
        val partial = "--!nelua\nlocal x = 'text'\nreturn await func("
        assertTrue(LuaHighlight.scanWithScopes(partial) { false }.any { it.kind == Kind.STRING })
        assertTrue(LuaHighlight.scanWithScopes(text) { true }.isEmpty())
    }

    private fun tokens(text: String): List<Pair<String, Kind>> {
        var previous = 0
        return LuaHighlight.scan(text) { false }.map {
            assertTrue(it.start >= previous && it.start < it.end && it.end <= text.length)
            previous = it.end
            text.substring(it.start, it.end) to it.kind
        }
    }

    @Test fun exactUtf16RangesAndDialectKeywords() {
        val text = "-- 中文😀\r\nTasks.load (0xff)"
        val result = LuaHighlight.scan(text) { false }
        assertEquals(9, result[1].start)
        assertEquals(text.indexOf("load"), result[3].start)
        assertEquals(listOf("-- 中文😀" to Kind.COMMENT, "Tasks" to Kind.NAME, "." to Kind.OPERATOR,
            "load" to Kind.FUNCTION, "(" to Kind.OPERATOR, "0xff" to Kind.NUMBER, ")" to Kind.OPERATOR),
            tokens(text))
        val keywords = "? try catch finally switch case default lambda continue defer when"
        assertEquals(keywords.split(" ").map { it to Kind.KEYWORD }, tokens(keywords))
    }

    @Test fun commentsAndLiteralsKeepTheirOwnDelimiters() {
        val comment = "--[==[\r\n ? 'local' ]=] -- end\n]==]"
        val literal = "[=[😀 --[[try]]\n'if' ]=]"
        val short = "\"-- \\\" [=[end]=]\""
        assertEquals(listOf(comment to Kind.COMMENT, literal to Kind.STRING, short to Kind.STRING,
            "return" to Kind.KEYWORD), tokens("$comment $literal $short return"))
        assertEquals(listOf("#!/bin/lua" to Kind.COMMENT, "-- 'unclosed" to Kind.COMMENT,
            "42" to Kind.NUMBER), tokens("#!/bin/lua\r-- 'unclosed\r42"))
    }

    @Test fun recoverAfterUnclosedShortQuoteButKeepUnclosedLongText() {
        val long = "[=[unfinished ]] \r\nreturn 'end'"
        assertEquals(listOf(long to Kind.STRING), tokens(long))
        assertEquals(listOf("--$long" to Kind.COMMENT), tokens("--$long"))
        assertEquals(listOf("'unfinished" to Kind.STRING, "return" to Kind.KEYWORD),
            tokens("'unfinished\r\nreturn"))
        val continued = "'a\\\r\nb\\z \n c'"
        assertEquals(listOf(continued to Kind.STRING, "end" to Kind.KEYWORD), tokens("$continued end"))
        assertEquals(listOf("\"trailing\\" to Kind.STRING), tokens("\"trailing\\"))
    }

    @Test fun repeatedLongLiteralsAndArrayBracketsStayDistinct() {
        val body = "[[a]] [=[b]=] ".repeat(1_000)
        val result = tokens(body + "t[1]")
        assertEquals(2_004, result.size)
        assertEquals(listOf("t" to Kind.NAME, "[" to Kind.OPERATOR, "1" to Kind.NUMBER,
            "]" to Kind.OPERATOR), result.takeLast(4))
    }

    @Test fun cancellationAndLimitsNeverPublishPartialResults() {
        assertTrue(tokens("a".repeat(LuaHighlight.MAX_UNITS + 1)).isEmpty())
        assertTrue(tokens("x ".repeat(LuaHighlight.MAX_TOKENS + 1)).isEmpty())
        assertTrue(LuaHighlight.scan("local x") { true }.isEmpty())
        var checks = 0
        assertTrue(LuaHighlight.scan("local x = [=[" + "a".repeat(100_000)) { ++checks == 4 }.isEmpty())
        assertTrue(checks >= 4)
    }
}
