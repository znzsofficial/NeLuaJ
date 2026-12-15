package com.nekolaska.compiler

import com.nekolaska.editor.LuaLocalLowering
import org.junit.Assert.*
import org.junit.Test

class ModernIrTest {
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
