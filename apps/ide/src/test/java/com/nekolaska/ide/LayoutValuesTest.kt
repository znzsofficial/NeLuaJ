package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits
import com.nekolaska.editor.NeLuaRun
import com.nekolaska.layout.LayoutSpec.Property
import com.nekolaska.layout.ResourceCatalog
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class LayoutValuesTest {
    @get:Rule val temp = TemporaryFolder()
    private val catalog = ResourceCatalog.parse(mapOf(
        "res/values/colors.json" to """{"ink":"#112233"}""".toByteArray(),
        "res/values-night/colors.json" to """{"ink":"#EEEEEE"}""".toByteArray(),
        "res/values/themes.json" to """{"color.primary":"@color/ink"}""".toByteArray(),
        "res/values/styles.json" to """{"H.textColor":"?color/primary","H.padding":"8"}""".toByteArray(),
        "res/values/dimens.json" to """{"size":"14sp"}""".toByteArray(),
        "res/values/strings.json" to """{"name":"Title"}""".toByteArray(),
        "res/values-zh/strings.json" to """{"name":"标题"}""".toByteArray()
    ))
    private val node = LayoutEdits.parse("--!nelua\nreturn {'Text',padding=4}", catalog).nodes.single()
    private val values = LayoutValues(catalog, "zh-HK")

    @Test fun styleShowsOnlyInheritedFieldsAndUsesBothConfigurations() {
        val summary = requireNotNull(values.explain(node, Property.style, "@style/H"))
        assertTrue(summary.contains("#112233") && summary.contains("#EEEEEE"))
        assertFalse(summary.contains("padding"))
    }

    @Test fun languageEscapingAndUnitsUseTheResourceContract() {
        assertEquals("日夜相同  标题", values.explain(node, Property.text, "@string/name"))
        assertEquals("日夜相同  14sp", values.explain(node, Property.textSize, "@dimen/size"))
        assertNull(values.explain(node, Property.text, "@@string/name"))
        assertNull(values.explain(node, Property.text, " @string/name"))
    }

    @Test fun fieldChoicesRespectUnitsRangesAndWidgetStyleSupport() {
        val resources = ResourceCatalog.parse(mapOf(
            "res/values/dimens.json" to """{"space":"8dp","font":"14sp","huge":"600dp"}""".toByteArray(),
            "res/values/themes.json" to """{"dimen.title":"@dimen/font","dimen.inset":"@dimen/space"}""".toByteArray(),
            "res/values/styles.json" to """{"Title.bold":"true","Stack.gap":"8","Child.width":"wrap"}""".toByteArray()
        ))
        val picker = LayoutValues(resources, "zh")
        assertEquals(setOf("@dimen/space", "?dimen/inset"), picker.choices(node, Property.padding).toSet())
        assertEquals(setOf("@dimen/font", "?dimen/title"), picker.choices(node, Property.textSize).toSet())
        assertEquals(listOf("@style/Title"), picker.choices(node, Property.style))
        assertTrue(picker.choices(node, Property.bold).isEmpty())
        assertEquals(setOf("?color/primary", "@color/ink"), values.choices(node, Property.textColor).toSet())
        assertTrue(LayoutValues(null, "").choices(node, Property.text).isEmpty())
    }

    @Test fun definitionUsesUtf16PositionsDraftContentsAndEscapedKeys() {
        val folder = temp.newFolder("res", "values")
        val file = folder.resolve("strings.json")
        file.writeText("""{"name":"Disk"}""")
        val disk = requireNotNull(values.target(temp.root, emptyMap(), "@string/name"))
        assertNotNull(disk.version)
        assertNull(disk.draft)
        assertEquals(file.path, disk.path)
        val source = """{"other":"😀 name", "na\u006de" : "Draft"}"""
        val draft = requireNotNull(values.target(temp.root, mapOf(file to source), "@string/name"))
        assertEquals(source.indexOf("\"Draft\""), draft.offset)
        assertEquals(NeLuaRun.fingerprint(source), draft.draft)
        assertNull(draft.version)
        for (bad in listOf("""{"name":"a","name":"b"}""", """{"name":"a"} extra""", """{"other":"name"}"""))
            assertNull(values.target(temp.root, mapOf(file to bad), "@string/name"))
        assertNull(values.target(temp.root, emptyMap(), "@string/../name"))
    }

    @Test fun themeAndStyleJumpToDeclarationsNotTheirFinalResolvedValue() {
        val folder = temp.newFolder("res", "values")
        val theme = """{"color.primary":"@color/ink"}"""
        val style = """{"H2.bold":"true","H.textColor":"?color/primary","H.padding":"8"}"""
        folder.resolve("themes.json").writeText(theme)
        folder.resolve("styles.json").writeText(style)
        assertEquals(theme.indexOf("\"@color/ink\""), values.target(temp.root, emptyMap(), "?color/primary")?.offset)
        assertEquals(style.indexOf("\"?color/primary\""), values.target(temp.root, emptyMap(), "@style/H")?.offset)
    }
}
