package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativePageAccessTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun gatherFollowsNativeDraftAndUnshadowedTaskEvenWithoutOtherPageNames() {
        val file = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val base = """{"appName":"Demo","packageName":"org.demo","trustedJava":true"""
        config.writeText("$base}")
        val drafts = mapOf(config to "$base,\"experimentalSyncUi\":true}")
        val engine = NativeCompletion()
        fun rows(marked: String, native: Boolean) = engine.query(temp.root.path, file.path,
            marked.replace("|", ""), marked.indexOf('|'), overlays = if (native) drafts else emptyMap())
            ?.rows.orEmpty().filter { it.label == "gather(task, ...)" }
        val prefix = "return Task.ga|"
        val call = "return Task.gather(|)"
        for (source in listOf(prefix, call)) {
            assertTrue(rows(source, false).isEmpty())
            assertTrue(rows("local Task = {}\n$source", true).isEmpty())
        }
        val hint = rows(call, true).single()
        assertEquals("task", hint.active)
        assertEquals("...", rows("return Task.gather(a, b, |)", true).single().active)
        assertEquals(rows(prefix, true).single().detail, hint.detail)
        for (term in listOf("1..16", "async", "输入顺序", "nil", "取消")) assertTrue(term, term in hint.detail)

        fun report(source: String, native: Boolean = false) = NeLuaProject.snapshot(temp.root, file, source,
            includeAdvice = true, direct = true, overlays = if (native) drafts else emptyMap()).report
        val source = "local async function f() return 1 end\nreturn await Task.gather(f())"
        assertTrue("main.lua:2：Task.gather，原生页面需要 experimentalSyncUi 和 trustedJava" in report(source))
        assertFalse("experimentalSyncUi" in report(source, true))
        assertFalse("experimentalSyncUi" in report("local Task = {}\n$source"))
        assertFalse("experimentalSyncUi" in report("return Task.all(Task.delay(1))"))
    }

    @Test fun externalRequestFollowsNativeConfigAndLocalPageBindings() {
        val file = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val base = """{"appName":"Demo","packageName":"org.demo","trustedJava":true"""
        config.writeText("$base}")
        val drafts = mapOf(config to "$base,\"experimentalSyncUi\":true}")
        val engine = NativeCompletion()
        fun rows(marked: String, native: Boolean) = engine.query(temp.root.path, file.path,
            marked.replace("|", ""), marked.indexOf('|'), overlays = if (native) drafts else emptyMap())
            ?.rows.orEmpty().filter { it.label == "external(intent)" }
        val prefix = "return page.ex|"
        val call = "return page.external(|)"
        for (source in listOf(prefix, call)) {
            assertTrue(rows(source, false).isEmpty())
            assertTrue(rows("local page = {}\n$source", true).isEmpty())
        }
        val item = rows(prefix, true).single()
        val hint = rows(call, true).single()
        assertEquals("intent", hint.active)
        assertEquals(item.detail, hint.detail)
        assertTrue("code, reason, data" in hint.detail && "Intent" in hint.detail)

        fun report(source: String, native: Boolean = false) = NeLuaProject.snapshot(temp.root, file, source,
            includeAdvice = true, direct = true, overlays = if (native) drafts else emptyMap()).report
        val source = "local intent = {}\nreturn page.external(intent)"
        assertTrue("main.lua:2：page.external，原生页面需要 experimentalSyncUi 和 trustedJava" in report(source))
        assertFalse("experimentalSyncUi" in report(source, true))
        assertFalse("experimentalSyncUi" in report("local page = {}\n$source"))
        assertFalse("experimentalSyncUi" in report("return page.input()"))
    }

    @Test fun menuDeclarationsInsertParametersAndExplainEachCallback() {
        val file = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val base = """{"appName":"Demo","packageName":"org.demo","trustedJava":true"""
        config.writeText("$base}")
        val drafts = mapOf(config to "$base,\"experimentalSyncUi\":true}")
        val engine = NativeCompletion()
        fun rows(source: String, caret: Int = source.length, inspect: Boolean = false, sync: Boolean = true) =
            engine.query(temp.root.path, file.path, source, caret, inspect,
                overlays = if (sync) drafts else emptyMap())?.rows.orEmpty()
        val shared = rows("local onBackPressed\nfunction on").map { it.label }
        assertEquals(listOf("onCreateOptionsMenu(menu)", "onOptionsItemSelected(item)"), shared)
        for (signature in listOf("onCreateOptionsMenu(menu)", "onOptionsItemSelected(item)")) {
            val name = signature.substringBefore('(')
            val prefix = "function ${name.take(5)}"
            val row = rows(prefix).single { it.label == signature }
            assertEquals(signature, row.replacement?.text)
            val empty = rows("$prefix()", prefix.length).single { it.label == signature }.replacement!!
            assertEquals("function $signature", "$prefix()".replaceRange(empty.start, empty.end, empty.text))
            assertEquals(name, rows("$prefix(other)", prefix.length).single { it.label == signature }.replacement?.text)
            val code = "function $name(other) end"
            val help = rows(code, prefix.length, true).single { it.label == signature }
            assertEquals(row.detail, help.detail)
            if (name == "onCreateOptionsMenu") assertTrue("忽略" in help.detail)
            else assertTrue("首" in help.detail && "true" in help.detail)
            assertTrue(rows(prefix, sync = false).none { it.label == signature })
            for (before in listOf("local ", "async ", "local $name\n", "local function f()\n"))
                assertTrue(rows(before + prefix).none { it.label == signature })
            val method = "local t = {}\nfunction t:$name(other) end"
            assertTrue(rows(method, method.indexOf(name) + 2, true).none { it.detail == help.detail })
            fun report(source: String) = NeLuaProject.snapshot(temp.root, file, source,
                includeAdvice = true, direct = true).report
            assertTrue("main.lua:1：$name" in report(code))
            for (other in listOf(method, "function $name.other() end", "local $code", "local $name\n$code"))
                assertFalse("experimentalSyncUi" in report(other))
        }
    }

    @Test fun backHookCompletionAndHelpFollowNativeModeAndLexicalBindings() {
        val file = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val base = """{"appName":"Demo","packageName":"org.demo","trustedJava":true"""
        config.writeText("$base}")
        val drafts = mapOf(config to "$base,\"experimentalSyncUi\":true}")
        val engine = NativeCompletion()
        fun rows(source: String, sync: Boolean = true, inspect: Boolean = false) = engine.query(
            temp.root.path, file.path, source, if (inspect) source.indexOf("onBack") + 2 else source.length,
            inspect, overlays = if (sync) drafts else emptyMap()
        )?.rows.orEmpty().filter { it.label == "onBackPressed()" }
        val prefix = "function onBack"
        val row = rows(prefix).single()
        assertEquals("onBackPressed()", row.replacement?.text)
        assertTrue(row.detail.contains("true") && row.detail.contains("默认"))
        assertEquals(row.detail, rows("${prefix}Pressed() return true end", inspect = true).single().detail)
        assertTrue(rows(prefix, sync = false).isEmpty())
        for (before in listOf("local ", "async ", "-- ", "local onBackPressed\n", "local function f()\n"))
            assertTrue(before, rows(before + prefix).isEmpty())
        assertTrue(rows("return onBack").isEmpty())
    }

    @Test fun explicitJavaImportAliasesCannotHidePageNamespaces() {
        for (name in listOf("screen", "theme", "window")) {
            val result = com.nekolaska.language.ModernLua.analyze("import \"java.lang.String\" as $name\nreturn 1")
            assertTrue(name, result.issues.any { "Java 类名不可用" in it.message })
        }
    }

    @Test fun pageGlobalsFollowConfigDraftAndRespectLocalBindings() {
        val main = temp.newFile("main.lua")
        val config = temp.newFile("nelua.json")
        val base = """{"appName":"Demo","packageName":"org.demo","trustedJava":true"""
        config.writeText("$base}")
        fun check(code: String, sync: Boolean = false) = NeLuaProject.snapshot(
            temp.root, main, code, includeAdvice = true, direct = true,
            overlays = if (sync) mapOf(config to "$base,\"experimentalSyncUi\":true}") else emptyMap()
        ).report
        val hook = "function onBackPressed() return false, true end"
        assertTrue("main.lua:1：onBackPressed" in check(hook))
        assertFalse("experimentalSyncUi" in check(hook, true))
        assertFalse("experimentalSyncUi" in check("local $hook"))
        assertFalse("experimentalSyncUi" in check("local onBackPressed\n$hook"))
        val source = """
            local views = {}
            local root = loadlayout({"Button", id="ok"}, views)
            activity.setContentView(root)
            views.ok.onClick = function(v) v.text = "Done" end
        """.trimIndent()
        val report = check(source)
        assertTrue(report, "main.lua:2：loadlayout" in report)
        assertTrue(report, "main.lua:3：activity" in report)
        assertFalse("experimentalSyncUi" in check(source, true))
        assertTrue("experimentalSyncUi" in check("ui.loadlayout({}, {})"))
        assertTrue("experimentalSyncUi" in check("ui.drawable(function(canvas) end)"))
        assertTrue("experimentalSyncUi" in check("ui.themeColor('outline')"))
        assertFalse("experimentalSyncUi" in check("local ui = {}; ui.themeColor('outline')"))
        val page = """
            local views, bar = screen.show({"Text", id="title"})
            local primary = theme.color("primary")
            window.lightStatusBar(not theme.isDark())
        """.trimIndent()
        val warnings = check(page)
        for (name in listOf("screen", "theme", "window")) assertTrue(warnings, "：$name" in warnings)
        assertFalse("experimentalSyncUi" in check(page, true))
        assertFalse("experimentalSyncUi" in check("local screen, theme, window = {}, {}, {}\n$page"))
        val local = "local activity = {}; local loadlayout = function() return 1 end; local ui = {}"
        assertFalse("experimentalSyncUi" in check("$local\n$source\nui.loadlayout({}, {})"))
    }
}
