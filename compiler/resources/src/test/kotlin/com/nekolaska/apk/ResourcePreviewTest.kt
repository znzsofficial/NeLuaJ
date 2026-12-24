package com.nekolaska.apk

import com.reandroid.arsc.chunk.TableBlock
import org.junit.Assert.*
import org.junit.Test
import java.util.zip.ZipInputStream

class ResourcePreviewTest {
    @Test fun separatePackageLinksXmlAndCustomAttributes() {
        val files = mapOf(
            "res/values/attrs.xml" to """<resources><declare-styleable name="Badge">
                <attr name="badge_color" format="color"/><attr name="badge_size" format="dimension"/>
                </declare-styleable><string name="caption">First</string></resources>""".toByteArray(),
            "res/layout/home.xml" to """<TextView xmlns:android="http://schemas.android.com/apk/res/android"
                android:layout_width="wrap_content" android:layout_height="wrap_content"
                android:id="@+id/title" android:text="@string/caption"/>""".toByteArray()
        )
        val preview = AndroidResources.preview("vendor.test", files) {}
        val symbols = preview.linked.symbols
        val array = preview.linked.styleables.getValue("Badge")
        for ((name, id) in symbols.getValue("attr")) {
            assertEquals(0x7e, id ushr 24)
            assertEquals(id, array[symbols.getValue("styleable").getValue("Badge_$name")])
        }
        val zip = ZipInputStream(preview.bytes.inputStream())
        val parts = zip.use { stream -> generateSequence { stream.nextEntry }.associate { it.name to stream.readBytes() } }
        assertTrue("res/layout/home.xml" in parts)
        val table = TableBlock.load(parts.getValue("resources.arsc").inputStream())
        preview.linked.verify(table)
        assertEquals(0x7e, table.pickOne().id)
        assertEquals("vendor.test", table.pickOne().name)
        assertEquals("First", table.pickOne().getEntry("", "string", "caption").valueAsString)
    }
}
