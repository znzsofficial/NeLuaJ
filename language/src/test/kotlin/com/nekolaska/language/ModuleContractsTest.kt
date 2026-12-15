package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModuleContractsTest {
    private fun checkModule(lib: String, body: String): List<String> {
        val index = ModuleContracts()
        fun add(name: String, text: String) {
            val result = index.analyze(name, "--!nelua\n$text")
            assertTrue(result.issues.toString(), result.issues.isEmpty())
        }
        add("main.lua", "local u=require('user')\n$body")
        add("user/init.lua", lib)
        return index.warnings()
    }

    @Test fun exportedMethodAndAsyncResultUseOriginalCallSite() {
        val lib = "local M={} async function M.load(flag: Boolean, n: Int = 1): Int return n end return M"
        val calls = checkModule(lib, "local x: String = await u.load(42)\nu.load()")
        assertEquals(calls.toString(), 3, calls.size)
        assertTrue(calls[0], "main.lua:3" in calls[0] && "boolean" in calls[0])
        assertTrue("返回 integer" in calls[1])
        assertTrue("实际传入 0" in calls[2])
        assertTrue(checkModule(lib, "local x: Int = await u.load(false, nil)").isEmpty())
    }

    @Test fun aliasesShadowingAndMutationDoNotCreateFalseMatches() {
        val prefix = "local function f(n: Int): Int return n end local M={} M.load=f "
        val call = "return u.load(false)"
        assertEquals(1, checkModule(prefix + "return M", call).size)
        for (extra in listOf("M.load=f", "local copy=M", "M[k]=f", "if flag then M.load=f end"))
            assertTrue(extra, checkModule(prefix + extra + " return M", call).isEmpty())
        for (extra in listOf("u.load=g", "local other=u", "local u={}", "u[k]=g"))
            assertTrue(extra, checkModule(prefix + "return M", "$extra $call").isEmpty())
    }

    @Test fun workerEntriesUseModuleParametersAndAwaitedResults() {
        val project = ModuleContracts()
        project.analyze("jobs/double.lua", "--!nelua\nreturn function(n: Int): Int return n * 2 end")
        project.analyze("main.lua", """--!nelua
            local bad: Boolean = await Task.request("worker", "jobs.double", "nine")
            local ok: Int = await Task.request("worker", "jobs.double", 9)
            await Task.request("worker", "missing")
            local Task = {}
            Task.request("worker", "local")
        """)
        val warnings = project.warnings()
        assertEquals(warnings.toString(), 3, warnings.size)
        assertTrue(warnings[0].contains("Worker jobs.double"))
        assertTrue(warnings.last().contains("Worker missing"))
    }
}
