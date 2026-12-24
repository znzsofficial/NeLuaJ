package com.nekolaska.ide

import com.nekolaska.editor.LibraryCache
import com.nekolaska.editor.NeLuaProject
import com.nekolaska.editor.ProjectResources
import com.nekolaska.io.EditorDocumentTree
import com.nekolaska.language.RunSnapshot
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DependencyInspectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val main by lazy {
        temp.newFile("nelua.json").writeText("""{"appName":"Demo","packageName":"org.demo","trustedJava":true}""")
        temp.newFile("main.lua").apply { writeText("return 1") }
    }

    private fun jar(vararg names: String) = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            for (name in names) {
                val path = "demo/$name.class"
                zip.putNextEntry(ZipEntry(path))
                requireNotNull(javaClass.getResourceAsStream("/$path")).use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }.toByteArray()

    @Test fun requiredSupertypesAndUnverifiedOptionalReferencesAreNotBuildErrors() {
        val folder = temp.newFolder("libs")
        folder.resolve("client.jar").writeBytes(jar("DependencyClient"))
        fun check() = NeLuaProject.snapshot(temp.root, main, main.readText(), includeAdvice = true, direct = true)
        val snapshot = check()
        assertTrue(snapshot.report, snapshot.sources.isNotEmpty())
        assertTrue("demo.RequiredBase" in snapshot.report)
        assertFalse("OptionalProvider" in snapshot.report)
        val model = ProjectDependencies(requireNotNull(snapshot.dependencies))
        assertEquals("demo.RequiredBase", model.search(model.current, "", true).single().name)
        assertEquals("demo.DependencyClient", model.search(model.current, "OptionalProvider", false).single().link?.owner)
        assertTrue(model.search(model.current, "java.lang", false).isEmpty())
        val index = requireNotNull(LibraryCache.load(temp.root))
        assertSame(index, LibraryCache.load(temp.root))
        assertTrue(LibraryCache.validate(temp.root, index))
        temp.newFolder("java", "demo").resolve("RequiredBase.java").writeText("package demo; public class RequiredBase {}")
        assertFalse("demo.RequiredBase" in check().report)
        folder.resolve("provider.jar").writeBytes(jar("OptionalProvider"))
        assertFalse(LibraryCache.validate(temp.root, index))
        assertTrue(check().dependencies!!.libraryLinks.isEmpty())
    }

    @Test fun insertionRechecksContentEvenIfLengthAndModificationTimeAreRestored() {
        val file = temp.newFolder("libs").resolve("client.jar").apply { writeBytes(jar("DependencyClient")) }
        val cached = requireNotNull(LibraryCache.load(temp.root))
        val stamp = Files.getLastModifiedTime(file.toPath())
        file.writeBytes(ByteArray(file.length().toInt()))
        Files.setLastModifiedTime(file.toPath(), stamp)
        assertFalse(LibraryCache.validate(temp.root, cached))
        assertNull(LibraryCache.load(temp.root))
    }

    @Test fun androidInputsAndJsonTablesHaveIndependentPathsBudgetsAndVersions() {
        val values = temp.newFolder("res", "values")
        val xml = values.resolve("labels.xml").apply { writeText("<resources/>") }
        values.resolve("strings.json").writeText("""{"title":"Hello"}""")
        val input = "<resources><string name=\"label\">World</string></resources>"
        val raw = temp.newFolder("res", "raw").resolve("data.bin").apply { writeBytes(byteArrayOf(0, 1, 2)) }
        val labelPath = "res/values/labels.xml"
        assertTrue(EditorDocumentTree.allowedPath(labelPath))
        val overlays = mapOf(xml to input)
        val result = NeLuaProject.snapshot(temp.root, main, main.readText(), true, true, overlays = overlays)
        assertEquals(result.report, setOf("main.lua"), result.sources.keys)
        assertEquals(input, result.assets.getValue(labelPath).decodeToString())
        assertArrayEquals(raw.readBytes(), result.assets.getValue("res/raw/data.bin"))
        assertFalse("res/values/strings.json" in result.assets)
        assertTrue("@string/title" in ProjectResources.load(temp.root, overlays = overlays).references())
        val bytes = ByteArrayOutputStream()
        RunSnapshot.write(bytes, result.sources, result.assets)
        assertEquals(input, RunSnapshot.read(bytes.toByteArray().inputStream()).getValue(labelPath).decodeToString())
        val stale = NeLuaProject.snapshot(temp.root, main, main.readText(), direct = true, overlays = overlays) {
            xml.writeText("changed")
        }
        assertTrue(stale.sources.isEmpty() && "改变" in stale.report)
    }
}
