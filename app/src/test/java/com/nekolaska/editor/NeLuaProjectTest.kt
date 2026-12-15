package com.nekolaska.editor

import com.nekolaska.language.NeLuaSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NeLuaProjectTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun defaultLayoutIsPreviewableAndIncludedInPhoneSnapshot() {
        val files = java.io.File("src/main/assets/templates/nelua/files")
        val code = files.resolve("main.lua.tpl").readText()
        val main = temp.newFile("main.lua").apply { writeText(code) }
        val layout = temp.newFolder("res", "layout").resolve("main.lua")
        val text = files.resolve("layout.lua.tpl").readText().replace("{{appNameLua}}", "\"测试 😀\"")
        layout.writeText(text)
        val tree = com.nekolaska.layout.LayoutSpec.parse(NeLuaLayoutPreview.read(text))
        assertEquals("测试 😀", tree.children.first().get("text"))
        val snapshot = NeLuaProject.snapshot(temp.root, main, code)
        assertEquals(snapshot.report, setOf("main.lua", "res/layout/main.lua"), snapshot.sources.keys)
    }

    @Test fun moduleContractsUseUnsavedCallerOrCalleeAndNeverBlockPacking() {
        val main = temp.newFile("main.lua")
        val api = temp.newFolder("user").resolve("init.lua")
        val code = "--!nelua\nlocal u=require('user')\nreturn function()\nlocal id: String = u.load(false)\nreturn id end"
        val lib = "--!nelua\nlocal function load(flag: Int): Int return flag end\nreturn {load=load}"
        main.writeText("return function() end")
        api.writeText(lib)
        val report = NeLuaProject.inspect(temp.root, main, code)
        assertTrue(report, "main.lua:4 · user.load" in report && "boolean" in report && "返回 integer" in report)
        val pack = NeLuaProject.snapshot(temp.root, main, code)
        assertTrue(pack.report, pack.sources.size == 2 && "user.load" !in pack.report)
        main.writeText(code)
        val fixed = lib.replace("flag: Int): Int return flag", "flag: Boolean): String return 'ok'")
        assertFalse("user.load" in NeLuaProject.inspect(temp.root, api, fixed))
        assertEquals(lib, api.readText())
        assertTrue("已改变" in NeLuaProject.inspect(temp.root, main, code) { api.writeText(fixed) })
    }
    private val source = "--!nelua\nlocal u: table? = require('user')\nreturn u?.name ?? 'guest'"

    @Test fun projectAdviceUsesUnsavedTextWithoutAffectingPackaging() {
        val main = temp.newFile("main.lua")
        val code = "--!nelua\nlocal username='test'\nreturn function() return usernmae end"
        val report = NeLuaProject.inspect(temp.root, main, code)
        assertTrue(report, "main.lua:3" in report && "username" in report && "usernmae" in report)
        assertTrue(NeLuaProject.snapshot(temp.root, main, code).sources.isEmpty())
        val valid = "--!nelua\nlocal function f(a) return a end\nreturn function() return f() end"
        assertTrue("实际传入" in NeLuaProject.inspect(temp.root, main, valid))
        val snapshot = NeLuaProject.snapshot(temp.root, main, valid)
        assertTrue(snapshot.report, "main.lua" in snapshot.sources && "实际传入" !in snapshot.report)
    }

    @Test fun dependenciesInDefaultsUseOriginalModuleAndLine() {
        val main = temp.newFile("main.lua")
        val code = "--!nelua\nlocal f = (x = require('settings')) => x\nreturn () => f()"
        val report = NeLuaProject.inspect(temp.root, main, code)
        assertTrue(report, "main.lua:2 · 缺少模块 settings" in report)
        temp.newFile("settings.lua").writeText("return {}")
        val result = NeLuaProject.snapshot(temp.root, main, code)
        assertTrue(result.report, "main.lua" in result.sources)
    }

    @Test fun previewIsOptInAndKeepsLineNumbers() {
        assertFalse(NeLuaSource.enabled("--!nelua-old\n"))
        assertFalse(NeLuaSource.enabled("-- note\n--!nelua"))
        assertTrue(NeLuaSource.enabled("\uFEFF--!nelua\r\n"))
        val preview = NeLuaSource.preview(source)
        assertNull(preview.error)
        assertEquals(3, preview.code!!.lines().size)
        assertFalse(NeLuaSource.enabled(preview.code!!))
        assertEquals(LuaSyntax.Status.OK, LuaSyntax.check(preview.code!!).status)
    }

    @Test fun checksUnsavedBufferAndNestedImportsWithoutExecutingOrOverwriting() {
        val root = temp.root
        val current = temp.newFile("main.lua").apply { writeText("return require('disk')") }
        assertTrue(NeLuaProject.check(root.path, current.path, source).contains("main.lua:2 · 缺少模块 user"))
        val user = temp.newFolder("user").resolve("init.lua")
        user.writeText("local function f(require) return require('shadow') end return {}")
        val report = NeLuaProject.check(root.path, current.path, source)
        assertTrue(report, report.contains("未发现"))
        assertEquals("return require('disk')", current.readText())
        user.writeText("return function() return require(key) end")
        assertTrue(NeLuaProject.check(root.path, current.path, source).contains("静态模块名"))
        assertTrue(NeLuaProject.inspect(root, current, source) { user.writeText("return {}") }.contains("已改变"))
        assertTrue(NeLuaProject.inspect(root, current, source) { temp.newFile("user.lua") }.contains("已改变"))
        assertTrue(NeLuaProject.check(root.path, current.path, source).contains("重复模块"))
    }
}
