package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class LuaAssignmentFlowTest {
    private fun items(code: String): List<String> {
        val rows = LuaJavaCompletion.complete(code, code.length)
        if (rows.isnil()) return emptyList()
        return (1..rows.length()).map { rows.get(it).get("insert").checkjstring() }
    }

    @Test fun eachPathKeepsOnlyItsLastWrite() {
        val branch = "if a then local t=2; x={stale=1}; x={id=1,left=true}; print(t) " +
            "else x={id=2}; if b then x={id=3,right=1} end end; "
        assertEquals(listOf("id"), items("local x; " + branch + "x."))
        assertEquals(listOf("fresh"), items("local x; " + branch + "x={fresh=true}; x."))
        assertEquals(listOf("id"), items("local x; " + branch + "if c then x={id=4} end; x."))
    }

    @Test fun earlyReturnsDoNotJoinTheContinuingPaths() {
        val function = "local function f() local x; "
        assertEquals(listOf("id"), items(function +
            "if a then x={stale=1}; return else if b then return end; x={id=1} end; print(x."))
        assertEquals(listOf("id"), items(function +
            "if a then x={stale=1}; return end; x={id=1}; print(x."))
        val java = "import 'java.io.File'; " + function +
            "if a then x=nil; return elseif b then x=File('a') else local t=1; x=File('b') end; "
        assertEquals(listOf("getName()"), items(java + "print(x.getNa"))
    }

    @Test fun everyPossibleWriteMustHaveAnUnderstoodPath() {
        for (branch in listOf("if b then x={id=1} end", "local x={id=2}",
                "while b do x={id=2} end", "local f=function() x={id=2} end",
                "x={id=2}; local function f() x={} end", "x,y={id=2},1", "x={id=2}; x+=1",
                "try x={id=2} catch x={id=3} end", "x={id=2}; do local y=x; y.id=nil end",
                "x={id=2}; x[k]=nil", "x={id=2}; call(x)")) {
            val source = "local x; if a then x={id=1} else $branch end; x."
            assertTrue(branch, items(source).isEmpty())
        }
    }

    @Test fun pathsAndStatementsAreBounded() {
        fun branches(count: Int) = "local x; if a then x={id=1} " +
            "elseif b then x={id=2} ".repeat(count - 2) + "else x={id=3} end; x."
        assertEquals(listOf("id"), items(branches(16)))
        assertTrue(items(branches(17)).isEmpty())
        assertTrue(items("local x; if a then " + "print(1);".repeat(256) +
            "x={id=1} else x={id=2} end; x.").isEmpty())
    }
}
