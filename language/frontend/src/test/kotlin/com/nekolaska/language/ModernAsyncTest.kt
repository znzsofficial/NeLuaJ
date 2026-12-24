package com.nekolaska.language

import com.nekolaska.editor.LuaAst.*
import org.junit.Assert.*
import org.junit.Test

class ModernAsyncTest {
    @Test fun asyncArrowPreservesBindingsTypesAndContextualParameter() {
        val result = analyze("""
            local identity = async => async
            local fetch = async (key: String = "ready") => await Task.request(key)
            local wrap = async x => do return await fetch(x) end
        """.trimIndent())
        val parsed = result.parsed!!
        val functions = parsed.tree.statements.map { (it as Local).values.single() as FunctionExpr }
        assertEquals(listOf(false, true, true), functions.map { it.async })
        val first = functions.first()
        val returned = (first.body.statements.single() as Return).values.single()
        assertEquals(first.parameters.single().start, parsed.facts.owners[returned.start])
        assertEquals("String", result.annotations.single().type)
        assertEquals(result.editorText.indexOf("Task"), result.originalOffset(result.text.indexOf("Task")))
        for (bad in listOf("async x =>", "async (x,x) => x", "async () => do return 1")) {
            assertTrue(bad, NeLuaSource.analyze("--!nelua\nlocal f = $bad").issues.isNotEmpty())
        }
    }

    @Test fun unusedTasksAreReportedOnlyForKnownFactories() {
        val source = """--!nelua
            local async function fetch() return true end
            fetch()
            Task.request("idle")
            page.external(nil)
            await page.external(nil)
            local request = page.external(nil)
            do local page = {} page.external(nil) end
            Task.gather(fetch())
            await Task.gather(fetch())
            local group = Task.gather(fetch(), fetch())
            do local Task = {} Task.gather(fetch()) end
            await fetch()
            local pending = fetch()
            do local Task = {} Task.request() end
            do local fetch = function() end fetch() end
            local other = async function() end
            other = function() end
            other()
        """.trimIndent()
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val warnings = SemanticChecks.modern(source, result).filter { it.message.contains("任务创建") }
        assertEquals(listOf("fetch", "Task", "page", "Task"), warnings.map { it.text })
    }
    private fun analyze(body: String): ModernLua.Result {
        val source = "--!nelua\n$body"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.count { it == '\n' }, result.text.count { it == '\n' })
        return result
    }

    @Test fun localRecursionAndPrefixAwaitKeepTheirBindings() {
        val result = analyze("""
            local async function load(n: Int = 1): Int
                if n == 0 then return 0 end
                return await load(n - 1) + 1
            end
            return await load()
        """.trimIndent())
        val parsed = result.parsed!!
        val fn = parsed.tree.statements.first() as FunctionDecl
        assertTrue(fn.local && fn.function.async)
        val expr = (fn.function.body.statements.last() as Return).values.single() as Binary
        val task = expr.left as Call
        assertTrue(task.prefixAwait)
        assertEquals(fn.target.start, parsed.facts.owners[task.arguments.single().start])
        assertEquals(-2, parsed.facts.owners[task.start])
        assertTrue(result.text.contains("load; load = _ENV.__nl_async(function"))
        assertEquals(result.editorText.indexOf("n - 1"), result.originalOffset(result.text.indexOf("n - 1")))
    }

    @Test fun contextualWordsAndLegacyAwaitStayCallable() {
        val code = "local async = 1 local await = function(x) return x end return await(async)"
        assertEquals("--!nelua\n$code", analyze(code).text)
        val result = analyze("local await = 1 local work = async function() return 1 end return await work()")
        assertTrue(result.text.contains("_ENV.__nl_await(("))
        val source = "--!nelua\nasync function work() return await('read') end await Task.all(work(), work())"
        val modern = NeLuaSource.analyze(source)
        assertTrue(modern.issues.toString(), modern.issues.isEmpty())
        assertTrue(modern.text.contains("await('read')"))
        assertTrue(SemanticChecks.modern(source, modern).none { it.kind == SemanticChecks.Kind.NAME })
    }

    @Test fun returnContractsApplyToAwaitedValuesAndCleanupCannotSuspend() {
        val fn = "async function f(): Int return 1 end "
        analyze(fn + "local n: Int = await f()")
        for (body in listOf(fn + "local n: String = await f()", fn + "defer await f()",
            fn + "try f() finally await f() end", "local f = 1 " + fn, "local async function () end")) {
            assertTrue(body, NeLuaSource.analyze("--!nelua\n$body").issues.isNotEmpty())
        }
        analyze("local M = {} async function M.load() return 1 end return await M.load() ?? 0")
    }
}
