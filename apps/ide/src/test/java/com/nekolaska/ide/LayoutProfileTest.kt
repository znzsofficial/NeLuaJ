package com.nekolaska.ide

import com.nekolaska.editor.NeLuaLayoutPreview
import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.ResourceCatalog
import com.nekolaska.layout.RuntimeProfile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LayoutProfileTest {
    @get:Rule val temp = TemporaryFolder()
    private val resources = LayoutSpec.Resources(ResourceCatalog.parse(emptyMap()), "zh", true)
    private val button = "com.google.android.material.button.MaterialButton"
    private val source = "import '$button'\nreturn {MaterialButton, id='ok', text='确认'}"

    @Test fun textFieldKeepsInputBindingsAndDisallowsBreakingItsOnlyChild() {
        val source = """
            import 'com.google.android.material.textfield.TextInputLayout' as Field
            import 'com.google.android.material.textfield.TextInputEditText' as Editor
            return {Field, id='form', hint='姓名', helperText='填写全名',
                {Editor, id='name', singleLine=true}}
        """.trimIndent()
        val model = requireNotNull(NeLuaLayoutPreview.build(source, null, resources, RuntimeProfile.MATERIAL).model)
        val (wrapper, input) = model.nodes
        assertEquals("TextInputEditText", LayoutFields.displayType(input))
        assertEquals("TextInputLayout", LayoutFields.displayType(wrapper))
        assertTrue(LayoutSpec.Property.hint in wrapper.properties)
        assertFalse(LayoutSpec.Property.singleLine in wrapper.properties)
        assertTrue(model.structureActions(wrapper).isEmpty())
        assertTrue(model.structureActions(input).isEmpty())
        val step = model.editMember(wrapper, "counterEnabled", "true")
        val next = LayoutSession(model, wrapper.start).edit(step, wrapper.start)
        assertEquals("name", next.model.nodes.last().id)
        assertEquals(source, next.undo().source)
        for (invalid in listOf(source.replace("Editor,", "'Button',"), source.replace("true}", "true}, {'Input'}"),
            source.replace("helperText='填写全名'", "counterMaxLength=0"))) {
            assertThrows(NeLuaLayoutPreview.Problem::class.java) {
                NeLuaLayoutPreview.build(invalid, null, resources, RuntimeProfile.MATERIAL)
            }
        }
    }

    @Test fun materialControlsExposeTheCorrectTypesAndValidatePreviewValuesBeforeApplying() {
        val source = """
            import 'com.google.android.material.materialswitch.MaterialSwitch'
            import 'com.google.android.material.radiobutton.MaterialRadioButton'
            import 'com.google.android.material.textfield.MaterialAutoCompleteTextView'
            import 'com.google.android.material.progressindicator.LinearProgressIndicator'
            return {'Column',
                {MaterialSwitch, checked=true}, {MaterialRadioButton, checked=false},
                {MaterialAutoCompleteTextView, hint='城市'},
                {LinearProgressIndicator, progress=150, max=200}}
        """.trimIndent()
        val model = requireNotNull(NeLuaLayoutPreview.build(source, null, resources, RuntimeProfile.MATERIAL).model)
        assertEquals(listOf("Column", "MaterialSwitch", "MaterialRadioButton", "MaterialAutoCompleteTextView",
            "LinearProgressIndicator"), model.nodes.map(LayoutFields::displayType))
        val bar = model.nodes.last()
        assertFalse(bar.canContain)
        assertTrue(LayoutSpec.Property.enabled in bar.properties)
        assertThrows(IllegalArgumentException::class.java) { model.editMember(bar, "max", "125") }
        val updated = LayoutSession(model, bar.start).edit(model.editMember(bar, "progress", "51"), bar.start)
        assertEquals("51", updated.selected.values["progress"])
        assertEquals(source, updated.undo().source)
        assertThrows(NeLuaLayoutPreview.Problem::class.java) {
            NeLuaLayoutPreview.build(source, null, resources, RuntimeProfile.ANDROIDX)
        }
    }

    @Test fun materialAppBarChildrenUseTheirRealClassesAndRejectInvalidStructure() {
        val code = """
            import 'com.google.android.material.appbar.AppBarLayout'
            import 'com.google.android.material.appbar.MaterialToolbar'
            import 'com.google.android.material.bottomnavigation.BottomNavigationView'
            return {'Column', {AppBarLayout, {MaterialToolbar, id='bar', title='主页'}},
                {BottomNavigationView, id='nav'}}
        """.trimIndent()
        val plan = NeLuaLayoutPreview.build(code, null, resources, RuntimeProfile.MATERIAL)
        val model = requireNotNull(plan.model)
        val (bar, toolbar, nav) = model.nodes.drop(1)
        assertTrue(bar.canContain)
        assertEquals("MaterialToolbar", LayoutFields.displayType(toolbar))
        assertEquals("com.google.android.material.bottomnavigation.BottomNavigationView", LayoutFields.javaType(nav))
        for (leaf in listOf(toolbar, nav)) {
            assertFalse(leaf.canContain)
            assertFalse(LayoutStructureMenu.Change.ADD in model.structureActions(leaf))
            assertThrows(IllegalArgumentException::class.java) {
                model.appendChild(leaf, LayoutSpec.Kind.Text, "", "")
            }
        }
        assertThrows(NeLuaLayoutPreview.Problem::class.java) {
            NeLuaLayoutPreview.build(code, null, resources, RuntimeProfile.ANDROIDX)
        }
    }

    @Test fun runtimeComesFromTheConfigurationDraftWithoutEnablingJava() {
        val file = temp.newFile("nelua.json")
        val base = """{"appName":"Test","packageName":"org.example","versionCode":1,"runtime":"lite"}"""
        file.writeText(base)
        assertEquals(RuntimeProfile.LITE, NeLuaLayoutPreview.settings(temp.root, emptyMap())?.runtime)
        val config = requireNotNull(NeLuaLayoutPreview.settings(temp.root,
            mapOf(file to base.replace("lite", "material"))))
        assertFalse(config.trustedJava)
        val plan = NeLuaLayoutPreview.build(source, temp.root.path, resources, config.runtime)
        assertEquals(RuntimeProfile.MATERIAL, plan.profile)
        assertTrue(plan.night)
        val node = requireNotNull(plan.model).nodes.single()
        assertEquals("MaterialButton", LayoutFields.displayType(node))
        assertTrue(LayoutFields.copies(node).any { it.value == button })
        assertFalse(LayoutFields.copies(node).any { it.value == "android.widget.Button" })
        assertThrows(IllegalArgumentException::class.java) {
            NeLuaLayoutPreview.settings(temp.root, mapOf(file to base.replace("lite", "unknown")))
        }
    }

    @Test fun hostClasspathDoesNotBypassTheSelectedProfile() {
        for (profile in listOf(RuntimeProfile.LITE, RuntimeProfile.ANDROIDX)) {
            val issue = assertThrows(NeLuaLayoutPreview.Problem::class.java) {
                NeLuaLayoutPreview.build(source, null, resources, profile)
            }
            assertEquals(source.indexOf('{'), issue.offset)
            assertEquals(2, issue.line)
            assertTrue(issue.message.orEmpty().contains(button))
            assertTrue(issue.message.orEmpty().contains(profile.id))
        }
        val appcompat = "import 'androidx.appcompat.widget.AppCompatButton'\nreturn {AppCompatButton}"
        assertThrows(NeLuaLayoutPreview.Problem::class.java) {
            NeLuaLayoutPreview.build(appcompat, null, resources, RuntimeProfile.LITE)
        }
        assertNotNull(NeLuaLayoutPreview.build(appcompat, null, resources, RuntimeProfile.ANDROIDX).root)
        assertThrows(NeLuaLayoutPreview.Problem::class.java) {
            NeLuaLayoutPreview.build("import 'org.example.Other'\nreturn {Other}", null, resources,
                RuntimeProfile.MATERIAL)
        }
    }
}
