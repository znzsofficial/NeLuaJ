package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits
import com.nekolaska.layout.LayoutSpec.Property
import org.junit.Assert.*
import org.junit.Test

class LayoutFieldsTest {
    @Test fun selectionUsesTheDeepestSharedNodeAndExclusiveUtf16End() {
        val source = "-- 🌙\r\nreturn {'Column', {'Row', {'Text', text='🌱'}, {'Button', id='send'}}}"
        val nodes = LayoutEdits.parse(source).nodes
        val row = nodes[1]
        val text = nodes[2]
        val button = nodes[3]
        val caret = source.indexOf("send")
        assertSame(button, LayoutFields.selected(nodes, caret, caret))
        assertSame(text, LayoutFields.selected(nodes, text.start, text.end))
        assertSame(row, LayoutFields.selected(nodes, text.end, text.end))
        assertSame(row, LayoutFields.selected(nodes, caret, text.start))
        assertSame(row, LayoutFields.selected(nodes, text.start, caret))
        assertNull(LayoutFields.selected(nodes, 0, 0))
        assertNull(LayoutFields.selected(nodes, source.length, source.length))
    }

    @Test fun namedBindingsUseTheWidgetTypeEvenForWrappedRoots() {
        val model = LayoutEdits.parse("--!nelua\nreturn {'Column', id='page', {'Column', {'Input', id='name'}}}")
        fun values(index: Int) = LayoutFields.copies(model.nodes[index]).map { it.value }
        assertEquals(listOf("views.page", "page", "android.widget.LinearLayout", "android.widget.ScrollView"),
            values(0))
        assertEquals(listOf("android.widget.LinearLayout"), values(1))
        assertEquals(listOf("views.name", "name", "android.widget.EditText"), values(2))
        val change = model.edit(model.nodes[1], "id", "form")
        assertTrue(change.text.contains("form"))
    }

    @Test fun keywordIdsUseBracketAccessAndKeepTheRawId() {
        for (id in listOf("end", "global", "switch", "true")) {
            val node = LayoutEdits.parse("--!nelua\nreturn {'Button', id='$id'}").nodes.single()
            assertEquals(listOf("views[\"$id\"]", id, node.kind.viewClassName()),
                LayoutFields.copies(node).map { it.value })
        }
    }

    @Test fun diffKeepsShortFragmentsExactAndLongFragmentsWellFormed() {
        assertEquals("  \"abc\"\n", LayoutFields.snippet("  \"abc\"\n"))
        val text = "a".repeat(299) + "😀" + "b".repeat(100) + "😀" + "x".repeat(239)
        val preview = LayoutFields.snippet(text)
        assertTrue(preview.contains("节选"))
        assertTrue(Charsets.UTF_8.newEncoder().canEncode(preview))
        assertTrue(preview.length <= 600)
    }

    @Test fun shortcutsOnlyOfferValuesSupportedByTheSharedSchema() {
        for (property in Property.values()) {
            assertTrue(LayoutFields.name(property).isNotBlank())
            val options = LayoutFields.choices(property)
            if (property.accepts(true)) assertEquals(listOf("true", "false"), options)
            for (option in options) {
                val value = option.toBooleanStrictOrNull() ?: option
                assertTrue("$property=$option", property.accepts(value))
            }
        }
    }

    @Test fun hintsOnlyAdvertiseValidResourceNamespaces() {
        for (property in Property.values()) {
            val type = property.resourceType()
            val hint = LayoutFields.hint(property)
            if (type != null) assertTrue(hint.contains("@$type/"))
            assertEquals(type == "color" || type == "dimen", '?' in hint)
        }
    }
}
