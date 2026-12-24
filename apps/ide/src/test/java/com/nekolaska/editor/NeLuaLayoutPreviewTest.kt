package com.nekolaska.editor

import com.nekolaska.layout.LayoutSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NeLuaLayoutPreviewTest {
    @get:org.junit.Rule val temp = org.junit.rules.TemporaryFolder()

    @Test fun localPreviewOnlyReadsTheCurrentProjectAsset() {
        val root = temp.newFolder("p")
        val data = byteArrayOf(-1, 0, 42)
        root.resolve("assets").mkdir()
        root.resolve("assets/logo.png").writeBytes(data)
        org.junit.Assert.assertArrayEquals(data, NeLuaLayoutPreview.image(root, "assets/logo.png"))
        assertThrows(IllegalArgumentException::class.java) { NeLuaLayoutPreview.image(root, "assets/../logo.png") }
    }

    private fun read(body: String) = NeLuaLayoutPreview.read("--!nelua\n$body")

    @Test fun previewAndCompletionUseOnlyMatchingTableDrafts() {
        val main = temp.newFile("main.lua")
        val base = temp.newFolder("res", "values").resolve("strings.json").apply { writeText("{}") }
        val zh = temp.newFolder("res", "values-zh").resolve("strings.json").apply { writeText("{}") }
        val overlays = mapOf(main to "other", base to """{"label":"hello"}""", zh to """{"label":"你好"}""")
        val catalog = ProjectResources.load(temp.root, overlays = overlays)
        NeLuaLayoutPreview.read("--!nelua\nreturn {'Text', text='@string/label'}", catalog)
        assertEquals("你好", catalog.resolve("@string/label", "zh", false))
        assertEquals("hello", catalog.resolve("@string/label", "en", false))
        assertEquals(catalog.references(), ProjectResources.references(temp.root, overlays))
        assertEquals(setOf(base, zh), ProjectResources.drafts(temp.root, overlays).keys)
        assertEquals("{}", base.readText())
        assertEquals("{}", zh.readText())
    }

    @Test fun missingOversizedOrConflictingDraftsCannotFallBackToDisk() {
        val root = temp.root
        val file = temp.newFolder("res", "values").resolve("strings.json").apply { writeText("{}") }
        for (overlays in listOf(mapOf(file.resolveSibling("colors.json") to "{}"),
                mapOf(file to "你".repeat(30_000)), mapOf(file to "\u0000"),
                mapOf(root.resolve("res/../res/values/strings.json") to "{}"))) {
            assertThrows(IllegalArgumentException::class.java) { ProjectResources.load(root, overlays = overlays) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProjectResources.load(root, file, "{}", mapOf(file to """{"label":"stale"}"""))
        }
    }

    @Test fun anonymousPreviewNodesKeepSourceOffsetsAcrossResourceThemes() {
        val source = "--!nelua\r\nreturn {'Column', {'Text',text='😀'}, {'Box', {'Text', style='@style/Heading'}}}"
        val catalog = com.nekolaska.layout.ResourceCatalog.parse(mapOf(
            "res/values/colors.json" to """{"ink":"#111111"}""".toByteArray(),
            "res/values-night/colors.json" to """{"ink":"#DDDDDD"}""".toByteArray(),
            "res/values/themes.json" to """{"color.primary":"@color/ink"}""".toByteArray(),
            "res/values/styles.json" to """{"Heading.textColor":"?color/primary"}""".toByteArray()
        ))
        for (night in listOf(false, true)) {
            val plan = NeLuaLayoutPreview.build(source, null, LayoutSpec.Resources(catalog, "zh", night))
            val node = requireNotNull(plan.model).nodes[3]
            assertEquals(source.lastIndexOf("{'Text'"), node.start)
            assertEquals(night, plan.night)
            val rendered = requireNotNull(plan.root).children[1].children.single()
            assertEquals(node.kind, rendered.kind)
            assertEquals(if (night) "#DDDDDD" else "#111111", rendered.get("textColor"))
        }
    }

    @Test fun failuresPointIntoTheExactUnsavedUtf16Buffer() {
        val catalog = com.nekolaska.layout.ResourceCatalog.parse(emptyMap())
        for (body in listOf(
            "{'Text',textSize=|0}", "{'Text',|textColour='#000000'}", "{|'Mystery'}",
            "{'Text',text=|compute()}", "{'Text',text=|'@string/missing'}",
            "{'Text',text='a',|text='b'}", "{'Text',|{'Button'}}"
        )) {
            val marked = "--!nelua\r\nreturn {'Column', {'Text',text='🙂'},\r\n  $body}"
            val issue = assertThrows(body, NeLuaLayoutPreview.Problem::class.java) {
                NeLuaLayoutPreview.read(marked.replace("|", ""), catalog)
            }
            assertEquals(body, marked.indexOf('|'), issue.offset)
            assertEquals(body, 3, issue.line)
        }
    }

    @Test fun literalTreeUsesRuntimeSchemaAndLuaArrayOrder() {
        val tree = read("""
            -- comment
            return { "Column", id="page", padding=20,
                {"Text", id="title", text="你好 😀 \"Lua\"\n\065"},
                {"Button", text=[=[保存]=]},
            }
        """.trimIndent())
        assertEquals("Column", tree[1])
        assertEquals(20, tree["padding"])
        assertEquals("你好 😀 \"Lua\"\nA", (tree[2] as Map<*, *>)["text"])
        assertEquals("保存", (tree[3] as Map<*, *>)["text"])
        LayoutSpec.parse(tree)
    }

    @Test fun dynamicCodeAndAmbiguousFieldsAreRejected() {
        for (source in listOf(
            "local x = 1 return {'Column'}",
            "return {'Text', text=require('x')}",
            "return {'Text', text='abc'..'d'}",
            "return {'Text', text='abc', text='def'}",
            "return {'Text', ['text']='abc'}",
            "return {'Text', text='\\255'}",
            "return {'Text'}, 1"
        )) assertThrows(source, IllegalArgumentException::class.java) { read(source) }
    }

    @Test fun invalidPropertiesAndDuplicateBindingsNeverReachViews() {
        for (source in listOf(
            "{'Column', {'Text', id='title'}, {'Button', id='title'}}",
            "{'Box', gap=1}", "{'Text', textSize=0}", "{'Text', {'Row'}}",
            "{'Column', {'Text', textColour='#000000'}}", "{'Row', padding=100000}"
        )) assertThrows(source, IllegalArgumentException::class.java) {
            LayoutSpec.parse(read("return $source"))
        }
    }
}
