package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits
import com.nekolaska.layout.LayoutSpec.Kind
import org.junit.Assert.*
import org.junit.Test

class LayoutSessionTest {
    private val source = "\uFEFF-- 🌙\r\nreturn {'Row',\r\n  {'Text',id='a',text='😀'},\r\n  {'Button',id='b'}\r\n} -- end"
    private val model = LayoutEdits.parse(source)
    private val start = LayoutSession(model, model.nodes[1].start)

    private fun checkMerged(session: LayoutSession) {
        val edit = session.mergedEdit()
        assertEquals(session.source, source.replaceRange(edit.start, edit.end, edit.text))
        assertTrue(edit.caret in edit.start..edit.start + edit.text.length)
        assertTrue(Charsets.UTF_8.newEncoder().canEncode(edit.text))
        assertTrue(session.source.startsWith("\uFEFF-- 🌙\r\n"))
        assertTrue(session.source.endsWith("} -- end"))
    }

    @Test fun multipleChangesBecomeOneEditAndNeverSplitSupplementaryCharacters() {
        val first = start.edit("text", "😁")
        assertEquals("😁", first.mergedEdit().text)
        assertEquals("a", first.selected.id)
        checkMerged(first)
        val second = first.select(first.model.nodes.last().start).edit("text", "Run")
        assertEquals("b", second.selected.id)
        assertTrue(second.source.contains("text='😁'"))
        assertEquals("Run", second.selected.values["text"])
        checkMerged(second)
        assertEquals(source, start.source)
        val back = second.undo()
        assertEquals(first.source, back.source)
        assertEquals("b", back.selected.id)
        val original = back.undo()
        assertFalse(original.dirty)
        assertFalse(original.canUndo)
        assertEquals("a", original.selected.id)
        assertSame(original, original.undo())
        checkMerged(original)
    }

    @Test fun appendMoveRemoveAndUndoKeepTheIntendedSelection() {
        val parent = start.select(model.nodes.first().start)
        val add = model.appendChild(parent.selected, Kind.Input, "query", "搜索")
        val added = parent.edit(add, add.caret)
        assertEquals("query", added.selected.id)
        val move = added.model.moveChild(added.selected, -1)
        val moved = added.edit(move, move.caret)
        assertEquals(listOf(null, "a", "query", "b"), moved.model.nodes.map { it.id })
        assertEquals("query", moved.selected.id)
        val removed = moved.edit(moved.model.removeChild(moved.selected), moved.model.nodes.first().start)
        assertEquals(Kind.Row, removed.selected.kind)
        checkMerged(removed)
        val restored = removed.undo()
        assertEquals(moved.source, restored.source)
        assertEquals("query", restored.selected.id)
        assertEquals(added.source, restored.undo().source)
        assertFalse(restored.undo().undo().dirty)
    }

    @Test fun staleOrUnverifiedSplicesAndInvalidSelectionsCannotReplaceTheCandidate() {
        val edit = model.edit(start.selected, "text", "updated")
        val next = start.edit(edit, start.selected.start)
        assertThrows(IllegalArgumentException::class.java) { next.edit(edit, next.selected.start) }
        assertThrows(IllegalArgumentException::class.java) { start.edit(edit.copy(), start.selected.start) }
        assertThrows(IllegalArgumentException::class.java) { start.edit(edit, -1) }
        assertThrows(IllegalArgumentException::class.java) { next.edit("checked", "true") }
        assertThrows(IllegalArgumentException::class.java) { next.undo().edit(edit, start.selected.start) }
        assertEquals("updated", next.selected.values["text"])
        assertSame(next, next.edit("text", "updated"))
        assertFalse(next.undo().canUndo)
    }

    @Test fun boundedHistoryStillMergesAgainstTheInitialEditorSource() {
        var current = start
        repeat(30) { current = current.edit("text", it.toString()) }
        repeat(24) { current = current.undo() }
        assertFalse(current.canUndo)
        assertTrue(current.dirty)
        assertEquals("5", current.selected.values["text"])
        checkMerged(current)
    }
}
