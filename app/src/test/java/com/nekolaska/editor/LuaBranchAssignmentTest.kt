package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class LuaBranchAssignmentTest {
    private fun items(code: String): List<String> {
        val result = LuaJavaCompletion.complete(code, code.length)
        return if (result.isnil()) emptyList() else
            (1..result.length()).map { result.get(it).get("insert").checkjstring() }
    }

    @Test fun completeBranchesReplaceTheInitializer() {
        val choice = "if a then x={id=1,a=true}; elseif b then x={id=2,b=true} else x={id=3} end; "
        assertEquals(listOf("id"), items("local x={old=1}; " + choice + "x."))
        assertEquals(listOf("id"), items("local function f() local x; " + choice + "print(x."))
        assertEquals(listOf("name"), items("local x; if a then x={user={name='a'}} " +
            "else x={user={name='b',age=1}} end; x.user."))
    }

    @Test fun noSpeculationAcrossEffectsAndPartialBranches() {
        val head = "local x={old=1}; if a then x={id=1} "
        for (tail in listOf("end", "else x=nil end", "else local x={id=1} end",
                "else x={id=2}; x={} end", "else x={id=2} end; x[k]=nil",
                "else x={id=2} end; local y=x; y.id=nil", "else x={id=2} end; consume(x)",
                "else x={id=2} end; local function mutate() x={} end",
                "else x={id=2} end; goto skip; ::skip::", "else x={id=2} end; x, y={},{}")) {
            assertTrue(tail, items(head + tail + "; x.").isEmpty())
        }
        assertTrue(items("local x; while ok do if a then x={id=1} else x={id=2} end end; x.").isEmpty())
    }

    @Test fun returnedLocalsAreCheckedTogether() {
        val head = "local function make() if flag then local a={ok=1}; return a " +
            "else local b={ok=2}; return b end end; local x=make(); "
        assertEquals(listOf("ok"), items(head + "x."))
        assertTrue(items(head + "local y=x; consume(y); x.").isEmpty())
    }

    @Test fun javaInstancesMustAgree() {
        val head = "import 'java.io.File'; import 'java.lang.Thread'; local x; if a then x=File('a') else x="
        val tail = " end; x.getNa"
        assertEquals(listOf("getName()"), items(head + "File('b')" + tail))
        for (other in listOf("nil", "File", "Thread()", "other()", "File('b') or nil")) {
            assertTrue(other, items(head + other + tail).isEmpty())
        }
    }
}
