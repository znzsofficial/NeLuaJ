package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class BranchExpressionsTest {
    private fun analyze(body: String) = NeLuaSource.analyze("--!nelua\n$body")

    @Test fun singleValueArmsKeepOuterArgumentsAndCallOffsets() {
        val code = "--!nelua\nlocal condition = true\nreturn if condition then false else fallback(), 2"
        val result = NeLuaSource.analyze(code)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(1, Regex("fallback").findAll(result.text).count())
        assertEquals(code.indexOf("fallback"), result.originalOffset(result.text.indexOf("fallback")))
        assertTrue(result.text.contains("return ( false"))
        assertNotNull(LuaAstParser.parse(LuaLexer.tokenize(result.text)))
        assertEquals(code.length, result.editorText.length)
    }

    @Test fun selectorIsEvaluatedOnceAndBranchBindingsAreIndexed() {
        val result = analyze("""
            local __nl0 = 1
            local value = when choose()
                case __nl0, 2 then if ok() then require('first') else false
                case 3 then other() ?? 'missing'
                default require('last')
            end
            return value
        """.trimIndent())
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val parsed = requireNotNull(result.parsed)
        assertEquals(1, Regex("choose").findAll(result.text).count())
        assertTrue(result.text.contains("or __nl1 =="))
        assertEquals(listOf("first", "last"), ApplicationModules.imports(parsed).map { it.module })
        assertEquals(parsed.tokens.indexOfFirst { it.text == "__nl0" },
            parsed.facts.owners[parsed.tokens.indexOfLast { it.text == "__nl0" }])
        assertNotNull(LuaAstParser.parse(LuaLexer.tokenize(result.text)))
    }

    @Test fun modernFormsRequireCompleteAlternativesAndPreserveLegacyGrammar() {
        for (body in listOf("if x then y", "if x y else z", "when x case 1 then 2 end",
            "when x default 0 end", "when x case 1 then default 0 end", "if x then ... else 0"))
            assertTrue(body, analyze("return $body").issues.isNotEmpty())
        assertNotNull(LuaAstParser.parse(LuaLexer.tokenize("return if x y else z")))
        assertNotNull(LuaAstParser.parse(LuaLexer.tokenize("return when x case 1 then return 1 default return 2 end")))
    }

    @Test fun syntheticCaseReturnsDoNotUseEnclosingFunctionContract() {
        val body = "local function f(x): String local n = when x case 1 then 2 default 3 end return 'ok' end"
        assertTrue(analyze(body).issues.isEmpty())
        assertEquals(1, analyze("local x: Int = when a case 1 then 2 default false end").issues.size)
        assertEquals(1, analyze("local x: String = if ok then 3 else 'ok'").issues.size)
    }
}
