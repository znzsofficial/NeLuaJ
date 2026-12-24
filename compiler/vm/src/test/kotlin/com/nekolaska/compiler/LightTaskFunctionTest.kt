package com.nekolaska.compiler

import com.nekolaska.compiler.LightTask.*
import org.junit.Assert.*
import org.junit.Test

class LightTaskFunctionTest {
    @Test fun nestedCallsKeepPendingOperandsAndIndependentResumeLocations() {
        val task = LightTask.compile("""
            local function outer(n)
                local function inner(v)
                    return v + await("add", v), nil, false
                end
                return n, inner(await("input"))
            end
            local x = await("start")
            local a,b,c,d = outer(x)
            return x+a, b, c, d, await("end", b)
        """.trimIndent())
        val start = task.start() as Waiting
        val input = task.resume(start, listOf(4L)) as Waiting
        assertEquals("input", input.operation)
        val add = task.resume(input, listOf(6L)) as Waiting
        assertEquals(listOf(6L), add.arguments)
        assertThrows(IllegalStateException::class.java) { task.resume(input, emptyList()) }
        val end = task.resume(add, listOf(3L)) as Waiting
        assertEquals("end", end.operation)
        assertEquals(listOf(9L), end.arguments)
        assertEquals(listOf(8L,9L,null,false,2L,null), (task.resume(end, listOf(2L,null)) as Done).values)
    }

    @Test fun loopCallsDiscardAndNarrowResultsAndPadMissingParameters() {
        val task = LightTask.compile("""
            local function read(i, missing) return await("read", i, missing) end
            local function empty() end
            local sum=0
            for i=1,2 do sum=sum+read(i) end
            read(3)
            return sum, (empty()), empty()
        """.trimIndent())
        var event = task.start()
        for (i in 1L..3L) {
            val request = event as Waiting
            assertEquals(listOf(i,null), request.arguments)
            event = task.resume(request, listOf(i,100L))
        }
        assertEquals(listOf(3L,null), (event as Done).values)
    }

    @Test fun nestedFailureCancellationForksAndFuelAreIsolated() {
        val job = LightTask.compile("local function f() await('op') while true do end end return f()", 32)
        val copy = job.fork()
        val third = job.fork()
        val request = job.start() as Waiting
        val other = copy.start() as Waiting
        val failure = third.start() as Waiting
        assertThrows(IllegalStateException::class.java) { copy.resume(request, emptyList()) }
        assertTrue(job.cancel())
        assertThrows(IllegalStateException::class.java) { job.resume(request, emptyList()) }
        assertEquals("offline", third.fail(failure, "offline").message)
        assertTrue((copy.resume(other, emptyList()) as Failed).message.contains("budget"))
    }

    @Test fun nestedClosuresShareWritesAcrossLeafAndParentSuspensions() {
        val job = LightTask.compile("""
            local x=1
            await("before")
            local function get() return x end
            local function parent(p)
                local change=function()
                    x,p=await("pair",get(),p)
                    return get(),p
                end
                local a,b=change()
                await("after",x,a,b)
                x=x+p
            end
            parent(2)
            return get(),x
        """.trimIndent())
        val copy = job.fork()
        val pair = job.resume(job.start() as Waiting, emptyList()) as Waiting
        assertEquals(listOf(1L,2L), pair.arguments)
        val after = job.resume(pair, listOf(4L,5L)) as Waiting
        assertEquals(listOf(4L,4L,5L), after.arguments)
        assertEquals(listOf(9L,9L), (job.resume(after, emptyList()) as Done).values)
        val other = copy.resume(copy.start() as Waiting, emptyList()) as Waiting
        assertEquals(listOf(1L,2L), other.arguments)
        assertTrue(copy.cancel())
    }

    @Test fun loopClosuresCaptureTheCurrentIterationAndRespectShadowing() {
        val job = LightTask.compile("""
            local x=10
            local function outer() return x end
            for i=1,2 do
                local x=i
                local function update()
                    x=x+await("next",i,x,outer())
                    return x
                end
                local y=update()
                await("result",y,x)
            end
            return x
        """.trimIndent())
        var event = job.start()
        for (i in 1L..2L) {
            assertEquals(listOf(i,i,10L), (event as Waiting).arguments)
            val result = job.resume(event, listOf(3L)) as Waiting
            assertEquals(listOf(i+3,i+3), result.arguments)
            event = job.resume(result, emptyList())
        }
        assertEquals(listOf(10L), (event as Done).values)
    }

    @Test fun recursionKeepsDistinctFramesAndFailsAtTheDepthBudget() {
        val job = LightTask.compile("""
            local function f(n)
                if n==0 then return await("base") end
                return n+f(n-1)
            end
            return f(3)
        """.trimIndent())
        val base = job.start() as Waiting
        assertEquals(listOf(16L), (job.resume(base, listOf(10L)) as Done).values)
        val infinite = LightTask.compile("local function f() return f() end return f()")
        assertTrue((infinite.start() as Failed).message.contains("stack budget"))
    }

    @Test fun refusesEscapeRebindingAndDynamicCallsBeforeStarting() {
        for (snippet in listOf("local a=1 local function f() return a end await('bad',f)",
            "local function f() end return f", "local function f() end f=nil",
            "local f=function() end return f", "local function f(...) end",
            "local f=42 return f()"))
            assertThrows(IllegalArgumentException::class.java) { LightTask.compile("await('before') $snippet") }
    }
}
