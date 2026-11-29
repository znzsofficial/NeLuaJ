package com.nekolaska.mcp.server

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpProjectChecksTest {
    private val path = "res/layout/in-memory.lua"
    private val version = "0123456789abcdef".repeat(4)

    @Test fun syntaxAcceptsEmptySourceAndCompilesLuaJppWithoutRunningIt() {
        for (source in listOf("", "local add = lambda a,b -> a+b\nerror('must not run')")) {
            val report = checkProjectSyntax(path, version, source)
            assertEquals(path, report.getString("path"))
            assertEquals(version, report.getString("version"))
            assertFalse(report.getBoolean("hasErrors"))
            assertTrue(report.getBoolean("complete"))
            assertEquals(0, report.getJSONArray("diagnostics").length())
        }
    }

    @Test fun syntaxAndLayoutSourceErrorsKeepCompilerLineAndBoundedText() {
        val source = "return {TextView\n ${"token".repeat(300)}=true}"
        val syntax = checkProjectSyntax(path, version, source)
        val layout = checkProjectLayout(path, version, source, "")
        for ((report, messageField) in listOf(syntax to "message", layout to "actual")) {
            assertTrue(report.getBoolean("hasErrors"))
            assertFalse(report.getBoolean("complete"))
            val diagnostic = report.getJSONArray("diagnostics").getJSONObject(0)
            assertEquals("error", diagnostic.getString("severity"))
            assertEquals(2, diagnostic.getInt("line"))
            val message = diagnostic.getString(messageField)
            assertTrue(message, message.contains("'}' expected"))
            assertTrue(message.length <= 500)
        }
    }

    @Test fun layoutAcceptsLiteralWithKnownParentWithoutRunningSource() {
        val report = checkProjectLayout(path, version, """
            import 'android.widget.TextView'
            error('must not run')
            return { TextView, layout_weight=1, text='OK' }
        """.trimIndent(), "LinearLayout")

        assertEquals(path, report.getString("path"))
        assertEquals(version, report.getString("version"))
        assertFalse(report.getBoolean("hasErrors"))
        assertTrue(report.getBoolean("complete"))
        assertEquals(0, report.getJSONArray("diagnostics").length())
    }

    @Test fun layoutKeepsLocationsAndCountsWhenAChildIsDynamic() {
        val report = checkProjectLayout(path, version, """
            return { LinearLayout,
              { TextView,
                textSzie='16sp' },
              require('child')
            }
        """.trimIndent(), "")

        assertTrue(report.getBoolean("hasErrors"))
        assertFalse(report.getBoolean("complete"))
        assertFalse(report.getBoolean("truncated"))
        assertEquals(1, report.getInt("errors"))
        assertEquals(1, report.getInt("unknowns"))
        val diagnostics = report.getJSONArray("diagnostics")
        val typo = diagnostics.getJSONObject(0)
        assertEquals("UNKNOWN_PROPERTY", typo.getString("code"))
        assertEquals("textSzie", typo.getString("property"))
        assertEquals(3, typo.getInt("line"))
        assertEquals(5, typo.getInt("column"))
        assertEquals("DYNAMIC_CHILD", diagnostics.getJSONObject(1).getString("code"))
        assertEquals("unknown", diagnostics.getJSONObject(1).getString("severity"))
    }

    @Test fun layoutBoundsDiagnosticsWithoutLosingTotalCounts() {
        val longProperty = "x".repeat(2_000)
        val remainingProperties = (1..100).joinToString(",") { "unknownProperty$it=true" }
        val source = "return { TextView, $longProperty=true, $remainingProperties }"
        val report = checkProjectLayout(path, version, source, "")

        assertTrue(report.getBoolean("truncated"))
        assertFalse(report.getBoolean("complete"))
        assertEquals(101, report.getInt("errors"))
        assertEquals(0, report.getInt("unknowns"))
        val diagnostics = report.getJSONArray("diagnostics")
        assertEquals(100, diagnostics.length())
        assertTrue(diagnostics.getJSONObject(0).getString("property").length <= 500)
    }
}
