package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ProjectRTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val main by lazy { temp.newFile("main.lua").canonicalFile }
    private val config by lazy { temp.newFile("nelua.json").canonicalFile.apply {
        writeText("""{"appName":"Test","packageName":"org.demo","trustedJava":true}""")
    } }
    private val engine = NativeCompletion()
    private val header = "import 'org.demo.R' as Res\n"
    private val xml = """<View xmlns:android="http://schemas.android.com/apk/res/android"
        android:id="@+id/message" android:tag="@id/other"><!-- @+id/comment --></View>"""

    private fun query(text: String, overlays: Map<File, String> = emptyMap()): NativeCompletion.Result? {
        assertTrue(config.exists())
        return engine.query(root.path, main.path, text, text.length, overlays = overlays)
    }

    private fun names(code: String, overlays: Map<File, String> = emptyMap()) =
        query(header + code, overlays)?.rows.orEmpty().map { it.label }

    @Test fun explicitBindingsOnlyAndDraftChangesInvalidateCandidates() {
        val folder = temp.newFolder("res", "layout").canonicalFile
        val file = folder.resolve("page.xml").apply { writeText(xml) }
        folder.resolve("script.lua").writeText("return {'Column'}")
        assertEquals(listOf("page"), names("return Res.layout."))
        assertEquals(listOf("message"), names("return Res.id."))
        assertFalse(query("return R.id.")?.rows.orEmpty().any { it.label == "message" })
        assertTrue(names("local Res={}\nreturn Res.id.").none { it == "message" })
        val drafts = mapOf(file to xml.replace("message", "draftId"))
        val proposal = requireNotNull(query(header + "return Res.id.dr", drafts))
        assertEquals("draftId", proposal.rows.single().label)
        assertTrue(proposal.validate(drafts))
        assertFalse(proposal.validate())
        val changed = mapOf(config to config.readText().replace("org.demo", "org.newapp"))
        assertTrue(names("return Res.id.", changed).isEmpty())
        assertTrue(query("import 'org.newapp.R'\nreturn R.id.", changed)?.rows.orEmpty().any { it.label == "message" })
        assertTrue(query("import org.demo.R")?.rows.orEmpty().any { it.label == "org.demo.R" })
        val source = "return R.id.message"
        val plan = JavaImportPlan.find(engine.api, root.path, main.path, source, 7, 7, emptyMap())
        assertEquals("import \"org.demo.R\"\n", plan.insertion("org.demo.R", emptyMap()))
        assertTrue(file.delete())
        assertNull(plan.insertion("org.demo.R", emptyMap()))
    }

    @Test fun androidXmlAndFileResourcesUseOnlyDeclaredNames() {
        val values = temp.newFolder("res", "values")
        values.resolve("text.xml").writeText("""<resources>
            <string name="hello">Hello</string><style name="Theme.Sample"/>
            <item type="id" name="declared"/><string-array name="cities"><item>London</item></string-array>
            <declare-styleable name="Panel"><attr name="tone" format="color"/></declare-styleable>
        </resources>""")
        values.resolve("strings.json").writeText("""{"other":"Not Android XML"}""")
        values.resolve("bad.xml").writeText("""<!DOCTYPE x><resources><string name="ignored"/></resources>""")
        temp.newFolder("res", "drawable-night").resolve("badge.png").writeBytes(byteArrayOf(1))
        temp.newFolder("res", "raw").resolve("data.xml").writeText(xml)
        assertEquals(listOf("hello"), names("return Res.string."))
        assertEquals(listOf("declared"), names("return Res.id."))
        assertEquals(listOf("badge"), names("return Res.drawable."))
        assertEquals(listOf("Theme_Sample"), names("return Res.style."))
        assertEquals(listOf("cities"), names("return Res.array."))
        assertEquals(setOf("Panel", "Panel_tone"), names("return Res.styleable.").toSet())
    }

    @Test fun aarLayoutUsesTheSharedDependencyIndexAndDisappearsOnRemoval() {
        val aar = temp.newFolder("libs").resolve("ui.aar")
        ZipOutputStream(aar.outputStream()).use { out ->
            for ((entry, data) in mapOf("AndroidManifest.xml" to "<manifest/>", "res/layout/card.xml" to xml)) {
                out.putNextEntry(ZipEntry(entry))
                out.write(data.toByteArray())
                out.closeEntry()
            }
        }
        val result = requireNotNull(query(header + "return Res.layout.ca"))
        assertEquals("card", result.rows.single().label)
        assertTrue(result.validate())
        assertTrue(aar.delete())
        assertFalse(result.validate())
    }
}
