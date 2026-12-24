package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class FunctionModuleTest {
    private fun warnings(body: String, library: String): List<String> {
        val graph = ModuleContracts()
        fun add(path: String, source: String) {
            val (result, facts) = ModuleContracts.Contribution.analyze(path, "--!nelua\n$source")
            assertTrue(result.issues.toString(), result.issues.isEmpty())
            facts.link(graph)
        }
        add("main.lua", "local m=require('lib')\n$body")
        add("lib.lua", library)
        return graph.warnings()
    }

    @Test fun tupleChecksEachReturnExpressionAndExpandsOnlyTheBareTail() {
        val issues = warnings("""
            local function forward():(Boolean,Int,Boolean) return true,m.pair() end
            local function grouped():(Int,Int) return m.pair(),(m.pair()) end
            local function split():(String,Boolean) return m.pair(),(m.pair()) end
            local a,b=m.pair()
            local function saved():(Int,String) return a,b end
        """, "return {pair=function():(Int,String?) return dynamic() end}")
        assertEquals(issues.toString(), 4, issues.size)
        assertTrue(issues.first().contains("第 2 个返回值为 string?，此处需要 boolean"))
        assertEquals(2, issues.count { "返回 integer" in it })
        assertTrue(issues.last().contains("string?，此处需要 string"))
    }

    @Test fun zeroReturnsDifferFromNilInTailAndScalarPositions() {
        val issues = warnings("""
            local function bad():() return m.one() end
            local function short():(Int,String?) return 1,m.none() end
            local function ok():() return m.none() end
            m.take(m.none())
            m.take((m.none()))
            m.take(m.one())
            local badValue:String=m.none()
        """, """
            return {none=function():() return end, one=function():(nil) return nil end,
                    take=function(x:Int) end}
        """)
        assertEquals(issues.toString(), 6, issues.size)
        assertTrue("需要返回 0 个值，实际返回 1 个" in issues[0])
        assertTrue("需要返回 2 个值，实际返回 1 个" in issues[1])
        assertTrue("实际传入 0 个" in issues[2])
        assertEquals(2, issues.count { "实际为 nil" in it })
        assertTrue("返回 nil" in issues.last())
    }

    @Test fun portableSlotsReachAssignmentsAndArgumentsWithoutComparingLocalNamesOrCallbacks() {
        val issues = warnings("""
            local a:Other,b:(String)->(Int),c:Boolean=m.read()
            m.take(m.read())
        """, """
            return {read=function():(Row,(Int)->(String),String?) return dynamic() end,
                    take=function(a:Other,b:(String)->(Int),c:String) end}
        """)
        assertEquals(issues.toString(), 2, issues.size)
        assertTrue("第 3 个返回值为 string?" in issues[0])
        assertTrue("第 3 个参数需要 string，实际为 string?" in issues[1])
    }

    @Test fun openTailChecksTheKnownPrefixWithoutAssumingItsLength() {
        val issues = warnings("""
            local function forward():(String,Int) return m.read() end
            m.take(m.read())
        """, "return {read=function(...) return true,... end, take=function(x:Boolean,y:Int) end}")
        assertEquals(issues.toString(), 1, issues.size)
        assertTrue("返回 boolean，此处需要 string" in issues.single())
    }
}
