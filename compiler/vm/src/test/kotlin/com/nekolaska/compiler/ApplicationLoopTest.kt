package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import org.junit.Assert.*
import org.junit.Test
import org.luajvm.core.LuaFunction
import org.luajvm.core.LuaValue
import org.luajvm.lib.BaseLib
import org.luajvm.vm.LuaPlatform

class ApplicationLoopTest {
    private fun bound(source: String) =
        Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals

    @Test fun vmIterationIncludesNestedTransfersAndRepeatConditionLocals() {
        val source = """
            --!nelua
            local t = {}
            for i = 1, 4 do t[i] = i end
            local n = 0
            for k, v in ipairs(t) do
                if k == 2 then continue end
                while true do n += v break end
            end
            for k, v in pairs({key = 2}) do n += v end
            for k, v in next, {key = 3} do n += v end
            repeat
                local done = n >= 14
                n += 1
                if done then continue end
                n += 1
            until done
            return n
        """.trimIndent()
        val result = LuaCompiler.compile("loops.lua", source, Dialect.APPLICATION)
        assertTrue(result.toString(), result is LuaCompiler.Compiled)
        val g = LuaPlatform.bareGlobals()
        try {
            g.runGuarded { BaseLib().installIterators(g) }
            val fn = g.loadBytes((result as LuaCompiler.Compiled).bytecode(), "@loops.lua", "b", g).arg1() as LuaFunction
            assertEquals(16L, g.invoke(fn, LuaValue.NONE).arg1().tolong())
        } finally { g.close() }
    }

    @Test fun jumpTargetsRespectFunctionScopeAndRepeatDeclarations() {
        for (code in listOf("break", "continue", "while true do local f=function() break end end",
                "repeat if true then continue end local x=1 until x", "for i=1,2 break end",
                "for k pairs({}) do end", "return load('bad')", "pairs = 1")) {
            assertNull(code, Preparation.prepare(code, Dialect.APPLICATION).input)
        }
        val loop = bound("while true do for i=1,2 do continue end break end").body.single() as Statement.While
        val nested = loop.body.first() as Statement.For
        assertEquals(nested.span.start, (nested.body.single() as Statement.Jump).loop)
        assertEquals(loop.span.start, (loop.body.last() as Statement.Jump).loop)
        assertEquals(1, nested.edit!!.sites.size)
        assertNull(loop.edit)
    }

    @Test fun livenessUsesTransferEdgesAndReservesIteratorState() {
        val source = "local x=1 for i=1,3 do await('skip') continue x=i end return x"
        val site = bound(source).metadata.liveAcross.single()
        assertEquals(listOf(source.indexOf("x=")), site.locals)
        assertEquals(3, site.temporaryCount)
        val generic = "for k,v in pairs({}) do await('work') local r=v end"
        val work = bound(generic).metadata.liveAcross.single()
        assertEquals(listOf(generic.indexOf("v in")), work.locals)
        assertEquals(4, work.temporaryCount)
        val repeat = "repeat local done=true await('tick') continue until done"
        assertEquals(listOf(repeat.indexOf("done")), bound(repeat).metadata.liveAcross.single().locals)
        val stop = "local n=1 while n do await('stop') break end"
        assertTrue(bound(stop).metadata.liveAcross.single().locals.isEmpty())
    }

    @Test fun limitedBackendsFailClosed() {
        assertTrue(JvmClassBackend.compileDynamic("range.lua", "for i=1,3 do end") is JvmClassBackend.Compiled)
        assertTrue(JvmClassBackend.compileDynamic("iter.lua", "for k,v in pairs({}) do break end") is JvmClassBackend.Compiled)
        for (code in listOf(
                "repeat if true then continue end local x=1 until x",
                "while true do local f=function() continue end break end",
                "repeat local x=1 until x return x", "repeat break until await('bad')")) {
            assertTrue(JvmClassBackend.compileDynamic("subset.lua", code) is LuaCompiler.Failure)
        }
        assertThrows(IllegalArgumentException::class.java) { LightTask.compile("local t={} for k in pairs(t) do end") }
        val write = "local t={x=1} t.x+=1 return t.x"
        assertTrue(JvmClassBackend.compileDynamic("subset.lua", write) is JvmClassBackend.Compiled)
        assertThrows(IllegalArgumentException::class.java) { LightTask.compile(write) }
    }
}
