package com.nekolaska.editor

import com.nekolaska.editor.LuaDiagnosticEngine.Kind.*
import org.junit.Assert.*
import org.junit.Test

class LuaDiagnosticEngineTest {
    private fun errors(text: String): List<LuaDiagnosticEngine.Issue> {
        assertEquals(text, LuaSyntax.Status.ERROR, LuaSyntax.check(text).status)
        return LuaDiagnosticEngine.analyze(text) { false }
    }

    private fun repair(text: String): String {
        val issues = errors(text)
        assertTrue(issues.toString(), issues.isNotEmpty())
        val fixed = StringBuilder(text)
        for (issue in issues.sortedByDescending { it.editStart }) {
            assertNotNull(issue.toString(), issue.replacement)
            fixed.insert(issue.editStart, issue.replacement)
        }
        assertEquals(fixed.toString(), LuaSyntax.Status.OK, LuaSyntax.check(fixed.toString()).status)
        return fixed.toString()
    }

    @Test fun independentErrorsRetainOriginalOffsetsAndComments() {
        val code = "-- 😀\r\nlocal n = (1 + 2 -- note\r\nlocal t = {a=1 b=2}\r\nprint(t[n)"
        val list = errors(code)
        assertEquals(listOf(")", ",", "]"), list.map { it.expected })
        assertEquals(listOf(2, 3, 4), list.map { it.line })
        assertEquals(listOf("(", "b", "["), list.map { code.substring(it.start, it.end) })
        assertEquals(code.replace("2 --", "2) --").replace("1 b", "1, b").replace("[n)", "[n])"), repair(code))
        assertNull(LuaAnalysisSession.read(code)!!.syntax)
    }

    @Test fun listSeparatorsAndNestedClosures() {
        assertEquals("print(1, 2)", repair("print(1 2)"))
        assertEquals("local t={3, 4}", repair("local t={3 4}"))
        assertEquals("local t={}", repair("local t={"))
        assertEquals("print()", repair("print("))
        assertEquals("print(t[i])", repair("print(t[i)"))
        assertEquals("local x=(1) -- hello", repair("local x=(1 -- hello"))
    }

    @Test fun blockEndPreservesNewlinesAndTrailingComment() {
        val code = "local function hello(name)\r\n  print(name) -- end"
        assertEquals(code + "\r\nend", repair(code))
        assertEquals("function", errors(code).single().opener)
        for (word in listOf("do", "while active do", "if x then", "for i=1,5 do")) {
            assertEquals("$word\n  print(1)\nend", repair("$word\n  print(1)\n"))
        }
    }

    @Test fun unclosedStringsAreReadOnlyAndDoNotExposeContents() {
        for (word in listOf("'secret", "\"secret", "[==[secret", "--[[secret")) {
            val code = "-- 😀\n" + (if (word.startsWith("--")) "" else "local x=") + word
            val item = errors(code).single()
            assertEquals(if (word.startsWith("--")) UNFINISHED_COMMENT else UNFINISHED_STRING, item.kind)
            assertEquals(2, item.line)
            assertNull(item.replacement)
            assertFalse(item.toString().contains("secret"))
        }
    }

    @Test fun missingExpressionsAndNamesAreNotInvented() {
        val code = "local a = ; local = 1; local b ="
        val list = errors(code)
        assertEquals(listOf(MISSING_VALUE, MISSING_NAME, MISSING_VALUE), list.map { it.kind })
        assertTrue(list.all { it.replacement == null })
        assertEquals(UNEXPECTED_CLOSE, errors("print(x))").single().kind)
    }

    @Test fun validDialectAndOpaqueTextDoNotGetCorrections() {
        for (code in listOf("if value\nprint(value)\nend", "while x\nbreak\nend",
                "?ok print('(')", "local t={name='}'} --[[ ) ]]")) {
            assertEquals(LuaSyntax.Status.OK, LuaSyntax.check(code).status)
            assertTrue(LuaDiagnosticEngine.analyze(code) { false }.isEmpty())
        }
    }

    @Test fun limitsAndAmbiguityNeverOfferAnEdit() {
        assertTrue(errors("local function f() if true then print(1)").all { it.replacement == null })
        assertTrue(errors("local a = ;".repeat(100)).size in 1..8)
        assertTrue(LuaDiagnosticEngine.analyze("local t = (42") { true }.isEmpty())
        assertTrue(LuaDiagnosticEngine.analyze("x ".repeat(12001)) { false }.isEmpty())
        assertTrue(LuaDiagnosticEngine.analyze(" ".repeat(131073)) { false }.isEmpty())
    }
}
