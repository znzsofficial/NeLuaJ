package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FunctionCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()
    private val head = "-- 🐾\r\ntype Row = { name: String, count: Int }\n"
    private val callback = head + "local function run(fetch: (Int, String?) -> (Boolean, Row)): ()\n"

    private fun rows(code: String): List<NativeCompletion.Row> {
        val caret = code.indexOf('|')
        return engine.query("", "main.lua", code.removeRange(caret, caret + 1), caret)?.rows.orEmpty()
    }

    @Test fun nestedTypesKeepTheirSpellingAndBindToShapesInsteadOfLocals() {
        val file = temp.newFile("main.lua")
        val code = head + "local Row = 1\n" +
            "local function run(fetch: ((Row) -> (), Map<String, -- comment\n Row[]>) -> (Int, Row)): (Int, Row)\n" +
            "  local invoke = fetch\n  local id, item = invoke(send, {})\n  return id, item\nend\nreturn Row"
        val spans = ModernHighlight(code).scan { false }
        fun checkBinding(use: Int, declaration: Int) {
            assertEquals(declaration, spans.single { it.start == use }.binding)
            assertEquals(declaration, LuaDefinitions.resolve(temp.root, file, code, use + 1)?.offset)
        }
        val uses = Regex("Row").findAll(code).map { it.range.first }.toList()
        for (use in uses.drop(2).dropLast(1)) {
            assertEquals(LuaHighlight.Kind.KEYWORD, spans.single { it.start == use }.kind)
            checkBinding(use, uses.first())
        }
        checkBinding(uses.last(), uses[1])
        checkBinding(code.lastIndexOf("fetch"), code.indexOf("fetch"))
        checkBinding(code.lastIndexOf("item"), code.indexOf("item"))
        val probe = code.substringBefore("  local id") + "  print(fe|"
        assertEquals("((Row)->(),Map<String,Row[]>)->(Int,Row)", rows(probe).single { it.label == "fetch" }.valueType)
    }

    @Test fun callbackResultsSurviveUnfinishedBlocksAndCalls() {
        assertEquals("(Int,String?)->(Boolean,Row)", rows(callback + "print(fe|").single { it.label == "fetch" }.valueType)
        val body = callback + "local ok, item = fetch(1, nil)\n"
        assertEquals("Row", rows(body + "print(it|").single { it.label == "item" }.valueType)
        for (tail in listOf("item.|", "item.na|", "print(item.na|", "item.na|\nend", "print(item.na|)\nend")) {
            val code = body + tail
            val edit = requireNotNull(rows(code).single { it.label == "name" }.replacement)
            assertEquals(code.lastIndexOf("item.") + 5, edit.start)
            assertEquals(code.indexOf('|'), edit.end)
            assertEquals("name", edit.text)
        }
        val doc = SourceSnapshot("main.lua", 1, body + "item.na")
        assertTrue(engine.query("", doc.path, doc.source, doc.source.length, snapshot = doc)!!.rows.any { it.label == "name" })
        assertTrue(doc.analysis.issues.isNotEmpty())
    }

    @Test fun localCallbacksAndExactReturnsFollowLuaSlotAdjustment() {
        val local = head + "local fetch: (Int, String?) -> (Boolean, Row) = read()\n"
        val exact = head + "local function fetch(): (Int, Row) return 1, read() end\n"
        for ((before, call) in listOf(local to "fetch(1, nil)", exact to "fetch()")) {
            fun offersName(binding: String, receiver: String = "item") =
                rows(before + "local $binding\nreturn $receiver.na|").any { it.label == "name" }
            assertTrue(offersName("ok, item = $call"))
            assertTrue(offersName("first, ok, item = 0, $call"))
            assertFalse(offersName("ok, item = $call", "ok"))
            assertFalse(offersName("ok, item = ($call)"))
            assertFalse(offersName("ok, item = $call, nil"))
            assertFalse(offersName("ok, item = $call\nlocal item = {}"))
            assertFalse(offersName("ok, item = $call\nitem.name = nil"))
        }
        val empty = head + "local function notify(): () end\nlocal item = notify()\n"
        assertFalse(rows(empty + "return item.na|").any { it.label == "name" })
    }
}
