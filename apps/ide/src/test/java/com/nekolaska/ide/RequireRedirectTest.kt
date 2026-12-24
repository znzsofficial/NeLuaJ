package com.nekolaska.ide

import com.nekolaska.io.EditorDocumentConflict
import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RequireRedirectTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val docs by lazy { EditorDocuments(temp.newFolder("private").canonicalFile, root) }
    private val request = RequireRedirect("old", "lib.new").request()
    private fun file(path: String, source: String = "return {}") = root.resolve(path).apply {
        parentFile.mkdirs()
        writeText(source)
    }
    private fun modules() {
        file("old.lua")
        file("lib/new.lua")
    }

    @Test fun previewUsesDraftAndChangesOnlyDirectGlobalCalls() {
        modules()
        val main = file("main.lua", "return 0")
        val other = file("child.lua", "return require 'old'")
        val code = """
            -- 😀 require 'old'
            local s = "require('old')"
            local t = require("old")
            obj.require('old')
            require('old' .. suffix)
            local function f(require) return require('old') end
            return t
        """.trimIndent()
        val deck = DocumentDeck(docs)
        val before = deck.update(deck.open(main), code, code.length, code.length)
        val plan = deck.preview(before, request)
        assertEquals(setOf(main, other), plan.groups.keys)
        assertEquals(2, plan.hits.size)
        val next = deck.replace(before, plan, plan.groups.keys)
        assertEquals(code.replace("require(\"old\")", "require(\"lib.new\")"), next.text)
        assertEquals("return require 'lib.new'", docs.open(other).text)
        assertEquals("return 0", main.readText())
        assertEquals("return require 'old'", other.readText())
        assertEquals(code, deck.undoReplacement(next).text)
        assertFalse(docs.open(other).dirty)
    }

    @Test fun neverRedirectUnknownOrAmbiguousBindings() {
        modules()
        file("pages/old.lua")
        file("pages/page.lua", "return require 'old'")
        file("local.lua", "local require=fake return require('old')")
        file("global.lua", "require=fake return require('old')")
        file("env.lua", "local _ENV=sandbox return require('old')")
        file("broken.lua", "local x=require('old') if")
        file("lib/new.lua", "return require('old')")
        assertTrue(request.scan(root, emptyMap()).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { RequireRedirect("old", "../new") }
        assertThrows(IllegalArgumentException::class.java) { RequireRedirect("lib.new", "lib/new") }
        assertThrows(IllegalArgumentException::class.java) { RequireRedirect("old", "missing").request().scan(root, emptyMap()) }
    }

    @Test fun addingSameNamedModuleAfterPreviewRejectsWholeBatch() {
        modules()
        val main = file("main.lua", "return require 'old'")
        val page = file("pages/page.lua", "return require 'old'")
        val deck = DocumentDeck(docs)
        val before = deck.open(main)
        val preview = deck.preview(before, request)
        assertEquals(setOf(main, page), preview.groups.keys)
        file("pages/lib/new.lua")
        assertThrows(EditorDocumentConflict::class.java) { deck.replace(before, preview, preview.groups.keys) }
        assertFalse(docs.open(main).dirty)
        assertFalse(docs.open(page).dirty)
    }

    @Test fun unrelatedTextDoesNotExhaustTheReplacementBudget() {
        modules()
        val prefix = "-- require 'old'\n".repeat(ProjectTextSearch.MAX_HITS + 1)
        file("main.lua", prefix + "return require 'old'")
        val hit = request.scan(root, emptyMap()).single()
        assertEquals(prefix.length + "return require '".length, hit.start)
    }
}
