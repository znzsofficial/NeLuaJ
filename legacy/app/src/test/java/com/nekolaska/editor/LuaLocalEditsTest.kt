package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class LuaLocalEditsTest {
    @Test fun renamePreservesCapturesFieldsShadowingAndUtf16() {
        val text = "-- 😀\r\nlocal x=1; do local x=x; print(x) end\r\nlocal function f() x=x+1 end; print(t.x,'x',x)"
        val plan = LuaLocalEdits.plan(text, text.lastIndexOf('x'), "total")!!
        val result = text.replaceRange(plan.start, plan.end, plan.replacement)
        assertEquals("-- 😀\r\nlocal total=1; do local x=total; print(x) end\r\nlocal function f() total=total+1 end; print(t.x,'x',total)", result)
        assertEquals(result.length-1, plan.caret)
        assertEquals(5, plan.lines.size)
    }

    @Test fun rejectCaptureOfGlobalsAndLocalsAndUnsupportedInput() {
        val code = "local x=1; do local y=2; print(x,z) end"
        for (name in listOf("x","y","z","end","a.b","_ENV","self","import","")) {
            assertNull(name, LuaLocalEdits.plan(code, 6, name))
        }
        for (text in listOf("local x=1; print(", "local x=1; local:y", "local x=1; "+ "print(x);".repeat(128),
                "print(x)", "local t={x=1}; print(t.x)")) {
            assertNull(text, LuaLocalEdits.plan(text, text.indexOf("x"), "total"))
        }
    }

    @Test fun explicitLocalAlongsideImportsKeepsImplicitBindings() {
        val text = "import 'java.io.File'; local x=1; print(File,x)"
        assertNull(LuaLocalEdits.plan(text, text.lastIndexOf("x"), "File"))
        assertNotNull(LuaLocalEdits.plan(text, text.lastIndexOf("x"), "total"))
        assertEquals("x", LuaLocalEdits.unused(text.substringBefore("; print")).single().name)
    }

    @Test fun unusedDoesNotRemoveSideEffectsOrRenameIntoAnotherBinding() {
        val code = "local value=call(); local other=2; print(_other)"
        val warnings = LuaLocalEdits.unused(code)
        assertEquals(listOf("value","other"), warnings.map { it.name })
        assertEquals("_value", warnings.first().replacement)
        assertNull(warnings.last().replacement)
        val fixed = code.replaceRange(warnings.first().start, warnings.first().end, "_value")
        assertTrue(fixed.startsWith("local _value=call()"))
        assertEquals(1, LuaLocalEdits.unused(fixed).size)
    }

    @Test fun unusedSkipsWritesClosuresDynamicEnvironmentsAndPartialCode() {
        for (text in listOf("local x=1; x=2", "local x=1; return function() return x end",
                "local x=1; print(", "local _x=1", "local x,y=1,2", "local _ENV={}; local x=1")) {
            assertTrue(text, LuaLocalEdits.unused(text).isEmpty())
        }
        assertEquals(32, LuaLocalEdits.unused((1..40).joinToString(";") { "local v$it=1" }).size)
    }
}
