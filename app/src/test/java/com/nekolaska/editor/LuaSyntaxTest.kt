package com.nekolaska.editor

import com.nekolaska.editor.LuaSyntax.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LuaSyntaxTest {
    @Test fun acceptsDialectAndNeverInvokesTheChunk() {
        val source = "\uFEFF-- 中文 😀\r\n" +
            "local Tasks = require 'missing.module'\r\n" +
            "?a Tasks.load() else error('must not run')"
        val result = LuaSyntax.check(source)
        assertEquals(result.message, Status.OK, result.status)
        assertEquals(0, result.line)
        assertEquals("", result.message)
    }

    @Test fun reportsOneBasedLinesWithoutStackOrPreviousErrors() {
        val result = LuaSyntax.check("-- 中文 😀\r\nlocal a = 2\r\nlocal b = )")
        assertEquals(result.message, Status.ERROR, result.status)
        assertEquals(result.message, 3, result.line)
        assertTrue(result.message.isNotBlank())
        assertFalse(result.message.contains("stack traceback"))
        assertFalse(result.message.contains("editor.lua"))
        assertEquals(Status.OK, LuaSyntax.check("local b = 3").status)
        assertEquals(Status.OK, LuaSyntax.check("").status)
    }

    @Test fun unfinishedSourceAndLongTokensAreBoundedDiagnostics() {
        for (source in listOf("local value =", "--[==[ unfinished", "local " + "x".repeat(2000) + " = )")) {
            val result = LuaSyntax.check(source)
            assertEquals(result.message, Status.ERROR, result.status)
            assertEquals(result.message, 1, result.line)
            assertTrue(result.message.length in 1..500)
        }
    }

    @Test fun refusesBinaryAndMalformedOrOversizeInputWithoutCompilingAPrefix() {
        val limit = LuaSyntax.MAX_BYTES
        assertEquals(Status.OK, LuaSyntax.check("--" + "a".repeat(limit - 2)).status)
        for (source in listOf(
            "\u001bLua", "\uFEFF\u001bLua", "-- \u0000", "-- \uD800", "-- \uDC00",
            ")".repeat(limit + 1), "--" + "中".repeat(limit / 3 + 1),
            "\uFEFF--" + "a".repeat(limit - 4)
        )) {
            val result = LuaSyntax.check(source)
            assertEquals(Status.UNAVAILABLE, result.status)
            assertEquals(0, result.line)
        }
    }
}
