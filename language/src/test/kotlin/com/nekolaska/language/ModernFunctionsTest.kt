package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class ModernFunctionsTest {
    private fun analyze(code: String): ModernLua.Result {
        val result = ModernLua.analyze(code)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(code.length, result.editorText.length)
        assertNotNull(result.text, LuaAstParser.parse(LuaLexer.tokenize(result.text)))
        return result
    }

    @Test fun defaultsCarryBindingsAndPreserveSourceLocations() {
        val code = "local function f(a: Int, b: Int =\r\n a + 2, c = false) return b end f(1)"
        val result = analyze(code)
        val syntax = result.parsed!!
        val fn = (syntax.tree.statements.first() as FunctionDecl).function
        assertEquals(fn.parameters.drop(1).map { it.start }, fn.defaults.keys.toList())
        val use = fn.defaults.values.first().start
        assertEquals(fn.parameters.first().start, syntax.facts.owners[use])
        assertEquals(code.indexOf("a + 2"), result.originalOffset(result.text.indexOf("a + 2")))
        assertEquals(1, result.text.count { it == '\n' })
        assertTrue(result.text.contains("if c == nil then c ="))
        assertNotNull(LuaAstParser.parse(LuaLexer.tokenize(result.editorText)))
        ArityChecks.scan(syntax.tree, syntax.tokens) { _, issue -> fail(issue) }
    }

    @Test fun arrowsUseOrdinaryFunctionNodesAndCloseBeforeFollowingArguments() {
        val code = "local f = x => y => x + y send(f, (a,b=2) => do return a+b end, () => false)"
        val result = analyze(code)
        val outer = (result.parsed!!.tree.statements.first() as Local).values.single() as FunctionExpr
        assertNotNull(outer.arrow)
        assertNotNull(((outer.body.statements.single() as Return).values.single() as FunctionExpr).arrow)
        assertFalse("=>" in result.text)
        assertNull(LuaAstParser.parse(LuaLexer.tokenize(code)))
    }

    @Test fun nestedOperatorsAndDefaultsCloseInTreeOrder() {
        val result = analyze("local f = (obj, x = obj?.n ?? 0) => x ?? 1")
        assertFalse("??" in result.text)
        assertTrue("if x == nil then x =" in result.text)
        analyze("local function f(a = () => 1) return a() end")
        analyze("local f = fallback ?? x => x")
    }

    @Test fun rejectsAmbiguousAndIncompleteParameters() {
        for (code in listOf("local function f(a=a) end", "local function f(a=b, b=1) end",
            "local f = (x,x) => x", "local f = x =>", "local f = (x=) => do end")) {
            assertTrue(code, ModernLua.analyze(code).issues.isNotEmpty())
        }
    }
}
