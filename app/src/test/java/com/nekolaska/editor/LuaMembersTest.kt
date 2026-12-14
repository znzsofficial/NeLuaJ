package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.luaj.LuaValue
import java.io.File

class LuaMembersTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private fun file(path: String, body: String) = root.resolve(path).apply {
        parentFile!!.mkdirs()
        writeText(body)
    }
    private val header = "-- 中文😀\r\nlocal Tasks=require('app.tasks')\n"
    private val body = "local M={} function M.load() end M.save=function() end return M"
    private fun complete(code: String, path: String = "main.lua"): LuaValue {
        val current = file(path, "-- disk")
        return LuaMembers.complete(root.path, current.path, code.replace("|", ""), code.indexOf('|'))
    }
    private fun names(list: LuaValue) = (1..list.length()).map { list.get(it).checkjstring() }

    @Test fun templateAndUnsavedPrefixUseUtf16RangeAndRevalidateModule() {
        val template = File("src/main/assets/templates/list/files/app/tasks.lua.tpl").readText()
        val module = file("app/tasks.lua", template.replace("{{packageNameLua}}", "'demo'"))
        assertEquals(listOf("load", "save"), names(complete(header + "Tasks.|")))
        val code = header + "Tasks.lo|()"
        val result = complete(code)
        assertEquals(listOf("load"), names(result))
        assertEquals(code.indexOf("lo|"), result.get("start").checkint())
        assertTrue(LuaMembers.valid(root.path, root.resolve("main.lua").path, result.checktable()))
        module.writeText(module.readText().replace("M.load", "M.read"))
        assertFalse(LuaMembers.valid(root.path, root.resolve("main.lua").path, result.checktable()))
        assertTrue(complete(code).isnil())
        assertEquals("-- disk", root.resolve("main.lua").readText())
    }

    @Test fun onlyPublicFunctionNamesWithMatchingCase() {
        for (source in listOf(body, "local M={} function M:load() end function M.save() end return M",
            "local function read() end local M={} M.load=read M.save=read return M",
            "local function read() end return {save=read, version=1, load=read}")) {
            file("app/tasks.lua", source)
            assertEquals(listOf("load","save"), names(complete(header + "Tasks:|")))
            assertEquals(listOf("load"), names(complete(header + "Tasks.l|")))
            assertTrue(complete(header + "Tasks.L|").isnil())
        }
    }

    @Test fun rejectStringsIncompleteOrUnsafeBindingsAndAmbiguousPaths() {
        file("app/tasks.lua", body)
        for (expr in listOf("-- Tasks.l|", "print('Tasks.l|')", "local s=[=[Tasks.l|]=]",
            "Tasks.lo|ad()", "Tasks.load|()", "Tasks..l|", "x.Tasks.l|", "Tasks.l|=fake",
            "function Tasks.l|() end", "local function f(Tasks) Tasks.l| end",
            "Tasks[k]=fake Tasks.l|", "Tasks.l|; local a=Tasks", "Tasks=nil Tasks.l|",
            "Tasks.l|; local T=require 'app/tasks' T[k]=fake")) {
            assertTrue(expr, complete(header + expr).isnil())
        }
        file("page/app/tasks.lua", body)
        assertTrue(complete(header + "Tasks.|", "page/main.lua").isnil())
        file("app/tasks.lua", body.replace("return M", "M[k]=f return M"))
        assertTrue(complete(header + "Tasks.|").isnil())
        assertTrue(complete(header + "Tasks.|" + " ".repeat(512 * 1024)).isnil())
    }

    @Test fun diagnosticsOnlyReportCallsAgainstKnownStaticExports() {
        val current = file("main.lua", "-- different")
        val module = file("app/tasks.lua", body)
        fun checkCalls(text: String) = LuaMembers.diagnose(root.path, current.path, text)
        val text = header + "Tasks.load()\nTasks.loda()\nlocal maybe=Tasks.unknown\nTasks:read()"
        val issues = checkCalls(text)
        assertEquals(2, issues.length())
        assertEquals(3, issues.get("checked").checkint())
        assertEquals("app/tasks.lua", issues.get(1).get("relative").checkjstring())
        assertEquals(text.indexOf("loda"), issues.get(1).get("offset").checkint())
        assertEquals("loda", issues.get(1).get("symbol").checkjstring())
        assertEquals("read", issues.get(2).get("symbol").checkjstring())
        assertTrue(LuaMembers.valid(root.path, current.path, issues.get(1).checktable()))
        for (tail in listOf("Tasks[k]=f", "local Tasks=other", "local a=Tasks", "Tasks.loda=other")) {
            val skipped = checkCalls(header + tail + "\nTasks.loda()")
            assertEquals(0, skipped.length())
            assertEquals(0, skipped.get("checked").checkint())
        }
        for (source in listOf("return make()", "local M={} M[k]=f return M",
            "local M={} function M.f() end setmetatable(M, t) return M",
            "local M={} if b then function M.f() end end return M", "return { [k]=f }")) {
            module.writeText(source)
            assertEquals(source, 0, checkCalls(text).length())
        }
        assertFalse(LuaMembers.valid(root.path, current.path, issues.get(1).checktable()))
        assertEquals("-- different", current.readText())
    }

    @Test fun scanningIsBounded() {
        file("app/tasks.lua", "local M={} " + (1..60).joinToString(" ") { "function M.f$it() end" } + " return M")
        assertEquals(12, complete(header + "Tasks.|").length())
        val current = root.resolve("main.lua")
        val list = LuaMembers.diagnose(root.path, current.path, header + "Tasks.bad()\n".repeat(100))
        assertEquals(64, list.length())
        assertTrue(list.get("partial").toboolean())
    }

    @Test fun localImportAndModuleBudgetKeepOriginalProjectIdentity() {
        file("pages/tasks.lua", body)
        val current = file("pages/screen.lua", "")
        val use = "local T=require 'tasks' T.missing()"
        val issue = LuaMembers.diagnose(root.path, current.path, use).get(1).checktable()
        assertEquals("pages/tasks.lua", issue.get("relative").checkjstring())
        file("tasks.lua", body)
        assertFalse(LuaMembers.valid(root.path, current.path, issue))
        assertTrue(LuaMembers.diagnose(root.path, current.path, use).get("partial").toboolean())
        val imports = (1..17).joinToString("\n") {
            file("pkg/m$it.lua", body)
            "local T$it=require 'pkg.m$it' T$it.load()"
        }
        val result = LuaMembers.diagnose(root.path, current.path, imports)
        assertEquals(16, result.get("checked").checkint())
        assertTrue(result.get("partial").toboolean())
    }
}
