package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering
import org.junit.Assert.*
import org.junit.Test

class ModernIrTest {
    @Test fun menuHooksRequireOneFixedParameterOnlyOnGlobalDeclarations() {
        fun prepare(code: String) = Preparation.prepare(code, LuaLocalLowering.Dialect.APPLICATION)
        for (name in listOf("onCreateOptionsMenu", "onOptionsItemSelected")) {
            val code = "function $name(other) return false, true end"
            val input = prepare(code).input as CompilerInput.Locals
            val assignment = input.body.single() as Statement.AssignList
            val slot = assignment.targets.single() as Destination.MemberSlot
            assertTrue(slot.receiver is Value.Environment)
            assertEquals(name, slot.name)
            val fn = assignment.values.single() as Value.Lambda
            assertFalse(fn.async)
            assertEquals(1, fn.parameters.size)
            assertEquals(2, (fn.body.single() as Statement.Exit).values.size)
            for (args in listOf("", "x,y", "...", "x,...")) {
                val message = prepare("function $name($args) end").issue?.message.orEmpty()
                assertTrue(message, name in message && "参数" in message)
            }
            assertTrue(prepare("async $code").issue?.message.orEmpty().contains("同步"))
            assertNull(prepare("local async function $name() end").issue)
            assertNull(prepare("local $name\nfunction $name() end").issue)
            assertNull(prepare("local t = {}\nfunction t:$name(x, y) end").issue)
            assertNotNull(prepare("local function nested() $code end").issue)
        }
        assertNull(prepare("function onResume(extra) end").issue)
    }

    @Test fun backHookBindsOnlyTheSynchronousGlobalDeclaration() {
        fun prepare(code: String) = Preparation.prepare(code, LuaLocalLowering.Dialect.APPLICATION)
        val code = "function onBackPressed() return true, false end"
        val input = prepare(code).input as CompilerInput.Locals
        val assignment = input.body.single() as Statement.AssignList
        val slot = assignment.targets.single() as Destination.MemberSlot
        assertTrue(slot.receiver is Value.Environment)
        assertEquals("onBackPressed", slot.name)
        val fn = assignment.values.single() as Value.Lambda
        assertFalse(fn.async)
        assertEquals(2, (fn.body.single() as Statement.Exit).values.size)
        for (args in listOf("event", "...")) {
            val issue = prepare(code.replace("()", "($args)")).issue
            assertTrue(issue?.message.orEmpty().contains("无参"))
        }
        assertTrue(prepare("async $code").issue?.message.orEmpty().contains("同步"))
        assertNull(prepare("local async $code").issue)
        assertNull(prepare("local onBackPressed\nfunction onBackPressed(x) return x end").issue)
        assertNull(prepare("local t = {}\nfunction t.onBackPressed(x) return x end").issue)
        assertNotNull(prepare("local function nested() $code end").issue)
    }

    @Test fun noArtificialClosureOrTemporaryAcrossNilBranches() {
        val source = "--!nelua\nlocal t: table? = nil\nreturn t?.x ?? await('fallback')"
        val input = Preparation.prepare(source, LuaLocalLowering.Dialect.APPLICATION).input as CompilerInput.Locals
        val exit = input.body.last() as Statement.Exit
        val value = exit.values.single() as Value.Coalesce
        assertTrue(value.left is Value.SafeRead)
        assertEquals(Results.ONE, (value.right as Value.Await).results)
        val site = input.metadata.liveAcross.single()
        assertEquals(-1, site.functionOffset)
        assertEquals(0, site.temporaryCount)
        assertEquals(source.indexOf("await"), site.offset)
    }

    @Test fun compatibilityEmitterComposesCompoundAndNilMaps() {
        val source = "--!nelua\nlocal a = 1\nlocal b = {}\na += b?.n ?? 2\nreturn a"
        val lowered = LuaLocalLowering.lower(source, LuaLocalLowering.Dialect.APPLICATION)
        val code = lowered.code!!
        assertFalse("??" in code || "+=" in code || "?." in code)
        assertEquals(source.indexOf("return a"), lowered.originalOffset(code.indexOf("return a")))
        assertNull(lowered.originalOffset(code.indexOf("__nl")))
    }
}
