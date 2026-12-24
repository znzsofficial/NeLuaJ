package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LegacyModuleCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private fun file(path: String, source: String) = root.resolve(path).apply {
        checkNotNull(parentFile).mkdirs()
        writeText(source)
    }

    private val current by lazy { file("main.lua", "-- stored") }
    private val engine = NativeCompletion()
    private fun query(code: String) = engine.query(root.path, current.path, code.removeSuffix("|"), code.indexOf('|'))

    @Test fun legacyPreviewRequiresHeaderAndPlainLuaChecksCompleteExports() {
        assertFalse(EditorDialect.usesNeLua("--!nelua-old\n"))
        assertFalse(EditorDialect.usesNeLua("-- note\n--!nelua"))
        assertTrue(EditorDialect.usesNeLua("\uFEFF--!nelua\r\n"))
        val other = file("other.lua", "local M={} function M.old() end return M")
        val code = "local m=require('other')\nm.old()\nm.new()"
        val report = requireNotNull(ProjectCompletion.scanCalls(root.path, current.path, code,
            mapOf(other to "local M={} function M.new() end return M")))
        assertEquals(listOf("old"), report.findings.map { it.member.symbol })
        assertTrue(report.findings.single().version.startsWith("draft:"))
    }

    @Test fun validateEntireModuleChainOncePerClickAndRejectNewAmbiguity() {
        val facade = file("app/facade.lua", "local B=require 'bridge'; return {load=function(x) return B.make(x) end}")
        val leaf = file("app/bridge.lua", "return {make=function(x) return {name='a'} end}")
        val text = "local F=require 'app.facade'; local row=F.load(1); row.na"
        val result = query(text + "|")!!
        val row = result.rows.single()
        assertEquals("module", row.kind)
        assertTrue(result.needsValidation)
        fun plan() = result.replacementPlan(row, current.path, text, text.length)
        assertNull(plan())
        assertTrue(result.validate())
        assertEquals("name", plan()?.text)
        assertNull(plan())
        for (provider in listOf(leaf, facade)) {
            val before = query(text + "|")!!
            provider.appendText("\n-- changed")
            assertFalse(before.validate())
        }
        val before = query(text + "|")!!
        file("bridge.lua", leaf.readText())
        assertFalse(before.validate())
        assertNull(query(text + "|"))
        assertEquals("-- stored", current.readText())
    }

    @Test fun directAndForwardedExportsUseTheLatestDraftOnEachClick() {
        val facade = file("app/facade.lua", "return {}")
        val leaf = file("app/bridge.lua", "return {}")
        val drafts = mapOf(
            facade to "local B=require 'bridge'; return {load=function(x) return B.make(x) end}",
            leaf to "return {make=function(x) return {name='a'} end}"
        )
        val header = "local F=require 'app.facade'; "
        fun complete(text: String) = checkNotNull(engine.query(root.path, current.path, text, text.length,
            overlays = drafts))
        val direct = complete(header + "F.lo")
        assertEquals("load", direct.rows.single().label)
        assertTrue(direct.validate(drafts - leaf))
        assertFalse(direct.validate(drafts - facade))
        val field = complete(header + "local row=F.load(1); row.na")
        assertEquals("name", field.rows.single().label)
        assertTrue(field.validate(drafts))
        for ((file, body) in drafts) {
            assertFalse(field.validate(drafts + (file to "$body -- changed")))
            file.writeText(body)
            assertFalse(field.validate(drafts - file))
        }
        assertFalse(field.validate())
        assertTrue(field.validate(drafts))
        file("bridge.lua", drafts.getValue(leaf))
        assertFalse(field.validate(drafts))
    }

}
