package com.nekolaska.ide

import org.junit.Assert.*
import org.junit.Test

class DebugFrameTest {
    @Test fun simpleKeysStayCompactAndNumericKeysKeepTheirIdentity() {
        fun name(key: String) = DebugLocal(key, "string", "v").displayName()
        assertEquals("nested", name("[\"nested\"]"))
        for (key in listOf("[1]", "[\"1\"]", "[\"a.b\"]", "[\"two words\"]")) assertEquals(key, name(key))
    }
    @Test fun changesRequireSameInvocationAndDeclaration() {
        val first = DebugFrame("lib/a.lua", 3, listOf(DebugLocal("n", "integer", "41")), 7, listOf(1))
        val next = first.copy(line = 4, locals = listOf(DebugLocal("n", "integer", "42")))
        assertEquals(setOf(0), DebugFrame.changes(listOf(first), listOf(next)))
        assertTrue(DebugFrame.changes(listOf(first), listOf(next.copy(invocation = 8))).isEmpty())
        assertTrue(DebugFrame.changes(listOf(first), listOf(next.copy(declarations = listOf(2)))).isEmpty())
        assertTrue(DebugFrame.changes(listOf(first), listOf(next.copy(declarations = emptyList()))).isEmpty())
        assertTrue(DebugFrame.changes(emptyList(), listOf(next)).isEmpty())
    }

    @Test fun previewIsNeverParsedAsAnotherVariable() {
        val value = "first\nsecond  =  2"
        val frame = DebugProtocol.decode("main.lua:1", listOf("1", "0", "0", "s", "string", value, "0", "unfinished"))
        assertTrue(frame.truncated)
        assertEquals(listOf(DebugLocal("s", "string", value)), frame.locals)
    }

    @Test fun nestedFieldsAreSeparateFromLocalsAndMalformedTreesAreRejected() {
        val root = listOf("item", "table", "{}", "1")
        val leaf = listOf("[1]", "string", "x, y = 3", "0")
        val header = listOf("5", "0", "0")
        val frame = DebugProtocol.decode("a.lua:2", header + root + root + leaf + "1" + leaf)
        assertEquals(frame, DebugProtocol.decode(frame.site, DebugProtocol.encode(frame)))
        assertEquals(2, frame.locals.size)
        assertEquals(frame.locals.last(), frame.locals.first().children.single().children.single())
        for (bad in listOf(root, root + root + root + leaf, listOf("x", "table", "{}", "65536")))
            assertTrue(DebugProtocol.decode("a.lua:2", header + bad).locals.isEmpty())
    }

    @Test fun wireBudgetDropsWholeTreesAndSignalsTruncation() {
        val item = DebugLocal("x", "table", "{}", List(8) { DebugLocal("[$it]", "string", "a".repeat(90)) })
        val frame = DebugFrame("a.lua", 5, List(16) { item }, 4, (1..16).toList())
        val decoded = DebugProtocol.decode(frame.site, DebugProtocol.encode(frame))
        assertTrue(decoded.truncated)
        assertTrue(decoded.locals.size in 1..15)
        assertTrue(decoded.locals.all { it == item })
        assertEquals(frame.declarations.take(decoded.locals.size), decoded.declarations)
    }
}
