package com.nekolaska.compiler

import com.nekolaska.compiler.LightTask.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class LightTaskTest {
    @Test fun matchKeepsSelectorAcrossWaitsAndDropsItBeforeResult() {
        val job = LightTask.compile("""
            --!nelua
            return 7, when await('key')
                case await('first'), await('second'), await('skip') then
                    if await('test') then await('hit') else await('miss')
                default await('fallback')
            end
        """.trimIndent())
        var event = job.start()
        fun reply(name: String, width: Int, answer: Any?) {
            val request = event as Waiting
            assertEquals(name, request.operation)
            assertEquals(width, request.savedSlots)
            event = job.resume(request, listOf(answer, "discard"))
        }
        reply("key", 1, 42L)
        reply("first", 2, 0L)
        reply("second", 2, 42L)
        reply("test", 1, true)
        reply("hit", 1, false)
        assertEquals(listOf(7L, false), (event as Done).values)
        val miss = LightTask.compile("--!nelua\nreturn when 0 case 1 then 4 default nil end")
        assertEquals(listOf(null), (miss.start() as Done).values)
    }

    @Test fun repeatContinuesAtTheConditionAndBreakLeavesOnlyTheInnermostLoop() {
        val job = LightTask.compile("""
            local n = 0
            while true do
                repeat
                    n += 1
                    local done = n == 2
                    await('tick', n)
                    if n < 3 then continue end
                    break
                until done
                if n > 2 then break end
                continue
            end
            return n
        """.trimIndent(), 150)
        var event = job.start()
        for (n in 1L..3L) {
            val request = event as Waiting
            assertEquals(listOf(n), request.arguments)
            event = job.resume(request, emptyList())
        }
        assertEquals(listOf(3L), (event as Done).values)
        assertTrue(LightTask.compile("repeat continue until false", 12).start() is Failed)
        assertTrue(LightTask.compile("while true do continue end", 12).start() is Failed)
    }

    @Test fun bitwiseAndFloorOperationsKeepLuaSemanticsAcrossWaits() {
        val job = LightTask.compile("""
            local flags = 0x80
            flags |= await('mask')
            return flags & 15, ~flags, flags ~ 1, -1 >> 63, 1 << 64, 2 >> -2,
                   8 << -1, 1 >> 0x8000000000000000, -7 // 3, 7 % -3
        """.trimIndent())
        val result = job.resume(job.start() as Waiting, listOf(3L)) as Done
        assertEquals(listOf(3L, -132L, 130L, 1L, 0L, 8L, 4L, 0L, -3L, -2L), result.values)
        for (op in listOf("//", "%")) {
            val task = LightTask.compile("return 42 $op await('divisor')")
            val failure = task.resume(task.start() as Waiting, listOf(0L)) as Failed
            assertEquals(7, failure.offset)
            assertFalse(task.cancel())
        }
    }

    @Test fun repeatedDestinationCommitsRightToLeftAfterResume() {
        val task = LightTask.compile("local x=0 x,x=await('pair') return x")
        val waiting = task.start() as Waiting
        val done = task.resume(waiting, listOf(3L, 4L)) as Done
        assertEquals(listOf(3L), done.values)
    }

    @Test fun reentersLoopThroughSameStateButNeverAcceptsAnOldReply() {
        val source = """
            local dead = 'unused'
            local n = 0
            while n < 5 do
                n += await('inc', n)
            end
            if n == 5 then return n, true else return n, false end
        """.trimIndent()
        val task = LightTask.compile(source)
        val first = task.start() as Waiting
        assertEquals(source.indexOf("await"), first.offset)
        assertEquals("inc", first.operation)
        assertEquals(listOf(0L), first.arguments)
        // The pending left operand alone survives. Both old n and dead are killed.
        assertEquals(1, first.savedSlots)
        val second = task.resume(first, listOf(2L, 999L)) as Waiting
        assertEquals(listOf(2L), second.arguments)
        assertEquals(first.state, second.state)
        assertThrows(IllegalStateException::class.java) { task.resume(first, listOf(3L)) }
        val done = task.resume(second, listOf(3L)) as Done
        assertEquals(listOf(5L, true), done.values)
        assertFalse(task.cancel())
        assertThrows(IllegalStateException::class.java) { task.resume(second, emptyList()) }
    }

    @Test fun openTupleNestedInAwaitAndSurplusDiscard() {
        val task = LightTask.compile("""
            local key = 'put'
            local a, b = await('get')
            await(key, a, b, await('more'))
            return a, (await('single')), await('last')
        """.trimIndent())
        val first = task.start() as Waiting
        assertEquals(1, first.savedSlots)
        val more = task.resume(first, listOf(10L)) as Waiting
        assertEquals("more", more.operation)
        assertEquals(4, more.savedSlots) // one live a + three pending arguments
        val put = task.resume(more, listOf(false, null)) as Waiting
        assertEquals("put", put.operation)
        assertEquals(listOf(10L, null, false, null), put.arguments)
        val one = task.resume(put, listOf(123L, 456L)) as Waiting
        assertEquals("single", one.operation)
        val last = task.resume(one, emptyList()) as Waiting
        assertEquals(2, last.savedSlots)
        val result = task.resume(last, listOf(true, null)) as Done
        assertEquals(listOf(10L, null, true, null), result.values)
    }

    @Test fun shortCircuitAndNilCoalescingKeepFalseAndSkipRequests() {
        val task = LightTask.compile("""
            --!nelua
            local x = false and await('skip')
            local y = x ?? await('skip2')
            return y, nil ?? await('present'), true or await('never')
        """.trimIndent())
        val request = task.start() as Waiting
        assertEquals("present", request.operation)
        assertEquals(1, request.savedSlots)
        assertEquals(listOf(false, 0L, true), (task.resume(request, listOf(0L, null)) as Done).values)
    }

    @Test fun cleanupAndProtocolErrorsAreIsolated() {
        val task = LightTask.compile("await('read')")
        val sibling = task.fork()
        val first = task.start() as Waiting
        val other = sibling.start() as Waiting
        assertThrows(IllegalStateException::class.java) { task.fail(other, "foreign") }
        assertThrows(IllegalArgumentException::class.java) { task.resume(first, listOf(Any())) }
        assertTrue(task.cancel())
        assertFalse(task.cancel())
        assertThrows(IllegalStateException::class.java) { task.resume(first, emptyList()) }
        val failed = sibling.fail(other, "timeout")
        assertEquals(other.offset, failed.offset)
        assertEquals("timeout", failed.message)
        assertFalse(sibling.cancel())
    }

    @Test fun competingHostRepliesHaveExactlyOneWinner() {
        val job = LightTask.compile("return await('request')")
        val waiting = job.start() as Waiting
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val replies = listOf(42L, 99L).map { value ->
                pool.submit<Done?> {
                    start.await()
                    try { job.resume(waiting, listOf(value)) as Done }
                    catch (_: IllegalStateException) { null }
                }
            }
            start.countDown()
            val winner = replies.mapNotNull { it.get(5, TimeUnit.SECONDS) }.single()
            assertTrue(winner.values.single() in setOf<Any?>(42L, 99L))
            assertFalse(job.cancel())
        } finally { pool.shutdownNow() }
    }

    @Test fun noHostEffectsBeforeValidationAndNoInfiniteTurnOrFuelReset() {
        for (source in listOf("await('first') if false then return {} end", "return require('m')",
                "local function f() return await('inside') end return f", "return 1 / 2")) {
            assertThrows(IllegalArgumentException::class.java) { LightTask.compile(source) }
        }
        assertTrue(LightTask.compile("while true do end", 20).start() is Failed)
        assertTrue(LightTask.compile("return await(3)").start() is Failed)
        val job = LightTask.compile("while true do await('tick') end", 40)
        var event = job.start()
        repeat(12) {
            val pending = event as? Waiting ?: return@repeat
            event = job.resume(pending, emptyList())
        }
        assertTrue(event is Failed)
    }

    @Test fun suspendedInvocationsOutliveTheOnlyThreadThatStartedThem() {
        val program = LightTask.compile("local x = 7 return x * await('number')")
        val executor = Executors.newSingleThreadExecutor()
        val jobs = try {
            executor.submit<List<Pair<LightTask, Waiting>>> {
                List(1024) { program.fork().let { it to (it.start() as Waiting) } }
            }.get(10, TimeUnit.SECONDS)
        } finally { executor.shutdownNow() }
        assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        for ((i, pair) in jobs.withIndex().reversed()) {
            val result = pair.first.resume(pair.second, listOf(i.toLong())) as Done
            assertEquals(listOf(7L * i), result.values)
        }
    }
}
