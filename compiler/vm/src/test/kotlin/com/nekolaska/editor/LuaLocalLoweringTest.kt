package com.nekolaska.editor

import com.nekolaska.editor.LuaLocalLowering.Status
import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.language.LuaLexer
import org.junit.Assert.*
import org.junit.Test

class LuaLocalLoweringTest {
    @Test fun applicationGrammarDoesNotDependOnComments() {
        val body = "local x: Int? = nil\nreturn x ?? 7"
        for (prefix in listOf("", "-- 普通注释\n", "--!nelua\r\n")) {
            val source = prefix + body
            assertEquals(Status.OK, LuaLocalLowering.check(source, Dialect.APPLICATION).status)
            assertEquals(Status.OK, LuaLocalLowering.lower(source, Dialect.APPLICATION).status)
        }
    }

    @Test fun applicationFailuresKeepOriginalUtf16Anchors() {
        for ((expression, anchor, reason) in listOf(
            Triple("missing = 1", "missing", "missing"),
            Triple("return require(key)", "require", "静态模块名"),
            Triple("function global() end", "global", "local function"),
            Triple("return function() return ... end", "...", "可变参数")
        )) {
            val source = "-- 😀\r\n$expression"
            val result = LuaLocalLowering.lower(source, Dialect.APPLICATION)
            assertEquals(expression, Status.UNSUPPORTED, result.status)
            val issue = requireNotNull(result.issue)
            assertEquals(source.indexOf(anchor), issue.offset)
            assertTrue(issue.message, reason in issue.message)
            assertNull(result.code)
        }
    }

    @Test fun strictInputAndBindingMustBothSucceed() {
        for (source in listOf(
            "x += 1", "do local x = 1 end x += 1", "obj()[key()] += rhs()",
            "local x = 1 x.y += 2", "local x = 1 x[1] += 2", "local: x x += 2",
            "local x = 1 x += 2, 3", "local x = 1 x *= 2", "local _ENV = 1 _ENV += 2",
            "local x = 1 x += a && b", "local x = 1 x += foo()", "local f(x) return x end",
            "local x=1 x += unknown", "local x=x x+=1", "local x=1 x + = 2",
            "local x = 1 x += 2 return x; x += 3", "local x <const> = 1 x += 1"
        )) {
            val result = LuaLocalLowering.lower(source)
            assertNotEquals(source, Status.OK, result.status)
            assertNull(source, result.code)
            assertNull(result.originalLine(1))
            assertNull(result.originalOffset(0))
        }
        assertEquals(Status.REJECTED, LuaLocalLowering.lower("local x = 1 x += (2").status)
        assertEquals(Status.LIMIT, LuaLocalLowering.lower(";".repeat(12001)).status)
        assertEquals(Status.LIMIT, LuaLocalLowering.lower(" ".repeat(131073)).status)
    }

    @Test fun preserveScopePrecedenceAndTrivia() {
        val source = "local x = 1 do local x = 4 x += 2 - 3 end x+=2*4 return x"
        val result = LuaLocalLowering.lower(source)
        assertEquals("local x = 1 do local x = 4 x = x + (2 - 3) end x= x +(2*4) return x", result.code)
        assertEquals(result.code, LuaLocalLowering.lower(checkNotNull(result.code)).code)
        val comment = "local x = 1 x -- +=\n += -- hi\n 2 -- tail"
        assertEquals("local x = 1 x -- +=\n = x + -- hi\n (2) -- tail", LuaLocalLowering.lower(comment).code)
    }

    @Test fun standardPassesTextIntactEvenWhenTheLegacyGrammarWouldRewriteOrRejectIt() {
        val source = "local continue=1\nreturn continue"
        val standard = LuaLocalLowering.lower(source, Dialect.STANDARD)
        assertSame(source, standard.code)
        assertEquals(source.length, standard.originalOffset(source.length))
        assertNull(standard.originalOffset(-1))
        assertEquals(2, standard.originalLine(2))
        assertNull(standard.originalLine(3))
        assertNull(LuaLocalLowering.lower(source, Dialect.LOCAL_PLUS).code)
        val plus = "local n=1 n+=2"
        assertSame(plus, LuaLocalLowering.lower(plus, Dialect.STANDARD).code)
        assertEquals("local n=1 n= n +(2)", LuaLocalLowering.lower(plus, Dialect.LOCAL_PLUS).code)
    }

    @Test fun byteLimitsApplyToUtf8InputAndGeneratedText() {
        for (dialect in Dialect.values()) {
            assertEquals(Status.REJECTED, LuaLocalLowering.lower("\u001bLua", dialect).status)
            for (bad in listOf("--\u0000", "--\ud800")) {
                assertEquals(Status.UNSUPPORTED, LuaLocalLowering.lower(bad, dialect).status)
            }
            val exact = "--" + "中".repeat(LuaLexer.MAX_BYTES / 3)
            assertEquals(LuaLexer.MAX_BYTES, exact.toByteArray().size)
            assertEquals(Status.OK, LuaLocalLowering.lower(exact, dialect).status)
            assertEquals(Status.LIMIT, LuaLocalLowering.lower(exact + "x", dialect).status)
        }
        val source = "local x=1 x+=2 --".padEnd(LuaLexer.MAX_BYTES)
        assertEquals(Status.LIMIT, LuaLocalLowering.lower(source).status)
    }

    @Test fun generatedPositionsAreUtf16AndLineOnlyReportsStayLineOnly() {
        val source = "-- 中文😃\r\nlocal count = nil\r\ncount += 1"
        val result = LuaLocalLowering.lower(source)
        val code = checkNotNull(result.code)
        assertEquals("-- 中文😃\r\nlocal count = nil\r\ncount = count + (1)", code)
        for (i in 0 until source.indexOf("+=")) assertEquals(i, result.originalOffset(i))
        assertEquals(source.lastIndexOf("count"), result.originalOffset(code.lastIndexOf("count")))
        assertEquals(source.indexOf("+="), result.originalOffset(code.indexOf('+')))
        assertEquals(source.indexOf('1'), result.originalOffset(code.indexOf('1')))
        assertEquals(source.length, result.originalOffset(code.length))
        assertNull(result.originalOffset(code.length + 1))
        assertEquals(3, result.originalLine(3))
        assertNull(result.originalLine(4))
        assertNull(result.originalLine(0))
    }
}
