package org.luaj

import org.junit.Assert.assertTrue
import org.junit.Test
import org.luaj.lib.jse.JsePlatform

class LuaTableCopyTest {
    @Test fun copiesBetweenTablesAndListsWithTheExistingRangeRules() {
        checkLua("""
            local source = {}
            source[1], source[2], source[3] = 10, 20, 30
            local destination = []
            assert(table.copy(source, 1, 2, destination) == destination)
            assert(table.concat(destination, ",") == "10,20")

            local list = [5, 6, 7, 8]
            assert(table.copy(source, -2, -1, list, 2) == list)
            assert(table.concat(list, ",") == "5,20,30,8")
            assert(table.concat(table.copy(list, 2, 2, {}), ",") == "20")
            assert(table.concat(source, ",") == "10,20,30")

            local sparse = [11, 22, 33, 44, 55]
            sparse[2] = nil
            table.copy(sparse, 1, 3, list)
            assert(list[1] == 11 and list[2] == nil and list[3] == 33 and list[4] == 8)
        """.trimIndent())
    }

    @Test fun overlappingListCopyReadsOriginalValuesAndCanExtendTheTail() {
        checkLua("""
            local a = [10, 20, 30, 40]
            table.copy(a, 1, 3, a, 2)
            assert(table.concat(a, ",") == "10,10,20,30")

            local b = [10, 20, 30]
            table.copy(b, 1, 3, b, 3)
            assert(table.concat(b, ",") == "10,20,10,20,30")

            local c = [10, 20, 30, 40]
            table.copy(c, 2, 4, c, 1)
            assert(table.concat(c, ",") == "20,30,40,40")
        """.trimIndent())
    }

    @Test fun copyDoesNotBypassAConstTableAndEmptyRangesRemainNoOps() {
        checkLua("""
            local source = {10, 20, 30, 40}
            local destination = table.const({100, 200, 300, 400})
            assert(table.copy(source, 3, 2, destination) == destination)
            assert(not pcall(table.copy, source, 1, 2, destination, 1))
            assert(table.concat(destination, ",") == "100,200,300,400")
        """.trimIndent())
    }

    private fun checkLua(source: String) {
        val globals = JsePlatform.sandboxGlobals()
        assertTrue(globals.load("$source\nreturn true", "@table-copy.lua").call().checkboolean())
    }
}
