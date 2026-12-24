package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering.Dialect
import org.junit.Assert.*
import org.junit.Test

class AsyncIrTest {
    private fun bind(source: String) = Preparation.prepare(source, Dialect.APPLICATION).input as CompilerInput.Locals

    @Test fun distinctSuspensionKindsPreserveOwnershipAndArity() {
        val source = """
            --!nelua
            local key = "fetch"
            local async function fetch()
                return await(key)
            end
            local keep = 1
            local a,b = await fetch()
            return keep,a,b
        """.trimIndent()
        val input = bind(source)
        val fetch = input.body[1] as Statement.LocalFunction
        assertTrue(fetch.async)
        assertEquals(listOf(source.indexOf("key")), fetch.captures)
        val (host, task) = input.metadata.suspensions
        assertEquals(AwaitKind.REQUEST, host.mode)
        assertEquals(AwaitKind.TASK, task.mode)
        assertEquals(Results.ONE, (task.arguments.single() as Value.Apply).results)
        assertEquals(Results.OPEN, task.results)
        val frames = input.metadata.frames.associate { it.functionOffset to it.states.single() }
        assertEquals(AwaitKind.REQUEST, frames.getValue(fetch.symbol).mode)
        assertEquals(listOf(source.indexOf("keep")), frames.getValue(-1).live.locals)
        assertEquals(AwaitKind.TASK, frames.getValue(-1).mode)
    }

    @Test fun taskConstructorsAreRestrictedAndLexicallyScoped() {
        val input = bind("--!nelua\nreturn await Task.all(Task.request('a'),Task.request('b'))")
        val all = input.metadata.suspensions.single().arguments.single() as Value.Apply
        assertEquals("Task", ((all.callee as Value.MemberRead).receiver as Value.Host).name)
        for (body in listOf("return Task", "return Task.other()", "return Task['request']()"))
            assertNull(Preparation.prepare("--!nelua\n$body", Dialect.APPLICATION).input)
        val scoped = bind("--!nelua\nlocal Task = {} return Task.other()")
        val call = (scoped.body.last() as Statement.Exit).values.single() as Value.Apply
        assertTrue((call.callee as Value.MemberRead).receiver is Value.Read)
    }

    @Test fun gatherAwaitsOneGroupWithOpenResultsAndRespectsLocalTask() {
        val input = bind("--!nelua\nlocal async function f() return 1,nil end\nreturn await Task.gather(f(), f())")
        val wait = input.metadata.suspensions.single()
        assertEquals(AwaitKind.TASK, wait.mode)
        assertEquals(Results.OPEN, wait.results)
        val group = wait.arguments.single() as Value.Apply
        assertEquals(Results.ONE, group.results)
        val target = group.callee as Value.MemberRead
        assertEquals("Task", (target.receiver as Value.Host).name)
        assertEquals("gather", target.name)
        val scoped = bind("--!nelua\nlocal Task = {} return Task.gather(nil)")
        val local = (scoped.body.last() as Statement.Exit).values.single() as Value.Apply
        assertTrue((local.callee as Value.MemberRead).receiver is Value.Read)
    }

    @Test fun externalPageRequestPreservesOpenResultsAndLocalReceivers() {
        val input = bind("--!nelua\nlocal intent = {}\nreturn await page.external(intent)")
        val wait = input.metadata.suspensions.single()
        assertEquals(AwaitKind.TASK, wait.mode)
        assertEquals(Results.OPEN, wait.results)
        val call = wait.arguments.single() as Value.Apply
        assertEquals(Results.ONE, call.results)
        val target = call.callee as Value.MemberRead
        assertEquals("page", (target.receiver as Value.Host).name)
        assertEquals("external", target.name)
        val scoped = bind("--!nelua\nlocal page = {} return page.external(nil)")
        val local = (scoped.body.last() as Statement.Exit).values.single() as Value.Apply
        assertTrue((local.callee as Value.MemberRead).receiver is Value.Read)
    }

    @Test fun scalarTargetsCannotReinterpretTaskObjectsAsHostKeys() {
        val source = "--!nelua\nlocal task = 'fetch' return await task"
        bind(source)
        assertTrue(runCatching { LightTask.compile(source) }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(JvmClassBackend.compileDynamic("async.lua", source) is LuaCompiler.Failure)
    }
}
