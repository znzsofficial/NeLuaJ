package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import org.junit.Assert.*
import org.junit.Test
import org.luajvm.core.LuaFunction
import org.luajvm.core.LuaValue
import org.luajvm.vm.LuaPlatform

class ApplicationBitNotTest {
    @Test fun bitNotKeepsItsOwnSpanAndVisitsTheSuspendingOperand() {
        val source = "--!nelua\nlocal keep = 3 return ~await('bits'), keep"
        val input = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals
        val unary = (input.body.last() as Statement.Exit).values.first() as Value.BitNot
        assertEquals(Span(source.indexOf('~'), source.indexOf(',')), unary.span)
        val await = input.metadata.suspensions.single()
        assertSame(unary.operand, await)
        assertEquals(Results.ONE, await.results)
        val state = input.metadata.frames.single().states.single()
        assertEquals(listOf(source.indexOf("keep")), state.live.locals)
        assertNull(Preparation.prepare("return ~1", Dialect.LOCAL_PLUS).input)
    }

    @Test fun vmKeepsIntegerSemanticsAndDispatchesBnotInsteadOfBxor() {
        val source = """
            local function flip(x) return ~x end
            local meta = {
                __bnot = function() return 37 end,
                __bxor = function() return 99 end
            }
            return flip(0), ~1 ~ 2, flip, {}, meta
        """.trimIndent()
        val compiled = LuaCompiler.compile("bits.lua", source, Dialect.APPLICATION)
        assertTrue(compiled.toString(), compiled is LuaCompiler.Compiled)
        val g = LuaPlatform.bareGlobals()
        try {
            val fn = g.loadBytes((compiled as LuaCompiler.Compiled).bytecode(), "@bits.lua", "b", g).arg1() as LuaFunction
            val result = g.invoke(fn, LuaValue.NONE)
            assertEquals(-1L, result.arg(1).tolong())
            assertEquals(-4L, result.arg(2).tolong())
            val receiver = result.arg(4)
            g.runGuarded { receiver.setmetatable(result.arg(5)) }
            assertEquals(37L, g.invoke(result.arg(3) as LuaFunction, receiver).arg1().tolong())
        } finally { g.close() }
    }
}
