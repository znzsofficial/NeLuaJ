package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class InterpolationTest {
    @Test fun expressionsKeepOffsetsAndImports() {
        val input = "--!nelua\r\nreturn $\"😃 {require('data').name ?? 'guest'}\""
        val result = NeLuaSource.analyze(input)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(input.length, result.editorText.length)
        assertEquals(input.indexOf("require"), result.originalOffset(result.text.indexOf("require")))
        val dependency = ApplicationModules.imports(result.parsed!!).single()
        assertEquals("data", dependency.module)
        assertEquals(2, dependency.line)
    }

    @Test fun malformedHolesAndTypeConflictsAreRejected() {
        for (s in listOf("$\"{}\"", "$\"{x\"", "$\"single }\"", "$\"{x,y}\"", "$\"{1+}\""))
            assertTrue(s, ModernLua.analyze("return $s").issues.isNotEmpty())
        assertTrue(NeLuaSource.analyze("--!nelua\nlocal n: Int = $\"{1}\"").issues.isNotEmpty())
        assertTrue(ModernLua.analyze("return '$\"{bad}\"' -- $\"{").issues.isEmpty())
    }
}
