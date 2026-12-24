package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import com.nekolaska.language.NeLuaSource
import org.junit.Assert.assertEquals
import org.junit.Test

class NumericHintTest {
    @Test fun reusedAnalysisKeysExplicitLocalsAndParametersByOriginalOffset() {
        val source = """
            -- 🎯
            local total: Int = 1
            local function score(x: Int, y: Float): Float return y end
            local other = function(x: float, y: Integer, z: integer) return x end
        """.trimIndent()
        val analysis = NeLuaSource.analyze(source)
        val result = Preparation.prepare(source, Dialect.APPLICATION, analysis)
        val input = result.input as? CompilerInput.Locals ?: error("${result.issue}")
        val score = input.body[1] as Statement.LocalFunction
        val other = (input.body[2] as Statement.Declare).initializers.single() as Value.Lambda
        assertEquals(listOf(source.indexOf("x: Int"), source.indexOf("y: Float")), score.parameters)
        assertEquals(mapOf(
            source.indexOf("total:") to NumericHint.INTEGER,
            score.parameters[0] to NumericHint.INTEGER, score.parameters[1] to NumericHint.FLOAT,
            other.parameters[0] to NumericHint.FLOAT, other.parameters[1] to NumericHint.INTEGER,
            other.parameters[2] to NumericHint.INTEGER
        ), input.numericHints)
    }

    @Test fun broadNullableDocumentedAndUntypedParametersGiveNoHints() {
        val source = """
            ---@param documented integer
            local function f(documented, a: Number, b: Int?, c: Float?, d, e: Int[]) return 1 end
        """.trimIndent()
        val result = Preparation.prepare(source, Dialect.APPLICATION)
        val input = result.input as? CompilerInput.Locals ?: error("${result.issue}")
        assertEquals(emptyMap<Int, NumericHint>(), input.numericHints)
    }

    @Test fun bothPartitionsKeepHintsDuringPolicyCheckAndOnBothOutputs() {
        val source = """
            local function score(x: Int, y: Float) return x * y end
            return function(a, b) return score(a, b) end
        """.trimIndent()
        val result = Preparation.prepare(source, Dialect.APPLICATION)
        val input = result.input as? CompilerInput.Locals ?: error("${result.issue}")
        val expected = mapOf(source.indexOf("x:") to NumericHint.INTEGER, source.indexOf("y:") to NumericHint.FLOAT)
        fun checkPolicy(candidate: CompilerInput.Locals): String? {
            assertEquals(expected, candidate.numericHints)
            return null
        }
        val leaf = requireNotNull(FunctionPartition.plan("main.lua", input, ::checkPolicy))
        val group = requireNotNull(FunctionPartition.planGroup("main.lua", input, ::checkPolicy))
        for (split in listOf(leaf, group)) {
            assertEquals(expected, split.vm.numericHints)
            assertEquals(expected, split.companionInput.numericHints)
        }
    }
}
