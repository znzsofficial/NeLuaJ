package com.nekolaska.apk

import com.nekolaska.layout.RuntimeProfile
import com.reandroid.apk.ApkModule
import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.chunk.xml.ResXmlDocument
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class AndroidResourcesTest {
    @get:Rule val dir = TemporaryFolder()
    private fun template(profile: RuntimeProfile) =
        File(requireNotNull(System.getProperty("nelua.templates")), profile.templateAsset)

    @Test fun templateLinksStringsIdsAndLayoutBeforeReopening() {
        for (profile in RuntimeProfile.values()) {
            val output = dir.newFile()
            val layout = "res/layout/fixture_view.xml"
            val inputs = mapOf(
                "res/values/demo.xml" to """<resources><string name="fixture_caption">Hello</string>
                    <color name="fixture_rgb">#224466</color><integer name="fixture_count">7</integer>
                    <dimen name="fixture_size">8dp</dimen></resources>""".toByteArray(),
                layout to """<TextView xmlns:android="http://schemas.android.com/apk/res/android"
                    android:layout_width="match_parent" android:layout_height="wrap_content"
                    android:id="@+id/fixture_label" android:text="@string/fixture_caption"
                    android:textColor="@color/fixture_rgb" android:padding="@dimen/fixture_size"/>""".toByteArray(),
                "res/raw/fixture_data.txt" to "Test".toByteArray()
            )
            val linked = ApkModule.loadApkFile(template(profile)).use { apk ->
                val info = AndroidResources.link(apk, inputs, emptySet()) {}
                apk.refreshTable()
                apk.writeApk(output)
                info
            }
            ZipFile(output).use { zip ->
                val table = zip.getInputStream(zip.getEntry("resources.arsc")).use { TableBlock.load(it) }
                linked.verify(table)
                val pkg = table.pickOne()
                assertEquals("Hello", pkg.getEntry("", "string", "fixture_caption").valueAsString)
                val doc = ResXmlDocument()
                zip.getInputStream(zip.getEntry(layout)).use { doc.readBytes(it) }
                val root = doc.documentElement
                assertEquals(pkg.getResource("id", "fixture_label").resourceId,
                    root.searchAttributeByResourceId(android.R.attr.id).data)
                assertEquals(pkg.getResource("string", "fixture_caption").resourceId,
                    root.searchAttributeByResourceId(android.R.attr.text).data)
                assertEquals(-1, root.searchAttributeByResourceId(android.R.attr.layout_width).data)
                assertTrue(RuntimeTemplate.resources(zip).entries.containsAll(linked.files.entries))
            }
        }
    }

    @Test fun variantsShareIdsAndStylesLinkAcrossFiles() {
        ApkModule.loadApkFile(template(RuntimeProfile.LITE)).use { apk ->
            val sources = mapOf(
                "res/values/colors.xml" to """<resources><color name="fixture_accent">#ffaa11</color></resources>""",
                "res/values-night/colors.xml" to """<resources><color name="fixture_accent">#ffaacc</color></resources>""",
                "res/values/style.xml" to """<resources>
                    <style name="Fixture"><item name="android:textColor">@color/fixture_accent</item></style>
                    <style name="Fixture.Child" parent="@style/Fixture"><item name="android:textSize">18sp</item></style>
                    <string-array name="fixture_array"><item>One</item><item>Two</item></string-array>
                    <plurals name="fixture_qty"><item quantity="one">Item</item><item quantity="other">Items</item></plurals>
                    </resources>"""
            )
            AndroidResources.link(apk, sources.mapValues { it.value.toByteArray() }, emptySet()) {}
            apk.refreshTable()
            val pkg = apk.tableBlock.pickOne()
            val light = pkg.getEntry("", "color", "fixture_accent")
            val dark = pkg.getEntry("-night", "color", "fixture_accent")
            assertEquals(light.resourceId, dark.resourceId)
            assertNotEquals(light.resValue.data, dark.resValue.data)
            for ((type, name) in listOf("style" to "Fixture.Child", "array" to "fixture_array", "plurals" to "fixture_qty"))
                assertNotNull(pkg.getResource(type, name))
        }
    }

    @Test fun malformedOrConflictingResourcesNeverOverwriteTheTemplate() {
        for ((name, text) in listOf(
            "res/layout/missing.xml" to """<View xmlns:android="http://schemas.android.com/apk/res/android" android:id="@id/not_here"/>""",
            "res/layout/dtd.xml" to "<!DOCTYPE view><view/>",
            "res/raw/../bad.xml" to "<bad/>",
            "res/drawable/nelua_icon.png" to "bad"
        )) ApkModule.loadApkFile(template(RuntimeProfile.LITE)).use { apk ->
            assertThrows(IllegalArgumentException::class.java) {
                AndroidResources.link(apk, mapOf(name to text.toByteArray()), setOf("res/drawable/nelua_icon.png")) {}
            }
        }
    }
}
