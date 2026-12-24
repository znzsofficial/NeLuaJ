package com.nekolaska.editor

import com.nekolaska.io.FileMutationEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class LuaDefinitionsTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private fun source(name: String, text: String = "") = root.resolve(name).apply {
        parentFile!!.mkdirs()
        writeText(text)
    }

    private fun lookup(input: String, name: String = "main.lua"): LuaDefinitions.Target? {
        val current = source(name, "-- different on disk")
        return LuaDefinitions.resolve(root, current, input.replace("|", ""), input.indexOf('|'))
    }

    @Test fun staticModuleAndExportUseRealVersionAndUtf16Offsets() {
        val body = "-- 中文\uD83D\uDE00\r\nlocal M = {}\n-- function M.run() end\nfunction M.run() end\nreturn M"
        val module = source("app/tasks.lua", body)
        val version = FileMutationEngine.inspect(module.path, null, allowDirectory = false).version
        assertEquals(LuaDefinitions.Target(module.path, 0, version), lookup("require('app.ta|sks')"))
        assertEquals(LuaDefinitions.Target(module.path, body.lastIndexOf("run"), version),
            lookup("local Tasks = require 'app.tasks'\nTasks.r|un()"))
        module.writeText("local M={}\nM.run = function() end\nreturn M;")
        val next = lookup("local Tasks=require('app/tasks')\nTasks:ru|n()")!!
        assertEquals(module.readText().indexOf("run"), next.offset)
        assertTrue(next.version != version)
    }

    @Test fun localFunctionUsesCurrentBufferAndIgnoresCommentsAndStringContents() {
        val code = "--[=[ local function f() end ]=]\nlocal s='local function f()'\nlocal function f() end\nf|()"
        assertEquals(code.indexOf("f() end\nf"), lookup(code)?.offset)
        assertNull(lookup("local function f() end\nlocal function g(f) f|() end"))
        assertNull(lookup("do local function f() end end\nf|()"))
        assertNull(lookup("local function f() end\nf = other\nf|()"))
    }

    @Test fun rejectsDynamicAmbiguousAndNonSourceTargets() {
        source("app/tasks.lua", "local M={} function M.run() end function M.run() end return M")
        assertNull(lookup("local T = require 'app.tasks'\nT.ru|n()"))
        assertNull(lookup("local T = require('app.ta|sks' .. suffix)"))
        assertNull(lookup("-- require 'app.tas|ks'"))
        assertNull(lookup("local require = fake\nrequire 'app.ta|sks'"))
        assertNull(lookup("require '../app.ta|sks'"))
        source("other/app/tasks.lua")
        assertNull(lookup("require 'app.ta|sks'", "other/page.lua"))
        source("binary.lua", "\u001bLua")
        assertNull(lookup("require 'bin|ary'"))
        assertNull(lookup("require 'un|finished"))
    }

    private fun member(body: String): LuaDefinitions.Target? {
        source("app/tasks.lua", body)
        return lookup("-- 未保存😀\nlocal Tasks=require 'app.tasks'\nlocal function refresh() Tasks.lo|ad() end")
    }

    @Test fun exportedNamesPointToTheLocalFunctionNotTheAssignment() {
        val prefix = "-- 中文😀\r\nlocal function read() return {} end\n"
        for (tail in listOf(
            "local M = {}\nM.load = read -- public name\nreturn M;",
            "return { other = read; load = read, }",
            "local M={} M.load=read; function M.save() end return M"
        )) assertEquals(tail, prefix.indexOf("read"), member(prefix + tail)?.offset)
        val same = "local function load() end; return { load = load }"
        assertEquals(same.indexOf("load"), member(same)?.offset)
    }

    @Test fun rejectsAmbiguousComputedOrConditionalExports() {
        val prefix = "local function read() end\nlocal M={}\n"
        for (tail in listOf(
            "M.load=read; M.load=read; return M", "M.load=read; function M.load() end return M",
            "function M.load() end M[key]=other return M", "M.load=read; M['load']=other; return M",
            "if flag then function M.load() end end return M", "do M.load=read end return M",
            "local alias=M; alias.load=other; M.load=read; return M",
            "local alias=read; M.load=alias; return M", "local function read() end M.load=read return M",
            "read, other = other, read; M.load=read return M", "M.load=read() return M",
            "M.load=read or other; return M", "M.load=read.x return M", "M.load=read\n() return M",
            "M.load=function() return read end() return M", "M.load=function() end or other return M",
            "return {load=read,load=read}", "return {load=read,[key]=read}", "return {load=read()}",
            "return {nested={load=read}}", "if flag then return {} end return {load=read}"
        )) assertNull(tail, member(prefix + tail))
        assertNull(member("do local function read() end end return {load=read}"))
        assertNull(member("local M={load=other} function M.load() end return M"))
    }

    @Test fun shadowedOrReassignedImportsCannotResolveToTheOriginalModule() {
        source("app/tasks.lua", "local M={} function M.load() end return M")
        val prefix = "local Tasks=require 'app.tasks'\n"
        for (use in listOf("local x,Tasks=pair() Tasks.lo|ad()", "Tasks,x=other,0 Tasks.lo|ad()",
            "for i,Tasks in pairs(t) do Tasks.lo|ad() end", "local function f(Tasks) Tasks.lo|ad() end",
            "Tasks.load=other; Tasks.lo|ad()", "Tasks[k]=other; Tasks.lo|ad()",
            "local alias=Tasks; alias.load=other; Tasks.lo|ad()")) {
            assertNull(use, lookup(prefix + use))
        }
        assertNull(lookup("local function f(require) require 'app.ta|sks' end"))
        assertEquals(0, lookup(prefix + "Ta|sks.load()")?.offset)
    }

    private fun valid(file: File, result: LuaReferences.Result, index: Int): Boolean {
        val list = result.toLua(root)
        return LegacyNavigation.confirm(root.path, file.path, list, list.get(index).checktable())
    }

    private val export = "local M={} function M.load() end return M"
    private val caller = "local Tasks=require 'app.tasks'\nTasks.load()"

    @Test fun overlaysDriveDefinitionAndReferencesAndBothFingerprintsAreRechecked() {
        val main = source("main.lua")
        val module = source("app/tasks.lua", "return {}")
        val second = source("pages/second.lua")
        val stale = source("stale.lua", caller)
        val api = "-- 😀\r\n$export"
        val use = "-- 草稿😀\n$caller"
        val drafts = mapOf(module to api, second to use, stale to "return 1")
        val caret = caller.indexOf("load")
        val hit = requireNotNull(LuaDefinitions.resolve(root, main, caller, caret, drafts))
        assertEquals(api.indexOf("load"), hit.offset)
        assertTrue(hit.version!!.startsWith("draft:"))
        val result = requireNotNull(LuaReferences.find(root, main, caller, caret, drafts))
        assertEquals(listOf(main, second), result.hits.map { it.file })
        assertEquals(hit.version, result.version)
        val other = result.hits.last()
        assertEquals(use.indexOf("load"), other.offset)
        assertEquals(3, other.line)
        fun confirm(now: Map<File,String>) = LuaReferences.confirm(root, main, result, other, now)
        assertTrue(confirm(drafts))
        assertTrue(!confirm(drafts + (module to "-- moved\n$api")))
        assertTrue(!confirm(drafts + (second to "-- moved\n$use")))
        second.writeText(use)
        assertTrue(!confirm(drafts - second))
        source("pages/app/tasks.lua", export)
        assertTrue(!confirm(drafts))
    }

    @Test fun invalidOrMissingOverlayCannotRevealAStaleDiskDefinition() {
        val main = source("main.lua")
        val module = source("app/tasks.lua", export)
        val caret = caller.indexOf("load")
        for (invalid in listOf("return {}", "--\u0000\n$export", "--\uD800\n$export",
            export + " ".repeat(LuaDefinitions.LIMIT), "return {load=t[k]}")) {
            val overlays = mapOf(module to invalid)
            assertNull(LuaDefinitions.resolve(root, main, caller, caret, overlays))
            assertNull(LuaReferences.find(root, main, caller, caret, overlays))
        }
        assertNull(LuaDefinitions.resolve(root, main, caller, caret, mapOf(main to "return 1")))
        assertTrue(module.delete())
        assertNull(LuaDefinitions.resolve(root, main, caller, caret, mapOf(module to export)))
    }

    @Test fun checklistReferencesUseLiveBufferAndModuleIdentity() {
        val files = File("src/main/assets/templates/list/files")
        val module = source("app/tasks.lua", files.resolve("app/tasks.lua.tpl").readText()
            .replace("{{packageNameLua}}", "'demo'"))
        val main = source("main.lua", caller)
        val buffer = "-- 中文😀\r\n" + files.resolve("main.lua.tpl").readText()
        val second = source("pages/second.lua", "local X=require('app/tasks')\nX:load()\nlocal fn=X.load")
        source("other/tasks.lua", export)
        source("other/read.lua", "local Tasks=require 'tasks' Tasks.load()")
        source("nested/app/tasks.lua", export)
        source("nested/read.lua", caller)
        val result = LuaReferences.find(root, main, buffer, buffer.indexOf("Tasks.load") + 7)!!
        assertEquals(listOf(main, second, second), result.hits.map { it.file })
        assertEquals(buffer.indexOf("Tasks.load") + 6, result.hits.first().offset)
        assertEquals(67, result.hits.first().line)
        assertNull(result.hits.first().version)
        assertEquals(FileMutationEngine.inspect(second.path, null).version, result.hits.last().version)
        assertTrue(valid(main, result, 3))
        source("pages/app/tasks.lua", export)
        assertTrue(!valid(main, result, 3))
        module.appendText("-- changed")
        assertTrue(!valid(main, result, 1))
        assertEquals(caller, main.readText())
    }

    @Test fun searchFromUnsavedExportUsesPublicNameAndExcludesDefinition() {
        val module = source("app/tasks.lua", "return {}")
        val main = source("main.lua", caller + "\n-- Tasks.load()\nprint('Tasks.load()')")
        source("other.lua", "local T=require 'app.tasks' T.fetch()")
        for (body in listOf(export, "local function read() end local M={} M.load=read return M",
            "local function read() end return {load=read, fetch=read}")) {
            val result = LuaReferences.find(root, module, body, body.indexOf("load"))!!
            assertEquals(listOf(main), result.hits.map { it.file })
            assertTrue(valid(module, result, 1))
        }
        assertNull(LuaReferences.find(root, module, export.replace("return", "M[k]=f return"), export.indexOf("load")))
    }

    @Test fun ambiguousImportsWritesAndEscapesAreNotReferences() {
        val module = source("app/tasks.lua", export)
        val import = "local Tasks=require 'app.tasks'\n"
        val invalid = listOf("function f(Tasks) Tasks.load() end", "local Tasks={} Tasks.load()",
            "local X=require('app/tasks') X[k]=fake Tasks.load()", "Tasks.load += other Tasks.load()",
            "for Tasks in it do Tasks.load() end", "Tasks[k]=fake Tasks.load()", "Tasks.load=fake",
            "Tasks.load() Tasks.load=fake", "local a=Tasks a[k]=fake Tasks.load()", "obj.Tasks.load()",
            "function Tasks.load() end", "Tasks=other Tasks.load()", "Tasks['load']()")
        for ((i, use) in invalid.withIndex()) {
            val file = source("bad$i.lua", import + use)
            assertNull(use, LuaReferences.find(root, file, file.readText(), file.readText().indexOf("load")))
        }
        source("computed.lua", "local Tasks=require('app.tasks'..suffix) Tasks.load()")
        source("shadow.lua", "local require=mock\n$caller")
        source("environment.lua", "local _ENV=other\n$caller")
        source("binary.lua", "\u001bLua\n$caller")
        source("big.lua", caller + " ".repeat(512 * 1024))
        val result = LuaReferences.find(root, module, export, export.indexOf("load"))!!
        assertTrue(result.hits.toString(), result.hits.isEmpty())
        assertTrue(result.partial)
        module.writeText("local M={} function M.load() end M[key]=fake return M")
        assertNull(LuaReferences.find(root, source("ok.lua"), caller, caller.indexOf("load")))
    }

    @Test fun resultBudgetAndCurrentBufferAreIndependentOfDisk() {
        val main = source("main.lua")
        source("app/tasks.lua", export)
        val many = caller + "\nTasks.load()".repeat(500)
        val result = LuaReferences.find(root, main, many, caller.indexOf("load"))!!
        assertTrue(result.partial && result.hits.size in 1..500)
        assertTrue(result.hits.all { it.file == main && it.version == null })
        assertNull(LuaReferences.find(root, main, caller + " ".repeat(512 * 1024), caller.indexOf("load")))
    }

    @Test fun bridgeReportsCompleteEmptyAndRejectsSymlinks() {
        val file = source("project/app/tasks.lua", export)
        val project = root.resolve("project")
        val outside = source("outside.lua", caller)
        runCatching { Files.createSymbolicLink(project.resolve("alias.lua").toPath(), outside.toPath()) }
        val list = LegacyNavigation.search(project.path, file.path, export, export.indexOf("load"))
        assertEquals("load", list.get("symbol").checkjstring())
        assertEquals(0, list.length())
        assertTrue(list.get("partial").isnil())
        assertTrue(LegacyNavigation.search(project.path, outside.path, caller, caller.indexOf("load")).isnil())
    }

    @Test fun refusesParentTraversalAndRedirectedFiles() {
        val project = root.resolve("p").apply { mkdir() }
        val outside = source("other.lua")
        assertTrue(!LuaDefinitions.inProject(project.path, project.resolve("../other.lua").path))
        val alias = File(project, "alias.lua")
        if (runCatching { Files.createSymbolicLink(alias.toPath(), outside.toPath()) }.isSuccess) {
            assertTrue(!LuaDefinitions.inProject(project.path, alias.path))
        }
    }
}
