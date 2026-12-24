package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ApplicationGraphTest {
    @Test fun moduleNamesRatherThanPhysicalPathsDetermineOrder() {
        val paths = listOf("main.lua", "lib/b.lua", "lib/init.lua", "lib/a.lua")
        val graph = ApplicationGraph(paths)
        assertTrue(graph.problems.isEmpty())
        assertEquals(listOf("lib", "lib.a", "lib.b", "main"), graph.modules.keys.toList())
        assertEquals(graph.index(), ApplicationGraph(paths.reversed()).index())
        assertEquals("lib/init.lua\nlib/a.lua\nlib/b.lua\nmain.lua\n", graph.index())
        assertNull(graph.dependency("lib"))
        assertNotNull(graph.dependency("Lib"))
        assertNotNull(graph.dependency("lib.init"))
        assertNotNull(graph.dependency(null))
        val initNames = ApplicationGraph(listOf("main/init.lua", "init.lua", "user/INIT.lua"))
        assertTrue(initNames.problems.isEmpty())
        assertEquals(listOf("init", "main", "user.INIT"), initNames.modules.keys.toList())
    }

    @Test fun invalidAndAmbiguousIdentitiesNeverPublishAnIndex() {
        for (extra in listOf("lib/init.lua", "LIB/init.lua", "Lib.lua", "../lib.lua", "assets/test.lua", null)) {
            val graph = ApplicationGraph(listOf("main.lua", "lib.lua", extra))
            assertTrue(extra, graph.problems.isNotEmpty())
            assertThrows(IllegalStateException::class.java) { graph.index() }
        }
        assertTrue(ApplicationGraph(listOf("lib.lua")).problems.isNotEmpty())
        assertTrue(ApplicationGraph(List(129) { "mod$it.lua" }).problems.isNotEmpty())
    }

    @Test fun budgetCountsUtf8AndNeverChargesRejectedInputs() {
        val budget = ApplicationGraph.Budget()
        assertFalse(budget.take("\uD800"))
        assertFalse(budget.take("文".repeat(50000)))
        assertFalse(budget.take(-1))
        assertFalse(budget.take(LuaLexer.MAX_BYTES + 1))
        repeat(ApplicationModules.MAX_BYTES / LuaLexer.MAX_BYTES) {
            assertTrue(budget.take(LuaLexer.MAX_BYTES))
        }
        assertFalse(budget.take(1))
    }
}
