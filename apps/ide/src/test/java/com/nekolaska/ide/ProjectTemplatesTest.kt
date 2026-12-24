package com.nekolaska.ide

import com.nekolaska.config.ProjectConfig
import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.editor.NeLuaProject
import com.nekolaska.home.NeLuaTemplate
import com.nekolaska.home.NeLuaTemplate.Preset
import com.nekolaska.io.AuthorizedProjectDirectory
import com.nekolaska.language.PhoneBundle
import com.nekolaska.language.RunSnapshot
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class ProjectTemplatesTest {
    @get:Rule val temp = TemporaryFolder()
    private val assets = File("../../ide/content/src/main/assets/templates/nelua")

    @Test fun materialTimerKeepsCallbackAndTableFactsAcrossEdits() {
        val preset = Preset.ANDROID
        val root = NeLuaTemplate.create(AuthorizedProjectDirectory(temp.root.path), "Material", name,
            preset.packageName, { false }, preset, RuntimeProfile.MATERIAL) { assets.resolve(it).readText() }
        val file = root.resolve("main.lua")
        val engine = com.nekolaska.editor.NativeCompletion()
        val source = file.readText().replace("    v.enabled = false", """    local t={user={id=1}}
    local function show(id: Int) return id end
${"    "}
    show(t.user.id)
    v.enabled = false""")
        val at = source.indexOf("v.enabled")
        val partial = source.take(at + 2)
        val parses = mutableListOf<Boolean>()
        val doc = com.nekolaska.editor.SourceSnapshot(file.path, 1, partial) { parses.add(it) }
        val highlight = com.nekolaska.editor.ModernHighlight(doc)
        highlight.scan { false }
        val callback = engine.query(root.path, file.path, partial, partial.length, snapshot = doc)
        assertTrue("$parses: ${callback?.rows?.take(4)?.map { it.label }}", callback?.rows.orEmpty().any {
            it.label == "enabled" && "MaterialButton" in it.detail && it.replacement?.end == partial.length
        })
        assertTrue(highlight.analysis.issues.isNotEmpty())
        assertEquals(listOf(false, true), parses)
        val symbol = engine.query(root.path, file.path, source, at + 1, inspect = true)
        assertEquals("com.google.android.material.button.MaterialButton", symbol?.rows?.singleOrNull()?.valueType)
        val blank = source.indexOf("\n    \n") + 5
        val choices = engine.query(root.path, file.path, source, blank, explicit = true)
        assertTrue(choices?.rows.orEmpty().any { it.label == "v" })
        val field = source.indexOf("user.id") + 5
        val incomplete = source.removeRange(field, field + 2)
        assertTrue(engine.query(root.path, file.path, incomplete, field)?.rows.orEmpty().any { it.label == "id" })
        fun check(text: String) = NeLuaProject.snapshot(root, file, text, includeAdvice = true, direct = true)
        val bad = check(source.replace("show(t.user.id)", "show(false)"))
        assertNotNull(bad.report, bad.sourceIssue)
        val fixed = check(source)
        assertTrue(fixed.report, fixed.sources.isNotEmpty())
    }

    @Test fun androidTimerClickParameterIsTheLayoutButton() {
        val root = create(Preset.ANDROID)
        val file = root.resolve("main.lua")
        val original = file.readText()
        val engine = com.nekolaska.editor.NativeCompletion()
        fun check(input: String, label: String) {
            val code = input.replace("|", "")
            val result = engine.query(root.path, file.path, code, input.indexOf('|'))
            val match = result?.rows?.firstOrNull { it.label == label }
            assertNotNull("$label in $input", match)
            assertTrue(match!!.detail.contains("android.widget.Button"))
        }
        check(original.replace("v.enabled = false", "v.en| = false"), "enabled")
        check(original.replace("v.enabled = true", "v.| = true"), "enabled")
        for (marker in listOf("v)", "v.enabled")) {
            val symbol = engine.query(root.path, file.path, original, original.indexOf(marker) + 1, inspect = true)
            assertEquals("android.widget.Button", symbol?.rows?.singleOrNull()?.valueType)
        }
        check(original.replace("await Task.delay(1000)", "await Task.delay(1000)\n    v.setEn|"), "setEnabled(boolean)")
    }
    private val name = "示例😀 \"{{appNameLua}}\""

    private fun create(preset: Preset, missing: String? = null) =
        NeLuaTemplate.create(AuthorizedProjectDirectory(temp.root.path), preset.title, name,
            preset.packageName, { false }, preset) { path ->
            if (path == missing) throw IOException(path)
            assets.resolve(path).readText()
        }

    private fun check(preset: Preset, modules: Set<String>, routes: Map<String, String> = emptyMap(),
                      verify: (Map<String, String>) -> Unit = {}) {
        val root = create(preset)
        val main = root.resolve("main.lua")
        val snapshot = NeLuaProject.snapshot(root, main, main.readText(), direct = true, checkJvmModules = true)
        assertEquals(snapshot.report, modules, snapshot.sources.keys)
        verify(snapshot.sources)
        val output = ByteArrayOutputStream()
        RunSnapshot.write(output, snapshot.sources, snapshot.assets)
        val files = PhoneBundle.compileDirect(RunSnapshot.read(output.toByteArray().inputStream()))
        for (path in modules) assertTrue(path, files.containsKey("assets/" + path + "c"))
        val config = ProjectConfig.parse(files.getValue("assets/nelua.json"))
        assertEquals(RuntimeProfile.LITE, config.runtime)
        assertEquals(name, config.appName)
        assertEquals(preset.packageName, config.packageName)
        assertEquals(routes, config.pages)
        assertTrue(config.trustedJava)
        assertTrue(config.experimentalSyncUi)
        for (file in listOf("main.lua") + routes.values.map { "$it.lua" }) {
            val entry = snapshot.sources.getValue(file)
            val page = file.removeSuffix(".lua")
            val layout = snapshot.sources.getValue("res/layout/$page.lua")
            val tree = LayoutSpec.parse(NeLuaLayoutPreview.read(layout))
            checkEntry(preset, page, entry, tree, name)
            assertFalse(file, "ui." in entry || "return function()" in entry)
        }
        assertFalse(root.resolve("init.lua").exists())
    }

    private fun checkEntry(preset: Preset, page: String, entry: String, tree: LayoutSpec.Node, title: String) {
        val show = when (preset) {
            Preset.FORM -> "screen.show(layout, \"填写资料\")"
            Preset.PAGES -> if (page == "main") "screen.show(layout)" else "screen.show(layout, \"详情\")"
            else -> null
        }
        if (show == null) {
            assertEquals(title, tree.children.first().get("text"))
            assertTrue(entry, "loadlayout(layout, views)" in entry && "activity.setContentView(root)" in entry)
            assertFalse(entry, "screen.show" in entry)
        } else {
            assertEquals(listOf("local layout = require(\"res.layout.$page\")", "local views = $show"),
                entry.lineSequence().take(2).toList())
            assertEquals(1, entry.lineSequence().count { "screen.show" in it })
            assertFalse(entry, "loadlayout(" in entry || "activity.setContentView(" in entry)
            assertFalse(entry, tree.children.any { it.id == "title" })
            assertEquals(if (preset == Preset.FORM) "name" else if (page == "main") "status" else "message",
                tree.children.first().id)
        }
    }

    @Test fun nativeTimerIsListedFirstAndDeclaresJavaAccess() =
        check(Preset.ANDROID, setOf("main.lua", "res/layout/main.lua")) { sources ->
            assertEquals(Preset.ANDROID, Preset.entries.first())
            val tree = LayoutSpec.parse(NeLuaLayoutPreview.read(sources.getValue("res/layout/main.lua")))
            val controls = tree.children.associate { it.id to it.kind }
            assertEquals(LayoutSpec.Kind.Button, controls["submit"])
            assertEquals(LayoutSpec.Kind.Text, controls["result"])
            val main = sources.getValue("main.lua")
            assertTrue(main.startsWith("""
                local layout = require("res.layout.main")
                local views = {}
                local root = loadlayout(layout, views)
                activity.setContentView(root)
            """.trimIndent()))
            assertTrue("views.submit.onClick = async function(v)" in main)
            assertTrue("await Task.delay(1000)" in main)
            assertTrue("views.result.text = \"1 秒到了！\"" in main)
        }

    @Test fun nativeTemplateRejectsMissingJavaAccess() {
        assertThrows(IllegalArgumentException::class.java) {
            NeLuaTemplate.create(AuthorizedProjectDirectory(temp.root.path), "demo", name,
                Preset.STARTER.packageName, { false }, Preset.STARTER) { path ->
                assets.resolve(path).readText().replace("\"trustedJava\": true", "\"trustedJava\": false")
            }
        }
        assertTrue(temp.root.list()!!.isEmpty())
    }

    @Test fun starter() = check(Preset.STARTER, setOf("main.lua", "res/layout/main.lua"))

    @Test fun standardLibraryCallsReachThePhoneBytecodeBackend() {
        val root = create(Preset.STARTER)
        val source = """
            --!nelua
            return function()
                local names = {"b"}
                table.insert(names, "a")
                table.sort(names)
                local n = math.max(1, utf8.len("卡😀"))
                local msg = string.format("%s:%d", table.concat(names), n)
                assert(type(msg) == "string")
                print(select(1, msg), #names)
                ui.render({"Column", padding=24, {"Text", id="title", text=msg}})
            end
        """.trimIndent()
        val snapshot = NeLuaProject.snapshot(root, root.resolve("main.lua"), source, direct = true, checkJvmModules = true)
        assertEquals(snapshot.report, source, snapshot.sources["main.lua"])
        val output = ByteArrayOutputStream()
        RunSnapshot.write(output, snapshot.sources, snapshot.assets)
        assertTrue(PhoneBundle.compileDirect(RunSnapshot.read(output.toByteArray().inputStream()))
            .containsKey("assets/main.luac"))
    }

    @Test fun counter() = check(Preset.COUNTER, setOf("main.lua", "res/layout/main.lua"))

    @Test fun counterRuntimeUsesTheSelectedButtonWithoutRewritingUserText() {
        val label = "Button android.widget.Button {{appNameLua}} 😀"
        for ((profile, button) in mapOf(
            RuntimeProfile.LITE to "android.widget.Button",
            RuntimeProfile.ANDROIDX to "androidx.appcompat.widget.AppCompatButton",
            RuntimeProfile.MATERIAL to "com.google.android.material.button.MaterialButton"
        )) {
            val root = NeLuaTemplate.create(AuthorizedProjectDirectory(temp.root.path), profile.id, label,
                Preset.COUNTER.packageName, { false }, Preset.COUNTER, profile) { assets.resolve(it).readText() }
            val config = ProjectConfig.parse(root.resolve("nelua.json").readBytes())
            assertEquals(profile, config.runtime)
            assertEquals(label, config.appName)
            val layout = root.resolve("res/layout/main.lua").readText()
            assertTrue("import \"android.widget.LinearLayout\"" in layout)
            assertTrue("import \"$button\"" in layout)
            assertTrue("LinearLayout, id = \"page\", orientation = \"vertical\", padding = 24, gap = 12" in layout)
            assertTrue("{ ${button.substringAfterLast('.')}, id = \"increment\", text = \"+1\"" in layout)
            assertTrue("text = \"$label\"" in layout)
            assertTrue("views.increment.onClick" in root.resolve("main.lua").readText())
            val layoutTree = LayoutSpec.parse(NeLuaLayoutPreview.read(layout))
            assertEquals("android.widget.LinearLayout", layoutTree.widget.name)
            assertEquals(LayoutSpec.Kind.Column, layoutTree.kind)
            assertEquals(button, layoutTree.children.single { it.id == "increment" }.widget.name)
            val main = root.resolve("main.lua")
            val snapshot = NeLuaProject.snapshot(root, main, main.readText(), direct = true, includeAdvice = true)
            val usage = ProjectDependencies(requireNotNull(snapshot.dependencies))
            assertEquals(snapshot.report, profile, usage.minimum)
            val output = ByteArrayOutputStream()
            RunSnapshot.write(output, snapshot.sources, snapshot.assets)
            val bundle = PhoneBundle.compileDirect(RunSnapshot.read(output.toByteArray().inputStream()))
            assertTrue(bundle.containsKey("assets/res/layout/main.luac"))
            assertEquals(profile, ProjectConfig.parse(bundle.getValue("assets/nelua.json")).runtime)
        }
    }

    @Test fun allLayoutsUseProfileClassesIncludingFormInputsAndDetailPages() {
        val title = "TextView { Button, EditText 😀"
        for ((profile, classes) in mapOf(
            RuntimeProfile.LITE to listOf("TextView", "Button", "EditText"),
            RuntimeProfile.ANDROIDX to listOf("AppCompatTextView", "AppCompatButton", "AppCompatEditText"),
            RuntimeProfile.MATERIAL to listOf("MaterialTextView", "MaterialButton", "TextInputEditText")
        )) {
            val (text, button, input) = classes
            for (preset in Preset.entries) {
                val root = NeLuaTemplate.create(AuthorizedProjectDirectory(temp.root.path),
                    "${profile.id}-${preset.name}", title, preset.packageName, { false }, preset, profile) {
                    assets.resolve(it).readText()
                }
                val config = ProjectConfig.parse(root.resolve("nelua.json").readBytes())
                assertEquals(profile, config.runtime)
                if (preset == Preset.PAGES) assertEquals(mapOf("detail" to "detail"), config.pages)
                for (page in listOf("main") + config.pages.values) {
                    val layout = root.resolve("res/layout/$page.lua").readText()
                    val tree = LayoutSpec.parse(NeLuaLayoutPreview.read(layout))
                    assertEquals(LayoutSpec.Kind.Column, tree.kind)
                    assertEquals("android.widget.LinearLayout", tree.widget.name)
                    checkEntry(preset, page, root.resolve("$page.lua").readText(), tree, title)
                    fun checkWidget(node: LayoutSpec.Node) {
                        val expected = when (node.kind) {
                            LayoutSpec.Kind.Text -> text
                            LayoutSpec.Kind.Button -> button
                            LayoutSpec.Kind.Input -> input
                            else -> "LinearLayout"
                        }
                        assertEquals(layout, expected, node.widget.name.substringAfterLast('.'))
                        assertTrue(profile.allowsClass(node.widget.name))
                        node.children.forEach(::checkWidget)
                    }
                    checkWidget(tree)
                    if (preset == Preset.FORM) {
                        val nameField = tree.children.single { it.id == "name" }
                        assertEquals(true, nameField.get("singleLine"))
                        val row = tree.children.single { it.kind == LayoutSpec.Kind.Row }
                        assertEquals(listOf("submit", "clear"), row.children.map { it.id })
                        assertTrue(row.children.all { it.get("weight") == 1 })
                    }
                    if (page == "detail") assertEquals("confirm", tree.children.last().id)
                }
            }
        }
    }

    @Test fun form() = check(Preset.FORM, setOf("main.lua", "res/layout/main.lua")) { sources ->
        val main = sources.getValue("main.lua")
        val tree = LayoutSpec.parse(NeLuaLayoutPreview.read(sources.getValue("res/layout/main.lua")))
        val controls = mutableMapOf<String, LayoutSpec.Kind>()
        fun walk(node: LayoutSpec.Node) {
            if (node.id != null) controls[node.id] = node.kind
            node.children.forEach(::walk)
        }
        walk(tree)
        val handles = Regex("""views\.(\w+)\.""").findAll(main).map { it.groupValues[1] }.toSet()
        assertEquals(setOf("name", "submit", "clear", "result"), handles)
        assertEquals(LayoutSpec.Kind.Input, controls["name"])
        assertEquals(LayoutSpec.Kind.Button, controls["submit"])
        assertEquals(LayoutSpec.Kind.Button, controls["clear"])
        assertEquals(LayoutSpec.Kind.Text, controls["result"])
    }

    @Test fun pages() = check(Preset.PAGES,
        setOf("main.lua", "res/layout/main.lua", "detail.lua", "res/layout/detail.lua"),
        mapOf("detail" to "detail")) { sources ->
        for ((module, calls) in mapOf("main.lua" to listOf("restored", "open"), "detail.lua" to listOf("input", "finish"))) {
            for (call in calls) {
                val prefix = if (call == "input" || call == "restored") "Task.launch(" else "await "
                assertTrue("${prefix}page.$call(" in sources.getValue(module))
            }
        }
    }

    @Test fun missingFormLayoutCannotPublishHalfAProject() {
        assertThrows(IOException::class.java) { create(Preset.FORM, "form/layout.lua.tpl") }
        assertTrue(temp.root.list()!!.isEmpty())
    }

    @Test fun missingDetailLayoutCannotPublishHalfAProject() {
        assertThrows(IOException::class.java) { create(Preset.PAGES, "pages/detail_layout.lua.tpl") }
        assertTrue(temp.root.list()!!.isEmpty())
    }
}
