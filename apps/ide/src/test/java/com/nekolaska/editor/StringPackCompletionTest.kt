package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import com.nekolaska.language.SemanticChecks
import org.junit.Assert.*
import org.junit.Test

class StringPackCompletionTest {
    private val engine = NativeCompletion()
    private fun rows(source: String) = engine.query("", "main.lua", source, source.length)?.rows.orEmpty()

    @Test fun stringAndTableFunctionsKeepDistinctSignatures() {
        val names = rows("return string.pa").map { it.label }.toSet()
        assertEquals(setOf("pack(format, ...)", "packsize(format)"), names)
        assertEquals("unpack(format, data, position)", rows("return string.un").single().label)
        assertEquals("pack(...)", rows("return table.pa").single().label)
        assertEquals("unpack(list, first, last)", rows("return table.un").single().label)
        assertFalse(rows("local string={}\nreturn string.pa").any { it.label.startsWith("pack") })
        assertTrue(rows("-- string.pa").isEmpty())
    }

    @Test fun binaryFormatAndPositionHintsRespectVariadicAndOptionalArguments() {
        assertEquals("format", rows("return string.packsize(").single().active)
        assertEquals("...", rows("return string.pack('<I2I2', 3, ").single().active)
        assertEquals("data", rows("return string.unpack('<I2', ").single().active)
        val last = rows("return string.unpack('<I2', data, ").single()
        assertEquals("position", last.active)
        assertTrue("可省略" in last.detail)
    }

    @Test fun standardLibraryCallsPreserveOpenResultsAndLocalShadowing() {
        val source = """
            local fmt = '<I2'
            local data = string.pack(fmt, 42)
            local size = string.packsize(fmt)
            local value, pos = string.unpack(fmt, data)
            return value, pos, size
        """.trimIndent()
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        val warnings = SemanticChecks.modern(source, result)
        assertTrue(warnings.toString(), warnings.isEmpty())
    }
}
