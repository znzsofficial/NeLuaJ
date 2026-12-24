package com.nekolaska.compiler

import com.nekolaska.compiler.LightTask.*
import org.junit.Assert.*
import org.junit.Test

class LightTaskFlowTest {
    private fun iterations(header: String): List<Any?> {
        val task = LightTask.compile("for i=$header do await('step',i) end return 7", 100)
        val seen = mutableListOf<Any?>()
        var event = task.start()
        while (event is Waiting) {
            assertEquals("step", event.operation)
            seen.add(event.arguments.single())
            event = task.resume(event, emptyList())
        }
        assertEquals(listOf(7L), (event as Done).values)
        return seen
    }

    @Test fun integerControlNeverWrapsAtEitherEnd() {
        val min = "0x8000000000000000"
        val max = "0x7fffffffffffffff"
        assertEquals(listOf(Long.MAX_VALUE - 1, Long.MAX_VALUE), iterations("$max-1,$max"))
        assertEquals(listOf(Long.MIN_VALUE + 1, Long.MIN_VALUE), iterations("$min+1,$min,-1"))
        assertEquals(listOf(Long.MAX_VALUE, -1L), iterations("$max,$min,$min"))
        assertEquals(listOf(0L, Long.MIN_VALUE), iterations("0,$min,$min"))
        assertEquals(listOf(Long.MIN_VALUE, -1L, Long.MAX_VALUE - 1), iterations("$min,$max,$max"))
        assertTrue(iterations("$max,$min").isEmpty())
        assertTrue(iterations("$min,$max,-1").isEmpty())
        val invalid = LightTask.compile("for i=1,0,0 do await('never') end").start()
        assertTrue(invalid is Failed && invalid.message.contains("Zero"))
    }

    @Test fun nestedTransfersResumeAtSharedGraphTargetsAcrossCalls() {
        val task = LightTask.compile("""
            local function read(i,j)
                if j==2 then return await('read',i,j) end
                return 1
            end
            local sum=0
            for i=1,3 do
                if i==2 then continue end
                for j=1,4 do
                    if j==1 then continue elseif j==4 then break end
                    sum=sum+read(i,j)
                end
            end
            return sum
        """.trimIndent())
        val first = task.start() as Waiting
        assertEquals(listOf(1L, 2L), first.arguments)
        val second = task.resume(first, listOf(10L)) as Waiting
        assertEquals(listOf(3L, 2L), second.arguments)
        assertThrows(IllegalStateException::class.java) { task.resume(first, emptyList()) }
        assertEquals(listOf(32L), (task.resume(second, listOf(20L)) as Done).values)
        val fork = task.fork()
        val pending = fork.start() as Waiting
        assertTrue(fork.cancel())
        assertThrows(IllegalStateException::class.java) { fork.resume(pending, emptyList()) }
    }

    @Test fun cancellationDuringHostReplyCopyCannotRestartTheTask() {
        val job = LightTask.compile("local n=9 return n,await('read')")
        val request = job.start() as Waiting
        val reply = object : AbstractList<Any?>() {
            override val size = 1
            override fun get(index: Int): Any {
                job.cancel()
                return 42L
            }
        }
        assertThrows(IllegalStateException::class.java) { job.resume(request, reply) }
        assertFalse(job.cancel())
    }
}
