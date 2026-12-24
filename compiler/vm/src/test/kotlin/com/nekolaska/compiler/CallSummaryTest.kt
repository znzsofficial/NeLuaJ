package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import org.junit.Assert.*
import org.junit.Test

class CallSummaryTest {
    private fun inspect(source: String): CallSummary.Summary {
        val result = Preparation.prepare(source, Dialect.APPLICATION)
        val input = result.input as? CompilerInput.Locals ?: error("$source: ${result.issue}")
        return requireNotNull(CallSummary.summarize(input))
    }

    @Test fun loopsCountCallSitesAndRespectFunctionBoundaries() {
        val code = """
            local function step(x) return x + 1 end
            local run = function(n)
                for i=1,step(n) do
                    step(i)
                    local callback = function() return step(i) end
                end
            end
            return function() while false do run(5) end end
        """.trimIndent()
        val summary = inspect(code)
        val step = summary.entries.getValue(code.indexOf("step"))
        val run = summary.entries.getValue(code.indexOf("run"))
        assertEquals(2, summary.loops)
        assertEquals(1, run.loops)
        assertEquals(3, step.calls)
        assertEquals(1, step.loopCalls)
        assertEquals(1, run.loopCalls)
        assertTrue(step.captured)
        assertFalse(step.escapes)
        assertEquals(setOf(step.symbol), run.targets)
        assertEquals(0, run.unknownCalls)
        assertEquals(0, step.captures)
        assertEquals(4, step.nodes)
    }

    @Test fun assignmentInNestedClosureInvalidatesEarlierEdges() {
        val code = """
            local function f(x) return x end
            local function g(x) return f(x), f(x) end
            return g, function(replacement) f = replacement end
        """.trimIndent()
        val entries = inspect(code).entries
        val f = entries.getValue(code.indexOf("f("))
        val g = entries.getValue(code.indexOf("g("))
        assertTrue(f.rebound)
        assertFalse(g.rebound)
        assertTrue(g.escapes)
        assertEquals(1, g.captures)
        assertEquals(2, g.unknownCalls)
        assertTrue(g.targets.isEmpty())
    }

    @Test fun aliasesAndShadowedNamesDoNotBecomeDirectEdges() {
        val code = """
            local f = function(x) return x end
            local alias = f
            local function test(f) return alias(f()), f() end
            return test
        """.trimIndent()
        val entries = inspect(code).entries
        val f = entries.getValue(code.indexOf("f ="))
        val test = entries.getValue(code.indexOf("test"))
        assertTrue(f.escapes)
        assertEquals(0, f.calls)
        assertEquals(3, test.unknownCalls)
        assertTrue(test.targets.isEmpty())
    }

    @Test fun recursiveEdgesUseTheBoundSymbolAndParallelWritesAreConservative() {
        val code = """
            local function fact(n) if n < 2 then return 1 end return n * fact(n-1) end
            local function a() return 1 end
            local function b() return 2 end
            a,b = b,a
            return fact(5)
        """.trimIndent()
        val entries = inspect(code).entries
        val fact = entries.getValue(code.indexOf("fact"))
        assertEquals(setOf(fact.symbol), fact.targets)
        assertEquals(2, fact.calls)
        assertTrue(entries.getValue(code.indexOf("a()")).rebound)
        assertTrue(entries.getValue(code.indexOf("b()")).rebound)
    }

    @Test fun boundedScanNeverReturnsPartialEvidence() {
        val span = Span(0, 1)
        val body = List(1025) { Statement.LocalFunction(it, emptyList(), emptyList(), emptyList(), span, false, null) }
        val input = CompilerInput.Locals("", body)
        assertNull(CallSummary.summarize(input))
        assertTrue(CallSummary.analyze(input).isEmpty())
    }
}
