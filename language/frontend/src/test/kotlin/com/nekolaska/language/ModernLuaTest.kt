package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class ModernLuaTest {
    private fun valid(source: String): ModernLua.Result {
        val result = ModernLua.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.length, result.editorText.length)
        assertEquals(source.count { it == '\n' }, result.text.count { it == '\n' })
        assertNotNull(result.text, LuaAstParser.parse(LuaLexer.tokenize(result.text)))
        return result
    }

    @Test fun annotationsAreOptInAndPreserveComments() {
        val source = "-- 😀\r\nlocal a: -- type\n java.lang.String?, b: number = nil, 1\n" +
            "local function f(p: boolean) return p end"
        assertNull(LuaAstParser.parse(LuaLexer.tokenize(source)))
        val result = valid(source)
        assertEquals(listOf("java.lang.String?", "number", "boolean"), result.annotations.map { it.type })
        assertEquals(listOf("a", "b", "p"), result.annotations.map { it.name })
        assertEquals(source.indexOf("a:"), result.annotations.first().offset)
        assertTrue("-- type" in result.text)
        assertEquals(source.length, result.text.length)
        assertEquals(result.text, result.editorText)
    }

    @Test fun commentsStringsAndMethodsStayIntact() {
        val source = "local s = 'local x: number ?? a?.b' -- t?.y\nreturn obj:read(s)"
        assertEquals(source, valid(source).text)
    }

    @Test fun safeReadAndCoalescingUseOneReceiverAndFreshNames() {
        val source = "local __nl0 = false\nreturn getUser()?.profile?.name??__nl0??fallback()"
        val result = valid(source)
        assertEquals(1, result.text.split("getUser()").size - 1)
        assertEquals(1, result.text.split("fallback()").size - 1)
        assertFalse("local __nl0 = (" in result.text)
        assertTrue("if __nl1 ~= nil then return __nl1" in result.text)
        assertEquals(source.replace("?.", " .").replace("??", "=="), result.editorText)
        for (word in listOf("getUser", "profile", "name", "fallback"))
            assertEquals(source.indexOf(word), result.originalOffset(result.text.indexOf(word)))
        assertNull(result.originalOffset(result.text.indexOf("function")))
        assertEquals(source.length, result.originalOffset(result.text.length))
    }

    @Test fun lowPrecedenceRightAssociativeSingleValue() {
        val text = valid("return a or b ?? c ?? d()").text
        assertTrue("= (a or b )" in text)
        assertTrue("= (c )" in text)
        assertTrue("return ( d())" in text)
        valid("return (user?.name ?? 'name'):upper()")
    }

    @Test fun malformedInputCannotBePartiallyLowered() {
        for (source in listOf("local x: = 1", "return a?.", "return a ??", "a?.b = 2",
                "return a ? .x", "return (f(...))?.x", "return x ?? ...", "return 'unfinished",
                "return a" + "??b".repeat(100))) {
            val result = ModernLua.analyze(source)
            assertTrue(source, result.issues.isNotEmpty())
            assertEquals(source, result.text)
            assertTrue(result.issues.first().offset in 0..source.length)
        }
    }
}
