package com.nekolaska.ide

import com.nekolaska.editor.LayoutEdits
import com.nekolaska.ide.LayoutStructureMenu.Change.*
import com.nekolaska.layout.LayoutSpec.Kind
import org.junit.Assert.assertEquals
import org.junit.Test

class LayoutContinuationTest {
    @Test fun independentPreviewCandidatesNeverMutateTheOriginalTree() {
        val source = "-- 🌙\r\nreturn {'Column', {'Text', text='🌱'}}"
        val model = LayoutEdits.parse(source)
        val rename = model.edit(model.nodes[1], "text", "开花")
        val append = model.appendChild(model.nodes[0], Kind.Button, "ok", "确定")
        val candidate = LayoutEdits.parse(model.updatedSource(append))
        assertEquals("🌱", candidate.nodes[1].values["text"])
        assertEquals("ok", candidate.nodes[2].id)
        assertEquals(source.replace("🌱", "开花"), model.updatedSource(rename))
        assertEquals(2, model.nodes.size)
        assertEquals("🌱", model.nodes[1].values["text"])
    }

    @Test fun appendMoveRenameAndRemoveAcrossFreshSnapshots() {
        var source = "-- 🌙\r\nreturn {'Column', {'Row', {'Box', {'Text', text='🌱'}}}, {'Button'}}"
        var model = LayoutEdits.parse(source)
        fun update(edit: LayoutEdits.Edit, offset: Int = edit.caret): LayoutEdits.Node {
            val applied = source.replaceRange(edit.start, edit.end, edit.text)
            assertEquals(applied, model.updatedSource(edit))
            source = applied
            model = LayoutEdits.parse(source)
            return model.nodes.single { it.start == offset }
        }

        val row = model.nodes[1]
        assertEquals(listOf(ADD), model.structureActions(model.nodes.first()))
        assertEquals(listOf(ADD, DOWN, REMOVE), model.structureActions(row))
        val added = update(model.appendChild(row, Kind.Button, "", "确定"))
        assertEquals(listOf(UP, REMOVE), model.structureActions(added))
        val moved = update(model.moveChild(added, -1))
        assertEquals("确定", moved.values["text"])
        assertEquals(listOf(DOWN, REMOVE), model.structureActions(moved))
        val named = update(model.edit(moved, "id", "submit"), moved.start)
        assertEquals("submit", named.id)
        val last = update(model.moveChild(named, 1))
        assertEquals("submit", last.id)
        val parent = update(model.removeChild(last), model.nodes[last.parentIndex].start)
        assertEquals(Kind.Row, parent.kind)
        assertEquals(listOf(ADD, REMOVE), model.structureActions(model.nodes[2]))
    }
}
