package com.nekolaska.editor

import com.nekolaska.layout.LayoutClass
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutMemberCompletionTest {
    @get:Rule val temp = TemporaryFolder()
    private val engine = NativeCompletion()
    private val layout by lazy { temp.newFolder("res", "layout").resolve("main.lua").apply { writeText("") } }
    private val config by lazy { temp.newFile("nelua.json") }
    private val sync = """{"appName":"Demo","packageName":"org.demo","trustedJava":true,"experimentalSyncUi":true,"runtime":"material"}"""
    private val header = "import 'com.google.android.material.button.MaterialButton' as Save\nreturn {Save, "

    @Test fun commonFieldsAndValuesFollowTheImportedWidgetProfile() {
        for ((body, name) in listOf("layout_wi|" to "layout_width", "width='wrap_c|'" to "wrap_content")) {
            val result = requireNotNull(query(body)) { body }
            assertTrue(result.rows.any { it.label == name })
            assertTrue(result.validate(mapOf(config to sync)))
            for (runtime in listOf("androidx", "lite")) {
                val draft = sync.replace("material", runtime)
                assertFalse(result.validate(mapOf(config to draft)))
                assertFalse(query(body, draft)?.rows.orEmpty().any { it.label == name })
            }
        }
    }

    @Test fun materialTextFieldOffersWrapperAndCounterPropertiesOnlyInItsProfile() {
        val prefix = "import 'com.google.android.material.textfield.TextInputLayout' as Field\nreturn {Field, "
        val rows = query("counter|, {'Input'}", prefix = prefix)?.rows.orEmpty()
        assertTrue(rows.any { it.label == "counterEnabled" && "boolean" in it.detail })
        assertTrue(rows.any { it.label == "counterMaxLength" && "int" in it.detail })
        assertFalse(query("counter|, {'Input'}", sync.replace("material", "androidx"), prefix)
            ?.rows.orEmpty().any { it.label == "counterEnabled" })
        assertTrue(query("help|, {'Input'}", prefix = prefix)?.rows.orEmpty().any {
            it.label == "helperText" && "CharSequence" in it.detail
        })
    }

    @Test fun progressAndCardHintsUseTheRuntimeSetterAndPreviewContract() {
        val prefix = "import 'com.google.android.material.progressindicator.LinearProgressIndicator' as Bar\nreturn {Bar, "
        assertTrue(query("progr|", prefix = prefix)?.rows.orEmpty().any {
            it.label == "progress" && "setProgress(int)" in it.detail
        })
        assertFalse(query("progr|", sync.replace("material", "lite"), prefix)
            ?.rows.orEmpty().any { it.label == "progress" })
        val card = "import 'com.google.android.material.card.MaterialCardView' as Card\nreturn {Card, "
        assertTrue(query("radi|", prefix = card)?.rows.orEmpty().any {
            it.label == "radius" && "setRadius(float)" in it.detail && "px" in it.detail
        })
    }

    @Test fun toolbarTextSelectsTheCharSequenceOverloadAndRespectsRuntimeDependencies() {
        val header = "import 'com.google.android.material.appbar.MaterialToolbar'\nreturn {MaterialToolbar, "
        assertTrue(query("tit|", prefix = header)?.rows.orEmpty().any {
            it.label == "title" && "setTitle(CharSequence)" in it.detail
        })
        assertFalse(query("tit| = 42", prefix = header)?.rows.orEmpty().any { it.label == "title" })
        assertFalse(query("tit|", sync.replace("material", "androidx"), header)
            ?.rows.orEmpty().any { it.label == "title" })
    }

    private fun query(body: String, options: String = sync, prefix: String = header): NativeCompletion.Result? {
        val code = prefix + body + "}"
        return engine.query(temp.root.path, layout.path, code.replace("|", ""), code.indexOf('|'),
            overlays = mapOf(config to options))
    }

    private fun edit(body: String, name: String): String {
        val code = header + body + "}"
        val text = code.replace("|", "")
        val result = requireNotNull(query(body))
        assertTrue(result.validate(mapOf(config to sync)))
        val change = result.replacementPlan(result.rows.single { it.label == name },
            layout.path, text, code.indexOf('|'))!!
        val edited = text.replaceRange(change.start, change.end, change.text)
        return edited.replaceRange(change.caret, change.caret, "|").removePrefix(header)
    }

    @Test fun eventStubsUseTheActualInterfaceContract() {
        assertEquals("onClick = function(view) | end}", edit("onCl|", "onClick"))
        assertEquals("onLongClick = function(view) |return false end}", edit("onLo|", "onLongClick"))
        assertEquals("onClick| = async function(v) end}", edit("onCl| = async function(v) end", "onClick"))
        val names = query("on| = async function(v) end")?.rows.orEmpty().map { it.label }
        assertTrue("onClick" in names)
        assertFalse("onLongClick" in names)
        assertFalse(query("onClick=function(v) end, onCl|")?.rows.orEmpty().any { it.label == "onClick" })
    }

    @Test fun importedTypeAndConfigAreRecheckedAtInsertion() {
        assertEquals("cornerRadius = |}", edit("cornerRa|", "cornerRadius"))
        assertEquals("alpha| = 0.5}", edit("al| = 0.5", "alpha"))
        assertFalse(query("al| = true")?.rows.orEmpty().any { it.label == "alpha" })
        val result = requireNotNull(query("al|"))
        assertTrue(result.rows.any { it.label == "alpha" && "setAlpha(float)" in it.detail })
        for (options in listOf(sync.replace("material", "lite"), sync.replace("experimentalSyncUi", "unused"))) {
            assertFalse(result.validate(mapOf(config to options)))
            assertFalse(query("al|", options)?.rows.orEmpty().any { it.label == "alpha" })
        }
        for (prefix in listOf("return {'Button', ", "return {Save, ", "import 'example.Save'\nreturn {Save, "))
            assertFalse(query("onCl|", prefix = prefix)?.rows.orEmpty().any { it.label == "onClick" })
    }

    @Test fun schemaFieldsAndMultiMethodInterfacesStayOutOfExtras() {
        val entries = LayoutMembers.suggestions(LayoutClass.resolve("android.widget.Button")!!)
        assertTrue(entries.single { it.name == "onClick" }.asyncAllowed)
        assertFalse(entries.single { it.name == "onLongClick" }.asyncAllowed)
        assertFalse(entries.any { it.name in setOf("text", "textSize", "id", "width", "enabled", "orientation",
            "onClickListener", "onAttachStateChange") })
        val list = LayoutMembers.suggestions(LayoutClass.resolve("android.widget.ListView")!!)
        assertFalse(list.any { it.name == "onScroll" || it.name == "onClick" })
        assertEquals("function(parent, view, position, id)  end", list.single { it.name == "onItemClick" }.insertValue)
        assertTrue(list.any { it.name == "onItemLongClick" && !it.asyncAllowed })
        assertTrue(list.any { it.name == "dividerHeight" && "px" in it.detail })
    }
}
