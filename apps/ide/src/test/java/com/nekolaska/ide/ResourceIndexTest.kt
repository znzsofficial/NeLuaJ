package com.nekolaska.ide

import com.nekolaska.editor.NeLuaRun
import com.nekolaska.ide.ResourceIndex.Kind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ResourceIndexTest {
    @get:Rule val temp = TemporaryFolder()

    private fun table(name: String, text: String) = temp.root.resolve("res/$name.json").apply {
        parentFile.mkdirs()
        writeText(text)
    }

    @Test fun resolvedVariantsAndThemeUnitsUseCatalogRules() {
        table("values/strings", """{"title":"Title"}""")
        table("values-zh/strings", """{"title":"标题"}""")
        table("values/colors", """{"ink":"#112233"}""")
        table("values-night/colors", """{"ink":"#CCDDEE"}""")
        table("values/dimens", """{"font":"15sp"}""")
        table("values/themes", """{"color.brand":"@color/ink","dimen.title":"@dimen/font"}""")
        table("values/styles", """{"Heading.textColor":"?color/brand"}""")
        val index = ResourceIndex(temp.root, emptyMap(), "zh-CN", true, listOf("assets/ink.png"))
        assertNull(index.issue)
        val title = index.search("标题", Kind.TEXT).single()
        assertEquals("@string/title", title.key)
        assertEquals(temp.root.resolve("res/values/strings.json").path, index.target(title)?.path)
        assertEquals("?dimen/title", index.search("15SP", Kind.THEME).single().key)
        assertEquals("#CCDDEE", index.search("112233", Kind.THEME).single().color)
        assertEquals("@style/Heading", index.search("brand", Kind.STYLE).single().key)
        assertEquals(2, index.search("  INK  ", null).size)
        assertNotNull(index.target(index.search("values-night", Kind.TABLE).single())?.version)
    }

    @Test fun editorOverlayOwnsTheSourceCoordinatesAndDiskReplacementInvalidatesResults() {
        val file = table("values/strings", """{"name":"disk"}""")
        val disk = ResourceIndex(temp.root, emptyMap(), "", false, emptyList())
        val draft = """{"first":"😀", "name":"draft"}"""
        val edited = ResourceIndex(temp.root, mapOf(file to draft), "", false, emptyList())
        val target = requireNotNull(edited.target(edited.search("draft", Kind.TEXT).single()))
        assertEquals(NeLuaRun.fingerprint(draft), target.draft)
        assertEquals(draft.indexOf("\"draft\""), target.offset)
        assertNull(target.version)
        file.writeText("""{"name":"changed"}""")
        assertNull(disk.target(disk.search("disk", Kind.TEXT).single()))
    }

    @Test fun fragmentedValuesUseTheRealDraftAndStayEditableAfterSaving() {
        val project = temp.newFolder("project").canonicalFile
        val base = project.resolve("res/values").apply { mkdirs() }
        base.resolve("strings.json").writeText("""{"title":"Title"}""")
        val file = base.resolve("strings.chat.json").apply { writeText("""{"send":"Disk"}""") }
        project.resolve("res/values-zh").apply { mkdirs() }.resolve("strings.chat.json").writeText("""{"send":"发送"}""")
        val source = """{"send":"Draft"}"""
        val index = ResourceIndex(project, mapOf(file to source), "zh", false, emptyList())
        val target = requireNotNull(index.target(index.search("发送", Kind.TEXT).single()))
        assertEquals(file.path, target.path)
        assertEquals(NeLuaRun.fingerprint(source), target.draft)
        val docs = com.nekolaska.io.EditorDocuments(temp.newFolder("state").canonicalFile, project)
        docs.save(docs.open(file), source, 0)
        val updated = ResourceIndex(project, emptyMap(), "", false, emptyList())
        val saved = requireNotNull(updated.target(updated.search("Draft", Kind.TEXT).single()))
        assertEquals(file.path, saved.path)
        assertNotNull(saved.version)
        assertNull(saved.draft)
    }

    @Test fun invalidTablesRemainEditableAndDoNotHideImages() {
        val file = table("values/colors", "{}")
        val index = ResourceIndex(temp.root, mapOf(file to "{"), "", false, listOf("assets/test.png"))
        assertTrue(index.issue.orEmpty().contains("colors.json"))
        val table = index.search("", Kind.TABLE).single()
        assertEquals(NeLuaRun.fingerprint("{"), index.target(table)?.draft)
        assertNull(index.target(index.search("png", Kind.IMAGE).single()))
    }

    @Test fun displayTitlesPreserveFullCopyTargetsAndUserPunctuation() {
        val text = "A \u00b7 B \u2022 C"
        table("values/strings", """{"title":"$text"}""")
        val images = listOf("assets/first/icon.png", "assets/second/icon.png")
        val index = ResourceIndex(temp.root, emptyMap(), "", false, images)
        assertEquals(text, index.search(text, Kind.TEXT).single().detail)
        val first = index.search("first", Kind.IMAGE).single()
        assertEquals("icon.png", first.title)
        assertEquals("assets/first", first.detail)
        assertEquals(images.first(), first.key)
        val source = index.search("", Kind.TABLE).single()
        assertEquals("strings.json", source.title)
        assertEquals("res/values", source.detail)
        assertEquals("res/values/strings.json", source.key)
    }
}
