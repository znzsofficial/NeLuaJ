package com.nekolaska.editor

import com.nekolaska.editor.LuaSemanticWarnings.Kind.*
import org.junit.Assert.*
import org.junit.Test

class LuaSemanticWarningsTest {
    @Test fun duplicateKeysStayInsideTheirTableAndDoNotLeakLiteralContents() {
        val text = "-- 😀\r\nreturn {id=call(), other={id=1},\r\n['id']=next(), [id]=2, id=3}"
        val issues = LuaSemanticWarnings.scan(text)
        assertEquals(2, issues.size)
        assertEquals(listOf("'id'", "id"), issues.map { text.substring(it.start, it.end) })
        for (issue in issues) {
            assertEquals(DUPLICATE_KEY, issue.kind)
            assertEquals(2, issue.firstLine)
            assertTrue(issue.expected.isEmpty())
            assertNull(issue.replacement)
        }
        assertTrue(LuaSemanticWarnings.scan("return {a=1, [a]=2, [f()]=3, [f()]=4}").isEmpty())
        assertTrue(LuaSemanticWarnings.scan("return {a=1,a=2").isEmpty())
    }

    @Test fun quickfixPreservesCommentAndCrLf() {
        val text = "local value \t= nil -- note\r\nprint(value)"
        val issue = LuaSemanticWarnings.scan(text).single()
        assertEquals(REDUNDANT_NIL, issue.kind)
        assertEquals("= nil", text.substring(issue.start, issue.end))
        assertEquals(issue.expected, text.substring(issue.editStart, issue.end))
        val fixed = text.replaceRange(issue.editStart, issue.end, issue.replacement!!)
        assertEquals("local value -- note\r\nprint(value)", fixed)
        assertEquals(LuaSyntax.Status.OK, LuaSyntax.check(fixed).status)
        assertTrue(LuaSemanticWarnings.scan(fixed).isEmpty())
    }

    @Test fun keepMultiAssignmentsEffectsCommentsAndUnsafeBoundaries() {
        for (text in listOf("local a,b=nil,nil", "local a=nil or f()", "local a=nil,f()",
                "local a=--comment\nnil", "local a=nil\n(f)()", "local _ENV=nil",
                "local a --[[note]] =nil", "local a=(nil)")) {
            assertTrue(text, LuaSemanticWarnings.scan(text).none { it.kind == REDUNDANT_NIL })
        }
    }

    @Test fun boundedFindingsCoexistWithUnusedVariables() {
        val code = "local unused=0;return {" + "x=1,".repeat(50) + "}"
        val issues = LuaSemanticWarnings.scan(code)
        assertEquals(32, issues.count { it.kind == DUPLICATE_KEY })
        assertEquals(UNUSED, issues.first().kind)
        assertEquals("_unused", issues.first().replacement)
    }
}
