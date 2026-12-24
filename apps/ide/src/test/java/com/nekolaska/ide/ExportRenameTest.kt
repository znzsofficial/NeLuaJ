package com.nekolaska.ide

import com.nekolaska.io.EditorDocuments
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ExportRenameTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val docs by lazy { EditorDocuments(temp.newFolder("private").canonicalFile, root) }
    private val request = ExportRename("app.tasks", "load", "fetch").request()
    private val original = "local function load() return 1 end\nreturn {load=load}"
    private val caller = "local T=require('app.tasks')\nreturn T.load()"
    private fun file(name: String, text: String) = root.resolve(name).apply {
        parentFile.mkdirs()
        writeText(text)
    }

    @Test fun renamesKeyNotLocalAndUpdatesOnlyTheRightBindingsIncludingDraft() {
        val provider = file("app/tasks.lua", original)
        val main = file("main.lua", "return 0")
        val other = file("pages/page.lua", "local A=require 'app.tasks' return A.load")
        val code = """
            -- 😀 T.load
            local T=require('app.tasks')
            local function other(T) return T.load() end
            local s='T.load'
            return T.load()
        """.trimIndent()
        val deck = DocumentDeck(docs)
        val before = deck.update(deck.open(main), code, code.length, code.length)
        val preview = deck.preview(before, request)
        assertTrue(preview.atomic)
        assertEquals(3, preview.hits.size)
        assertThrows(IllegalArgumentException::class.java) { deck.replace(before, preview, setOf(provider)) }
        val next = deck.replace(before, preview, preview.groups.keys)
        assertEquals(code.removeSuffix("T.load()") + "T.fetch()", next.text)
        assertEquals(original.replace("{load=", "{fetch="), docs.open(provider).text)
        assertEquals("local A=require 'app.tasks' return A.fetch", docs.open(other).text)
        assertEquals(original, provider.readText())
        assertEquals(code, deck.undoReplacement(next).text)
        assertFalse(docs.open(provider).dirty)
        assertFalse(docs.open(other).dirty)
    }

    @Test fun explicitExportWritesAndInternalReadsAreBothChanged() {
        val source = """
            local M={}
            local function load() return 1 end
            M.load=load
            local copy=M.load
            return M
        """.trimIndent()
        file("app/tasks.lua", source)
        val hits = request.scan(root, emptyMap())
        assertEquals(source.replace("M.load", "M.fetch"), request.edit(source, hits, 0, 0).text)
    }

    @Test fun ambiguousConsumerOrDynamicEscapeAbortsEvenWithoutOldNameInText() {
        file("app/tasks.lua", original)
        val consumer = file("main.lua", caller)
        val prefix = "local T=require('app.tasks')\n"
        for (source in listOf(
            prefix + "local alias=T", prefix + "return T[k]", prefix + "T.fetch=1",
            prefix + "return T.fetch()", prefix + "T.load=other", prefix + "return use(T)",
            prefix + "return T:load()", "local loader=require", "return require(name)",
            "return require('app.tasks').load()", "return require('app.tasks')"
        )) {
            assertThrows(source, ProjectTextSearch.Unsafe::class.java) {
                request.scan(root, mapOf(consumer to source))
            }
        }
    }

    @Test fun newlyAddedAliasOrAmbiguousModuleAbortsWithoutDraftWrites() {
        val provider = file("app/tasks.lua", original)
        val main = file("pages/main.lua", caller)
        val deck = DocumentDeck(docs)
        val entry = deck.open(main)
        val preview = deck.preview(entry, request)
        val alias = file("other.lua", "return require('app.tasks')")
        assertThrows(ProjectTextSearch.Unsafe::class.java) { deck.replace(entry, preview, preview.groups.keys) }
        alias.writeText("return 0")
        file("pages/app/tasks.lua", original)
        assertThrows(ProjectTextSearch.Unsafe::class.java) { deck.replace(entry, preview, preview.groups.keys) }
        assertFalse(docs.open(provider).dirty)
        assertFalse(docs.open(main).dirty)
    }

    @Test fun refusesDuplicateKeysDynamicWritesAndNameCollisions() {
        val provider = file("app/tasks.lua", original)
        for (source in listOf(
            original.replace("{load=load}", "{load=load,fetch=load}"),
            original.replace("{load=load}", "{load=load,load=load}"),
            "local M={} M.load=function() end M[k]=1 return M"
        )) assertThrows(ProjectTextSearch.Unsafe::class.java) {
            request.scan(root, mapOf(provider to source))
        }
        assertThrows(IllegalArgumentException::class.java) { ExportRename("app.tasks", "load", "end") }
    }
}
