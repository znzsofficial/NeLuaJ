package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ImportedTypeCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()
    private val main by lazy { temp.newFile("main.lua") }
    private val export = "-- 🐾\r\ntype Hidden = { secret: String }\n" +
        "export type Row = { name: String, count: Int, child: Hidden }\n"
    private val cards by lazy { temp.newFile("cards.lua").apply { writeText(export) } }
    private val head = "-- 🐾\r\nimport type \"cards.Row\" as Item\n"

    private fun query(code: String, drafts: Map<File, String> = emptyMap()): NativeCompletion.Result? {
        val caret = code.indexOf('|')
        return engine.query(temp.root.path, main.path, code.removeRange(caret, caret + 1), caret, overlays = drafts)
    }

    @Test fun aliasesPathsAndAnnotationsNavigateToDraftWhileValuesStayLocal() {
        val draft = "-- another 🐾\n$export"
        val overlays = mapOf(cards to draft)
        val code = head + "local Item = 1\nlocal xs: Map<String, Item[]> = {}\nlocal x: pkg.Item = read()\nreturn Item"
        val spans = ModernHighlight(code).scan { false }
        fun span(at: Int) = spans.single { it.start == at }
        fun target(at: Int) = LuaDefinitions.resolve(temp.root, main, code, at + 1, overlays)
        val uses = Regex("Item").findAll(code).map { it.range.first }.toList()
        for (at in listOf(code.indexOf("cards"), uses[0], uses[2])) {
            val hit = requireNotNull(target(at))
            assertEquals(cards.path, hit.path)
            assertEquals(draft.indexOf("Row"), hit.offset)
            assertEquals(LuaDefinitions.read(cards, overlays = overlays)?.version, hit.version)
        }
        for (word in listOf("import", "type", "as", "Item"))
            assertEquals(LuaHighlight.Kind.KEYWORD, span(code.indexOf(word)).kind)
        assertEquals(uses[0], span(uses[2]).binding)
        assertEquals(-1, span(uses[3]).binding)
        assertNull(target(uses[3]))
        assertEquals(uses[1], target(uses.last())?.offset)
        assertEquals(uses[1], span(uses.last()).binding)
        val published = ModernHighlight(export).scan { false }
        assertEquals(LuaHighlight.Kind.KEYWORD, published.single { it.start == export.indexOf("export") }.kind)
    }

    @Test fun unfinishedMembersAndKeysKeepOriginalOffsetsAndRequireFreshVersions() {
        val draft = export.replace("name:", "nickname:")
        val overlays = mapOf(cards to draft)
        val body = head + "local function show(item: Item)\n  "
        for (tail in listOf("item.|", "item.ni|", "print(item.ni|", "return item.ni|\nend")) {
            val code = body + tail
            val result = requireNotNull(query(code, overlays))
            val row = result.rows.single { it.label == "nickname" }
            assertFalse(result.rows.any { it.label == "name" })
            assertTrue(result.needsValidation)
            assertFalse(result.validate())
            assertFalse(result.validate(mapOf(cards to draft + "\n")))
            assertTrue(result.validate(overlays))
            val edit = requireNotNull(result.replacementPlan(row, main.path, code.replace("|", ""), code.indexOf('|')))
            assertEquals(code.lastIndexOf("item.") + 5, edit.start)
            assertEquals(code.indexOf('|'), edit.end)
            assertEquals("nickname", edit.text)
        }
        val keys = requireNotNull(query(head + "local item: Item = { count = 1, ni|", overlays))
        assertEquals("nickname = ", keys.rows.single { it.label == "nickname" }.replacement?.text)
        assertTrue(keys.validate(overlays))
    }

    @Test fun defaultNameAndImportPathUseOnlyUniquePublicExports() {
        assertTrue(cards.isFile)
        val code = "import type 'cards.Row'\nlocal item: Row = read()\nreturn item.na|"
        val result = requireNotNull(query(code))
        assertTrue(result.rows.any { it.label == "name" })
        assertTrue(result.validate())
        val spans = ModernHighlight(code.dropLast(1)).scan { false }
        assertEquals(code.indexOf('\''), spans.single { it.start == code.lastIndexOf("Row") }.binding)
        for (path in listOf("import type 'cards.|", "import type \"cards.R|\" as Item")) {
            val rows = requireNotNull(query(path)).rows
            assertEquals("Row", rows.single().replacement?.text)
        }
        assertEquals("Item", query(head + "local item: It| = read()")?.rows?.single()?.label)
        temp.newFolder("cards").resolve("init.lua").writeText(export)
        assertFalse(result.validate())
        assertFalse(query(code)?.rows.orEmpty().any { it.label == "name" })
        assertNull(LuaDefinitions.resolve(temp.root, main, code.dropLast(1), code.lastIndexOf("Row")))
    }

    @Test fun privateTypesShadowingAndOtherModulesCannotSupplyFieldsBySpelling() {
        assertTrue(cards.isFile)
        temp.newFile("other.lua").writeText("export type Row = { foreign: Int }")
        val code = head + "import type 'other.Row' as Other\ntype Row = { wrong: Int }\n" +
            "type Hidden = { wrong: Int }\nlocal item: Item = read()\n"
        fun names(source: String) = query(source)?.rows.orEmpty().map { it.label }
        assertEquals(setOf("name", "count", "child"), names(code + "return item.|").toSet())
        assertFalse(names(code + "return item.child.|").any { it == "wrong" || it == "secret" })
        val draft = export.replace("type Hidden", "export type Hidden")
        val nested = query(code + "return item.child.|", mapOf(cards to draft))
        assertEquals(listOf("secret"), nested?.rows?.map { it.label })
        assertFalse("name" in names(code + "local item = {}\nreturn item.na|"))
        val hidden = head.replace("cards.Row", "cards.Hidden") + "local item: Item = read()\nreturn item.se|"
        assertFalse("secret" in names(hidden))
        assertNull(LuaDefinitions.resolve(temp.root, main, hidden.dropLast(1), hidden.lastIndexOf("Item")))
        assertFalse("Row" in names("-- import type 'cards.R|"))
        assertFalse("Row" in names("do import type 'cards.R|' end"))
    }
}
