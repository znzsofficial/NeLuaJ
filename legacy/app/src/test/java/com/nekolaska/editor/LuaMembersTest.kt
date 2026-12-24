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

    @Test fun modernResourceKeysRespectLocalShadowing() {
        file("res/values/strings.json", """{"title":"Hi","other":"X"}""")
        val result = complete("--!nelua\nreturn res.string.ti|")
        assertEquals("title", result.get(1).get("insert").checkjstring())
        assertTrue(complete("--!nelua\nlocal res = {}\nreturn res.string.ti|").isnil())
        assertTrue(complete("--!nelua\nreturn obj.res.string.ti|").isnil())
        assertTrue(complete("--!nelua\nlocal _ENV = {}\nreturn res.string.ti|").isnil())
        assertTrue(complete("return res.string.ti|").isnil())
    }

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

    @Test fun factoryFieldsUseOnlyCommonKeysAndRecheckTheProvider() {
        val source = "if flag then return {name='a',one=1,run=function() end} " +
            "else return {name='b',two=2,run=function() end} end"
        val consumer = header + "local row=Tasks.load(flag); row."
        for (provider in listOf("local M={}; function M.load(flag) $source end; return M",
                "local function read(flag) $source end; return {load=read}",
                "local M={}; M.load=function(flag) $source end; return M",
                "return {load=function(flag) $source end}")) {
            val module = file("app/tasks.lua", provider)
            val result = complete(consumer + "|")
            assertFalse(provider, result.isnil())
            assertEquals(listOf("name", "run"), names(result))
            assertEquals(listOf("name"), names(complete(consumer + "na|")))
            assertEquals(listOf("run"), names(complete(consumer.dropLast(1) + ":|")))
            assertEquals(consumer.length, result.get("start").checkint())
            assertTrue(LuaMembers.valid(root.path, root.resolve("main.lua").path, result.checktable()))
            module.writeText(provider.replace("name=", "city="))
            assertFalse(LuaMembers.valid(root.path, root.resolve("main.lua").path, result.checktable()))
            assertEquals(listOf("city", "run"), names(complete(consumer + "|")))
        }
    }

    @Test fun resultCannotEscapeOrInheritAStaleShape() {
        val module = file("app/tasks.lua", "return {load=function() return {name='a'} end}")
        val code = header + "local row=Tasks.load(); "
        for (tail in listOf("row.na|; Tasks.load=nil", "row.na|; row[k]=nil", "row.na|; use(row)",
                "local other=row; other.name=nil; row.na|", "row=unknown; row.na|",
                "do local row={}; row.na| end", "row.na|; Tasks[k]=other")) {
            assertTrue(tail, complete(code + tail).isnil())
        }
        for (suffix in listOf(" or {}", ".other", ", other()")) {
            assertTrue(complete(header + "local row=Tasks.load()$suffix; row.na|").isnil())
        }
        for (stmt in listOf("if x then return {name=1} end", "return {name=nil}",
                "return {name=unknown()}", "return {[key]=1,name=2}", "return {name=1}, 2",
                "return other()", "return {name=1,name=2}")) {
            module.writeText("return {load=function() $stmt end}")
            assertTrue(stmt, complete(code + "row.na|").isnil())
        }
    }

    @Test fun middleRecoveryDoesNotDropLaterModuleWrites() {
        file("app/tasks.lua", body)
        val code = header + "if ready then print(Tasks.lo|"
        assertEquals(listOf("load"), names(complete(code + "\nelse foo() end")))
        assertEquals(listOf("load"), names(complete(code + "; foo() end")))
        for (tail in listOf("end Tasks[k]=nil", "else Tasks.load=nil end", "end local alias=Tasks",
                "end Tasks=other", "end foo(", "] end")) {
            assertTrue(tail, complete(code + "\n" + tail).isnil())
        }
    }

    @Test fun unfinishedConsumerDoesNotRelaxModuleExportChecks() {
        val module = file("app/tasks.lua", body)
        val code = header + "local function run() print(Tasks.lo|"
        assertEquals(listOf("load"), names(complete(code)))
        assertTrue(complete(header + "do local Tasks={} print(Tasks.lo|").isnil())
        assertTrue(complete(header + "do local:Tasks; Tasks[k]=nil end; Tasks.lo|").isnil())
        module.writeText("local M={} function M.load() return M")
        assertTrue(complete(code).isnil())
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
        val report = requireNotNull(LuaMembers.scanCalls(root.path, current.path, text))
        assertEquals(listOf("loda", "read"), report.findings.map { it.member.symbol })
        assertFalse(report.partial)
        val issues = checkCalls(text)
        assertEquals(report.checked, issues.get("checked").checkint())
        for ((index, finding) in report.findings.withIndex()) {
            val row = issues.get(index + 1)
            assertEquals(finding.path, row.get("module").checkjstring())
            assertEquals(finding.version, row.get("version").checkjstring())
            assertEquals(finding.column, row.get("column").checkint())
        }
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
        assertEquals(60, complete(header + "Tasks.|").length())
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
