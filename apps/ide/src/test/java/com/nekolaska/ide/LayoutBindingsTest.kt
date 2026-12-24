package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits
import com.nekolaska.layout.LayoutClass
import com.nekolaska.layout.LayoutSpec
import org.junit.Assert.*
import org.junit.Test

class LayoutBindingsTest {
    private val head = "import 'android.widget.Button'\r\n"
    private val event = "async function(view) error('never') end"
    private val source = head + "return {Button, text='😀', layout_width='wrap_content',\r\n" +
        " alpha = 0.5, -- keep\r\n onClick = $event,\r\n}"
    private val model = LayoutEdits.parse(source)
    private val node = model.nodes.single()

    @Test fun eventsUseExactUtf16RangesAfterEarlierEditsAndUndo() {
        assertEquals(listOf("alpha", "onClick"), node.members.map { it.name })
        val callback = node.members.last()
        assertTrue(callback.event)
        assertEquals(4, callback.line)
        assertEquals(event, source.substring(callback.start, callback.end))
        val original = LayoutSession(model, node.start)
        val session = original.edit(model.editMember(node, "alpha", "0.125"), node.start)
        assertEquals(source.replace("0.5", "0.125"), session.source)
        val moved = session.selected.members.last()
        assertEquals(callback.start + 2, moved.start)
        assertEquals(event, session.source.substring(moved.start, moved.end))
        assertEquals(original.source, session.undo().source)
    }

    @Test fun insertingMembersPreservesCallbackBodiesAndStaticPreview() {
        val edit = model.editMember(node, "onLongClick", "function(view) return false end", event = true)
        val next = LayoutSession(model, node.start).edit(edit, node.start)
        val extras = LayoutSpec.parse(next.model.table).extras
        assertEquals(LayoutClass.Event(0), extras["onLongClick"])
        assertTrue(event in next.source)
        val updated = next.model.editMember(next.selected, "contentDescription", "'a,b'")
        assertEquals("a,b", next.edit(updated, node.start).model.table["contentDescription"])
    }

    @Test fun rejectExtraFieldsDynamicExpressionsAndEventOverwrite() {
        for (value in listOf("1, maxLines=5", "foo()", "1 -- text", "function() end")) {
            assertThrows(IllegalArgumentException::class.java) { model.editMember(node, "alpha", value) }
        }
        for (name in listOf("layout_width", "onClick", "text", "alpha, id")) {
            assertThrows(IllegalArgumentException::class.java) { model.editMember(node, name, "1") }
        }
        assertThrows(IllegalArgumentException::class.java) {
            model.editMember(node, "onClick", "function() end", event = true)
        }
    }
}
