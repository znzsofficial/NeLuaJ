package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import org.junit.Assert.*
import org.junit.Test

class NumericLoopTest {
    @Test fun headerRunsOnceAndLoopStateSurvivesInnerControlFlow() {
        val job = LightTask.compile("""
            local sum = 0
            for i = await('first'), await('last'), await('step') do
                if i == 3 then continue end
                for j = 2, 1, -1 do
                    if j == 1 then break end
                    sum += await('value', i, j) + i
                end
            end
            return sum, await('after')
        """.trimIndent())
        var event = job.start()
        fun reply(name: String, answer: Long, vararg args: Long) {
            val request = event as LightTask.Waiting
            assertEquals(name, request.operation)
            assertEquals(args.toList(), request.arguments)
            event = job.resume(request, listOf(answer, null))
        }
        reply("first", 1)
        reply("last", 5)
        reply("step", 2)
        reply("value", 10, 1, 2)
        reply("value", 20, 5, 2)
        assertEquals(1, (event as LightTask.Waiting).savedSlots)
        reply("after", 7)
        assertEquals(listOf(36L, 7L, null), (event as LightTask.Done).values)
    }

    @Test fun signedLimitAndOverflowNeverRestartTheLoop() {
        for ((header, expected) in listOf(
            "1, 4" to 4L, "3, 2" to 0L, "1, 2, -1" to 0L,
            "0x7ffffffffffffffe, 0x7fffffffffffffff, 2" to 1L,
            "0x8000000000000001, 0x8000000000000000, -2" to 1L,
            "0, 0x8000000000000000, 0x8000000000000000" to 2L
        )) {
            val job = LightTask.compile("local n=0 for i=$header do n+=1 end return n", 100)
            assertEquals(header, listOf(expected), (job.start() as LightTask.Done).values)
        }
        assertTrue(LightTask.compile("for i=1,2,0 do await('never') end").start() is LightTask.Failed)
    }

    @Test fun controlVariableIsReadOnlyEvenInClosuresButMayBeShadowed() {
        for (body in listOf("i = await('never')", "i += 1", "local f=function() i=1 end", "function i() end")) {
            val source = "for i=1,2 do $body end"
            assertNull(source, Preparation.prepare(source, Dialect.APPLICATION).input)
        }
        assertNull(Preparation.prepare("for k,v in pairs({}) do k=1 end", Dialect.APPLICATION).input)
        assertNotNull(Preparation.prepare("for k,v in pairs({}) do v=1 end", Dialect.APPLICATION).input)
        val job = LightTask.compile("for i=1,2 do local i=i i+=5 return i end")
        assertEquals(listOf(6L), (job.start() as LightTask.Done).values)
    }
}
