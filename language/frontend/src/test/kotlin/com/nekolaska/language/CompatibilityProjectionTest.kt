package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class CompatibilityProjectionTest {
    private val small = "local x: Int? = nil\r\nreturn x ?? 7, nil\r\n--"
    private val near = small.padEnd(LuaLexer.MAX_BYTES - 12, 'a')

    @Test fun onlyRequestedOutputConsumesTheExpansionBudget() {
        val expanded = requireNotNull(NeLuaSource.preview(small).code)
        val bytes = expanded.toByteArray().size + near.length - small.length
        assertTrue(bytes > LuaLexer.MAX_BYTES)
        assertTrue(NeLuaSource.preview(near).error.orEmpty().contains("展开"))
        val over = near + "a".repeat(13)
        assertEquals(ModernLua.InputFailure.LIMIT, NeLuaSource.analyze(over).inputFailure)
        assertNull(NeLuaSource.preview(over).code)
        for (source in listOf(small, near)) {
            val result = NeLuaSource.analyze(source)
            assertTrue(result.issues.toString(), result.issues.isEmpty())
            assertEquals(source.length, result.editorText.length)
            assertEquals("Int?", result.semanticModel?.symbolAt(source.lastIndexOf('x'))?.displayType)
            assertEquals(1, result.parsed!!.typeAnalysisCount)
            assertFalse(result.expanded)
            val output = result.expand()
            assertSame(output, result.expand())
            assertEquals(if (source == small) expanded else null, output.code)
            assertTrue(result.issues.isEmpty())
        }
    }

    @Test fun exactUtf8OutputLimitStillMapsUtf16Positions() {
        val head = "-- 🌙\r\n" + small
        val room = LuaLexer.MAX_BYTES - requireNotNull(NeLuaSource.preview(head).code).toByteArray().size
        val source = head + "界".repeat(room / 3) + "a".repeat(room % 3)
        val output = NeLuaSource.analyze(source).expand()
        val code = requireNotNull(output.code)
        assertEquals(LuaLexer.MAX_BYTES, code.toByteArray().size)
        assertEquals(source.indexOf('7'), output.originalOffset(code.indexOf('7')))
        assertEquals(source.length, output.originalOffset(code.length))
        val extra = NeLuaSource.analyze(source + "a")
        assertTrue(extra.issues.isEmpty())
        assertNull(extra.expand().code)
        assertNull(extra.originalOffset(0))
    }
}
