package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ContainerCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()
    private val head = "-- 🐾\r\ntype Row = { name: String, count: Int }\n"

    private fun rows(code: String): List<NativeCompletion.Row> {
        val caret = code.indexOf('|')
        return engine.query("", "main.lua", code.removeRange(caret, caret + 1), caret)?.rows.orEmpty()
    }

    @Test fun annotationNamesUseTypeDeclarationsAndOriginalOffsets() {
        val file = temp.newFile("main.lua")
        val code = head + "type Page = { rows: Map<String, Row?[]>?, next: Row[] }\n" +
            "local Row = 1\nlocal function copy(xs: Row[]): Map<String,Row> return {} end\n" +
            "local data: Map<String, -- comment\n Map<Int, Row?[]>?> = {}\n" +
            "local external: pkg.Row[] = {}\nreturn Row"
        val def = code.indexOf("Row")
        val spans = ModernHighlight(code).scan { false }
        val uses = Regex("Row").findAll(code).map { it.range.first }.toList()
        fun target(at: Int) = LuaDefinitions.resolve(temp.root, file, code, at + 1)?.offset
        for (i in listOf(1, 2, 4, 5, 6)) {
            val use = uses[i]
            assertEquals(def, target(use))
            val span = spans.single { it.start == use }
            assertEquals(LuaHighlight.Kind.KEYWORD, span.kind)
            assertEquals(def, span.binding)
        }
        assertNull(target(uses[7]))
        assertEquals(uses[3], spans.single { it.start == uses.last() }.binding)
    }

    @Test fun nullableMapSuffixDoesNotOpenAConditionalDuringRecovery() {
        val declaration = head + "local data: Map<String, Row?[] >? = read()\n"
        assertEquals("Map<String,Row?[]>?", rows(declaration + "return da|").single { it.label == "data" }.valueType)
        val loop = head + "local rows: Map<String, Row>? = read()\nif rows then\nfor key, item in pairs(rows) do\n  "
        assertTrue(rows(loop + "item.na|").any { it.label == "name" })
        assertEquals("Row", rows(loop + "it|").single { it.label == "item" }.valueType)
    }

    @Test fun partiallyTypedLoopMembersKeepTheOriginalEditAndDiagnostics() {
        for ((type, iterator) in listOf("Row[]" to "ipairs", "Map<String,Row?>" to "pairs")) {
            val loop = head + "local rows: $type = {}\nfor key, item in $iterator(rows) do\n  "
            for (tail in listOf("item.|", "item.na|", "item.na|\nend", "print(item.na|", "return item.na|\nend")) {
                val code = loop + tail
                val edit = requireNotNull(rows(code).single { it.label == "name" }.replacement)
                assertEquals(code.lastIndexOf("item.") + 5, edit.start)
                assertEquals(code.indexOf('|'), edit.end)
                assertEquals("name", edit.text)
            }
            val text = loop + "item.na"
            val doc = SourceSnapshot("main.lua", 1, text)
            assertTrue(engine.query("", doc.path, text, text.length, snapshot = doc)!!.rows.any { it.label == "name" })
            assertNotNull(doc.analysis.issues.firstOrNull())
            assertEquals(if (iterator == "ipairs") "integer" else "string",
                rows(loop + "print(ke|) end").single { it.label == "key" }.valueType)
            assertFalse(rows(loop + "local item = {}\nreturn item.na| end").any { it.label == "name" })
            assertFalse(rows(loop + "item.name=nil\nreturn item.na| end").any { it.label == "name" })
        }
    }

    @Test fun lookupNeedsANilGuardAndDoesNotExposeJavaMembers() {
        val code = head + "local rows: Map<String, Row> = {}\nlocal item = rows['a']\n"
        assertEquals("Row?", rows(code + "return it|").single { it.label == "item" }.valueType)
        assertFalse(rows(code + "return item.na|").any { it.label == "name" })
        assertTrue(rows(code + "if item ~= nil then return item.na| end").any { it.label == "name" })
        assertTrue(rows(code.replace("rows['a']", "rows.a") + "if item then return item.na| end").any { it.label == "name" })
        assertTrue(rows(code + "if item then\n  item.na|").any { it.label == "name" })
        assertFalse(rows(code + "return rows.ge|").any { it.label.startsWith("get(") })
        assertFalse(rows(head + "local rows: Row[] = {}\nreturn rows.le|").any { it.label == "length" })
    }
}
