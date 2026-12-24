package com.nekolaska.editor

import com.nekolaska.language.ModernLua
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutClassHintsTest {
    @get:Rule val temp = TemporaryFolder()
    private val layout by lazy { temp.newFolder("res", "layout").resolve("main.lua").apply { writeText(source) } }
    private val main by lazy { temp.newFile("main.lua") }
    private val config by lazy { temp.newFile("nelua.json").apply {
        writeText("""{"appName":"Test","packageName":"org.demo","trustedJava":true,"experimentalSyncUi":true,"runtime":"material"}""")
    } }
    private val engine = NativeCompletion()
    private val imports = """
        import "android.widget.LinearLayout"
        import "com.google.android.material.button.MaterialButton" as SaveButton
        import "android.widget.TextView"
    """.trimIndent() + "\n"
    private val source = imports + """
        return {LinearLayout, orientation="vertical", layout_width="match_parent", padding="12dp",
            {SaveButton, id="save", text="Save", layout_weight=1},
            {TextView, id="title", textSize="15sp", layout_height="wrap_content"}}
    """.trimIndent()

    private fun choices(body: String): List<String> {
        val code = imports + "return " + body
        return engine.query("", "res/layout/main.lua", code.replace("|", ""), code.indexOf('|'))
            ?.rows.orEmpty().map { it.label }
    }

    @Test fun onlyExactImportsAndAliasesOfferClassAttributes() {
        assertEquals(listOf("SaveButton"), choices("{Sa|}"))
        assertEquals(listOf("orientation"), choices("{LinearLayout,ori|}"))
        assertEquals(listOf("vertical"), choices("{LinearLayout,orientation='v|'}"))
        assertTrue("layout_width" in choices("{LinearLayout,layout_|}"))
        assertFalse("layout_width" in choices("{LinearLayout,width='wrap',layout_|}"))
        assertFalse("orientation" in choices("{SaveButton,ori|}"))
        assertFalse("textSize" in choices("{MaterialButton,textS|}"))
        assertFalse("layout_width" in choices("{'Column',layout_|}"))
    }

    @Test fun checksClassLayoutWithoutApplyingStringConstraintsToNativeAttributes() {
        fun inspect(code: String) = LayoutAssistance.inspect(requireNotNull(ModernLua.analyze(code).parsed))
        assertTrue(inspect(source).isEmpty())
        assertTrue(inspect(source.replace("vertical", "bad")).single().message.contains("orientation"))
        assertTrue(inspect(source.replace("15sp", "15dp")).single().message.contains("textSize"))
        assertTrue(inspect(source.replace("layout_width=", "width='wrap', layout_width=")).single().message.contains("重复"))
        assertTrue(inspect(source.replace("layout_weight=1", "elevation=4")).isEmpty())
    }

    @Test fun recyclerViewIdsFollowTheSelectedRuntimeAndRejectListViewCallbacks() {
        val recycler = "androidx.recyclerview.widget.RecyclerView"
        val text = "import '$recycler'\nreturn {RecyclerView, id='rows', width='match', height='match'}"
        val code = "local views=screen.show(require('res.layout.main'))\nviews.ro"
        fun query(runtime: String) = engine.query(temp.root.path, main.path, code, code.length,
            overlays = mapOf(config to config.readText().replace("material", runtime), layout to text))
            ?.rows.orEmpty().singleOrNull { it.label == "rows" }?.valueType
        assertEquals(recycler, query("androidx"))
        assertEquals(recycler, query("material"))
        assertNull(query("lite"))
        val mistaken = text.replace("width='match'", "onItemClick=function() end")
        val issues = LayoutAssistance.inspect(requireNotNull(ModernLua.analyze(mistaken).parsed))
        assertTrue(issues.any { "ui.onItem" in it.message })
    }

    @Test fun clickArgumentTracksActualViewAcrossAwaitAndDefer() {
        val full = mapOf(config to config.readText(), layout to source)
        val page = "local views = screen.show(require('res.layout.main'))\n"
        fun query(body: String, event: String = "onClick", async: String = "async ") : NativeCompletion.Result? {
            val input = page + "views.save.$event = ${async}function(v)\n$body\nend"
            return engine.query(temp.root.path, main.path, input.replace("|", ""), input.indexOf('|'), overlays = full)
        }
        val body = "v.enabled = false\ndefer do v.en| = true end\nawait Task.delay(1000)"
        val result = requireNotNull(query(body))
        assertTrue(result.rows.any { it.label == "enabled" })
        assertTrue(result.validate(full))
        assertFalse(result.validate(full + (layout to source.replace("save", "other"))))
        fun button(text: String, event: String = "onClick", async: String = "async ") =
            query(text, event, async)?.rows.orEmpty().any { it.label == "setCornerRadius(int)" }
        assertTrue(button("await Task.delay(1000)\nv.setCornerRad|"))
        assertTrue(button("v.setCornerRad|", async = ""))
        assertFalse(button("local v={}\nv.setCornerRad|"))
        assertFalse(button("v = other\nv.setCornerRad|"))
        assertFalse(button("v.setCornerRad|", "onSomething"))
    }

    @Test fun screenShowTracksOnlyTrustedBindingsAndLayoutModules() {
        val full = mapOf(config to config.readText(), layout to source)
        val async = full + (config to config.readText().replace("\"experimentalSyncUi\":true", "\"experimentalSyncUi\":false"))
        val base = "local layout = require('res.layout.main')\n"
        fun query(code: String, drafts: Map<File, String> = full) =
            engine.query(temp.root.path, main.path, code, code.length, overlays = drafts)
        for (page in listOf(
            base + "local views = screen.show(layout)",
            base + "local views, bar = screen.show(layout, 'Hello', true)",
            base + "local views = screen.show { title='Test', layout=layout, toolbar=true }",
            "local views = screen.show(require('res.layout.main'))"
        )) {
            val code = "$page\nviews.sa"
            val completion = requireNotNull(query(code)) { page }
            assertEquals("com.google.android.material.button.MaterialButton",
                completion.rows.single { it.label == "save" }.valueType)
            assertFalse(completion.validate(async))
            assertTrue(query(code, async)?.rows.orEmpty().none { it.label == "save" })
        }
        val example = base + "local views=screen.show(layout)\n"
        assertTrue(query(example + "views.save.setCornerRad")!!.rows.any { it.label == "setCornerRadius(int)" })
        assertNull(query(example + "views.save = other; views.sa"))
        assertNull(query("local screen={}\n" + example + "views.sa"))
    }

    @Test fun nativeNamespacesFollowConfigurationAndLocalShadowing() {
        val full = mapOf(config to config.readText())
        val disabled = full + (config to config.readText().replace("\"experimentalSyncUi\":true", "\"experimentalSyncUi\":false"))
        fun query(code: String, drafts: Map<File, String> = full) =
            engine.query(temp.root.path, main.path, code, code.length, overlays = drafts)?.rows.orEmpty()
        for ((owner, method) in mapOf("screen" to "show", "theme" to "color", "window" to "applyInsets")) {
            val prefix = "local t = " + owner.take(3)
            val code = "local t = $owner."
            assertTrue(query(prefix).any { it.label == owner })
            assertFalse(query(prefix, disabled).any { it.label == owner })
            assertTrue(query(code).any { it.label.startsWith("$method(") })
            assertFalse(query(code, disabled).any { it.label.startsWith("$method(") })
            assertFalse(query("local $owner = {}\n$code").any { it.label.startsWith("$method(") })
        }
    }

    @Test fun loadlayoutTracksNativeViewTypesAndRechecksProfileAndSource() {
        val page = "local layout = require('res.layout.main'); local views = {}; local root = loadlayout(layout, views)\n"
        val full = mapOf(config to config.readText(), layout to source)
        val lite = full + (config to config.readText().replace("material", "lite"))
        fun query(suffix: String, drafts: Map<File, String> = full): NativeCompletion.Result? {
            val code = page + suffix
            return engine.query(temp.root.path, main.path, code, code.length, overlays = drafts)
        }
        val ids = requireNotNull(query("views."))
        assertEquals("com.google.android.material.button.MaterialButton", ids.rows.single { it.label == "save" }.valueType)
        assertTrue(ids.validate(full))
        assertFalse(ids.validate(lite))
        assertFalse(ids.validate(full + (layout to source.replace("save", "changed"))))
        assertNull(query("views.sa", lite))
        assertTrue(query("views.save.setCornerRad")!!.rows.any { it.label == "setCornerRadius(int)" })
        assertTrue(query("root.setOrien")!!.rows.any { it.label == "setOrientation(int)" })
        assertNull(query("views.save = other; views.sa"))
    }
}
