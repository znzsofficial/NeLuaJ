package com.nekolaska.apk

import com.reandroid.arsc.chunk.TableBlock
import com.reandroid.arsc.value.AttributeDataFormat
import com.reandroid.arsc.value.AttributeType
import org.junit.Assert.*
import org.junit.Test

class AndroidValuesTest {
    private val pkg = TableBlock().newPackage(0x7f, "test.values")
    private val values = AndroidValues(pkg)
    private fun read(body: String) =
        values.declare("res/values/attrs.xml", "<resources>$body</resources>".toByteArray())

    @Test fun inlineAttributesAreTableEntriesButStyleablesAreOnlyGroups() {
        read("""<declare-styleable name="Picture">
            <attr format="dimension" name="width"/>
            <attr format="color" name="border"/>
            <attr format="boolean" name="overlay"/>
            <attr name="backgroundTint"/>
            <attr name="android:visibility"/>
        </declare-styleable>
        <attr name="backgroundTint" format="reference|color"/>""")
        values.encode()
        val keys = listOf("width", "border", "overlay", "backgroundTint")
        assertEquals(keys.map { "attr" to it }.toSet(), values.symbols())
        assertEquals(mapOf("Picture" to keys + "android:visibility"), values.styleables())
        assertNull(pkg.getResource("styleable", "Picture"))
        val mask = pkg.getEntry("", "attr", "overlay").resValueMapArray.getOrCreateType(AttributeType.FORMATS)
        assertEquals(AttributeDataFormat.BOOL.mask, mask.data)
    }

    @Test fun enumAndFlagSymbolsCanShareIds() {
        read("""<declare-styleable name="Knob"><attr name="direction">
            <enum name="left" value="0"/><enum name="right" value="1"/>
            </attr></declare-styleable>
            <attr name="edges" format="flags">
            <flag name="left" value="0x01"/><flag name="right" value="0x02"/></attr>""")
        values.encode()
        assertEquals(setOf("id" to "left", "id" to "right", "attr" to "edges", "attr" to "direction"),
            values.symbols())
    }

    @Test fun missingAndDuplicateGroupMembersAreRejected() {
        read("""<declare-styleable name="Test"><attr name="missing"/></declare-styleable>""")
        assertThrows(IllegalArgumentException::class.java) { values.encode() }
        assertThrows(IllegalArgumentException::class.java) {
            AndroidValues(pkg).declare("res/values/attrs.xml", """<resources><declare-styleable name="Bad">
                <attr name="one"/><attr name="one"/></declare-styleable></resources>""".toByteArray())
        }
    }
}
