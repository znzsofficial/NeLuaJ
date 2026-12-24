package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import com.nekolaska.editor.LuaAst.*
import org.junit.Assert.*
import org.junit.Test

class LuaAstParserTest {
    private fun parse(source: String) = checkNotNull(LuaAstParser.parse(LayoutSource.sourceTokens(source))) { source }
    private fun value(source: String) = (parse("return $source").statements.single() as Return).values.single()

    @Test fun prattGroupsOperatorsByPrecedenceAndAssociativity() {
        val expr = value("-2^3^4 + 5*6 .. a .. b") as Binary
        assertEquals("..", expr.op)
        assertEquals("..", (expr.right as Binary).op)
        val sum = expr.left as Binary
        assertEquals("+", sum.op)
        assertEquals("*", (sum.right as Binary).op)
        val power = (sum.left as Unary).operand as Binary
        assertEquals("^", power.op)
        assertEquals("^", (power.right as Binary).op)
        val logic = value("a!=b && c<<2 >= d//3 || !flag") as Binary
        assertEquals("||", logic.op)
        val both = logic.left as Binary
        assertEquals("&&", both.op)
        assertEquals("!=", (both.left as Binary).op)
        val compare = both.right as Binary
        assertEquals(">=", compare.op)
        assertEquals("<<", (compare.left as Binary).op)
        assertEquals("//", (compare.right as Binary).op)
        assertEquals("-", ((value("a-b-c") as Binary).left as Binary).op)
    }

    @Test fun utf16RangesSurviveCommentsAndChainedCalls() {
        val source = "-- 😀\r\nlocal result = service.open('😀')[key]:read{flag=true,[k]=3,4}"
        val tokens = LayoutSource.sourceTokens(source)
        val root = LuaAstParser.parse(tokens)!!
        val local = root.statements.single() as Local
        val call = local.values.single() as Call
        val method = call.callee as Member
        assertTrue(method.method)
        assertTrue((method.base as Index).base is Call)
        assertEquals(source.indexOf("read"), tokens[method.key.start].start)
        assertEquals(source.indexOf("service"), tokens[call.start].start)
        assertEquals(source.length, tokens[call.stop - 1].end)
        val fields = (call.arguments.single() as Table).fields
        assertTrue(fields[0].key is Name)
        assertTrue(fields[1].computed)
        assertNull(fields[2].key)
    }

    @Test fun branchesKeepLexicalBodiesAndFunctionBoundaries() {
        val src = "local function f(x,...) if x then return function() return 1 end " +
            "elseif y then return 2 else return 3 end end"
        val fn = (parse(src).statements.single() as FunctionDecl).function
        assertTrue(fn.vararg)
        val choice = fn.body.statements.single() as If
        assertTrue(choice.exhaustive)
        assertEquals(3, choice.branches.size)
        val first = choice.branches.first().body.statements.single() as Return
        assertTrue(first.values.single() is FunctionExpr)
        val before = "local function f(x) if x then return {a=1} else return {a=2} end end; "
        val text = before + "local o=f(x); print(o."
        assertNull(LuaAstParser.parse(LayoutSource.sourceTokens(text)))
        assertEquals("a", LuaJavaCompletion.complete(text, text.length).get(1).get("insert").checkjstring())
    }

    @Test fun neverCrossFragmentOrResourceLimits() {
        for (source in listOf("if ok then return 1", "local x=", "return a +", "return {a=1",
                "local x=a < < b", "return x > = y", "return f(,)", "return 1; print(2)",
                "return " + "(".repeat(90) + "x" + ")".repeat(90),
                "return " + "a^".repeat(100) + "a", "f();".repeat(3100))) {
            assertNull(source.take(50), LuaAstParser.parse(LayoutSource.sourceTokens(source)))
        }
        val tokens = LayoutSource.sourceTokens("do return a+b end")
        val block = LuaAstParser.parse(tokens, 1, tokens.lastIndex)!!
        assertEquals(1, block.start)
        assertEquals(tokens.lastIndex, block.stop)
        assertNull(LuaAstParser.parse(tokens, 1, tokens.lastIndex - 1))
        val pending = LuaCompletionSyntax.parse(LayoutSource.sourceTokens("do print(x"), true)
        assertNull(LuaAstParser.parse(pending.tokens))
    }

    @Test fun dialectFormsHaveDistinctNodes() {
        val program = parse("local x=when a case 1 return 2 default return 3 end; " +
            "try defer do log(x) end catch(e) log(e) finally done() end; x<<=2")
        assertTrue((program.statements.first() as Local).values.single() is Selection)
        val attempt = program.statements[1] as Try
        assertNotNull(attempt.error)
        assertTrue(attempt.body.statements.first() is Defer)
        assertNotNull(attempt.cleanup)
        assertEquals("<<=", (program.statements.last() as Assign).op)
    }
}
