package com.nekolaska.ide

import org.junit.Assert.*
import org.junit.Assume.assumeNoException
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class DebugSourcesTest {
    @get:Rule val temp = TemporaryFolder(System.getenv("NELUAJ_TEST_TEMP")?.let(::File))
    private val root by lazy { temp.newFolder("project").canonicalFile }
    private val entry by lazy { file("临时/try it.lua", "return require('disk')") }
    private fun file(path: String, source: String = "return {}") = root.resolve(path).apply {
        parentFile.mkdirs()
        writeText(source)
    }
    private fun capture(source: String, drafts: Map<File, String> = emptyMap()) =
        DebugSources.capture(root, entry, source, drafts)

    @Test fun entryAndDependencyDraftsWinAndOnlyReachableScriptsAreRead() {
        val a = file("lib/a.lua", "return require('obsolete')")
        val b = file("b/init.lua", "return require('lib.a')")
        file("unused.lua", "\u0000")
        file("临时/lib/a.lua", "return require('wrong')")
        val source = """
            -- require('fake')
            local s = "require('ignored')"
            local function f(require) return require('shadow') end
            return function() return require('lib.a') end
        """.trimIndent()
        val draft = "return require 'b'"
        val snapshot = capture(source, mapOf(entry to "", a to draft))
        assertEquals(listOf("临时/try it.lua", "lib/a.lua", "b/init.lua"), snapshot.keys.toList())
        assertEquals(listOf(source, draft, b.readText()), snapshot.values.toList())
        assertEquals("return require('obsolete')", a.readText())
    }

    @Test fun rejectsInvalidImportsAndConflictingModuleForms() {
        file("a.lua")
        file("a/init.lua")
        file("assets/secret.lua")
        for (arg in listOf("key", "'./a'", "'a/b'", "'a'", "'absent'", "'assets.secret'")) {
            val problem = assertThrows(IllegalArgumentException::class.java) { capture("return require($arg)") }
            assertTrue(problem.message.orEmpty().contains("try it.lua:1"))
        }
    }

    @Test fun exactUtf16BudgetAndInvalidText() {
        val module = file("value.lua")
        val source = "return require('value') --" + "a".repeat(100000)
        val text = "--" + "文".repeat(131072 - source.length - 2)
        assertEquals(text, capture(source, mapOf(module to text))["value.lua"])
        for (bad in listOf(text + "x", "\u0000", "\uFEFF\u001bLua", "\uD800")) {
            assertThrows(IllegalArgumentException::class.java) { capture(source, mapOf(module to bad)) }
        }
        module.writeBytes(byteArrayOf(0xff.toByte()))
        assertThrows(IllegalArgumentException::class.java) { capture(source) }
        val outside = temp.newFile("external.lua")
        assertThrows(IllegalArgumentException::class.java) {
            DebugSources.capture(root, outside, "return 1", emptyMap())
        }
    }

    @Test fun modernSyntaxCanImportLayouts() {
        file("res/layout/header.lua", "return { title = 'Hello' }")
        val code = "local view: table? = require('res.layout.header') return view?.title ?? 'default'"
        assertEquals(2, capture(code).size)
    }

    @Test fun countIncludesEntryAndIgnoresDuplicates() {
        val lines = (1..64).map { file("m$it.lua"); "require('m$it')" }
        assertEquals(64, capture((lines.take(63) + lines.first()).joinToString("\n")).size)
        assertThrows(IllegalArgumentException::class.java) { capture(lines.joinToString("\n")) }
    }

    @Test fun linkedScriptsCannotBeReplacedByDrafts() {
        val link = root.resolve("link.lua")
        try { Files.createSymbolicLink(link.toPath(), temp.newFile("outside.lua").toPath()) }
        catch (e: Exception) { assumeNoException(e) }
        assertThrows(IllegalArgumentException::class.java) {
            capture("return require('link')", mapOf(link to "return 1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            DebugSources.capture(root, link, "return 1", emptyMap())
        }
    }
}
