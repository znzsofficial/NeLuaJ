package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.editor.LuaAst.*
import org.junit.Assert.*
import org.junit.Test

class LuaAstDialectTest {
    private fun tokens(source: String) = LayoutSource.sourceTokens(source)
    private fun tree(source: String) = checkNotNull(LuaAstParser.parse(tokens(source))) { source }

    @Test fun fragmentsConsumeTheExactOriginalRange() {
        val code = tokens("local x=f({a=1,b={k=true}},g(2,3)); print(x)")
        val open = code.indexOfFirst { it.text == "(" }
        val stop = code.indexOfFirst { it.text == ";" }
        val args = LuaAstParser.arguments(code, open, stop)!!
        assertEquals(2, args.size)
        val first = args.first() as Table
        assertEquals(open + 1, first.start)
        val fields = LuaAstParser.table(code, first.start, first.stop)!!.fields
        assertEquals(2, fields.size)
        assertTrue(fields.last().value is Table)
        assertNull(LuaAstParser.table(code, first.start, first.stop + 1))
        assertNull(LuaAstParser.arguments(code, open, stop - 1))
        assertNull(LuaAstParser.arguments(code, open, stop + 1))
        assertNull(LuaAstParser.arguments(tokens("(x,)"), 0, 4))
        assertEquals(emptyList<Expr>(), LuaAstParser.arguments(tokens("()"), 0, 2))
        assertNull(LuaAstParser.table(tokens("(a=1}"), 0, 5))
    }

    @Test fun recoverOnlyCompleteOuterStatements() {
        for (tail in listOf("if a then local b=f() end end", "return a; print(a)", "if a then f(", "g(,); x=1", RuntimeSamples.INCOMPLETE)) {
            val code = tokens("local a=1; $tail")
            assertNull(LuaAstParser.parse(code))
            val body = LuaAstParser.recover(code)!!
            assertTrue(body.statements.first() is Local)
            val error = body.statements.last() as LuaAst.Error
            assertEquals(code.size, error.stop)
            assertTrue(error.start < error.stop)
            if (tail.startsWith("g") || tail.endsWith("f(")) assertEquals(5, error.start)
            if (tail.startsWith("return")) assertTrue(body.statements[1] is Return)
        }
        assertNull(LuaAstParser.recover(tokens("f();".repeat(3100))))
    }

    @Test fun semicolonOwnershipDistinguishesAnInnerQuestionFromOuterElse() {
        for (value in listOf("lambda x -> x", "lambda x => return x", "if c 1 else 2", "?c 1`2")) {
            val source = "if a then ?b v=$value; else f() end"
            val outer = tree(source).statements.single() as If
            assertFalse(outer.exhaustive)
            assertTrue((outer.branches.first().body.statements.single() as If).exhaustive)
            assertTrue((tree(source.replace("; else", ";; else")).statements.single() as If).exhaustive)
        }
        val grouped = tree("if a then ?b v=(lambda x -> x); else f() end").statements.single() as If
        assertTrue(grouped.exhaustive)
    }

    @Test fun statementLambdaEndsBeforeTheOuterBinaryOperator() {
        val local = tree("local f=lambda x => ?a g(x)`h(x) or fallback").statements.single() as Local
        val choice = local.values.single() as Binary
        assertEquals("or", choice.op)
        val lambda = choice.left as FunctionExpr
        assertTrue((lambda.body.statements.single() as If).exhaustive)
    }

    @Test fun switchAndWhenHaveDistinctHeaders() {
        val switch = tree("switch obj.case() do case 1,2 then obj:default() case 3 default end")
            .statements.single() as Selection
        assertEquals(3, switch.cases.size)
        assertEquals(2, switch.cases.first().labels.size)
        assertTrue(switch.cases[1].body.statements.isEmpty())
        assertNull(LuaAstParser.parse(tokens("local r=when a do case 1 return 2 end")))
    }
}
