package com.nekolaska.editor

import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.LayoutSpec.Kind
import com.nekolaska.layout.ResourceCatalog
import org.junit.Assert.*
import org.junit.Test

class LayoutStructureTest {
    private val header = "\uFEFF--!nelua\r\n-- 🌙\r\nreturn "

    private fun String.applyEdit(edit: LayoutEdits.Edit): String {
        assertTrue(edit.caret in edit.start..(edit.start + edit.text.length))
        return replaceRange(edit.start, edit.end, edit.text)
    }

    private fun rejects(action: () -> Unit) {
        assertThrows(IllegalArgumentException::class.java) { action() }
    }

    @Test fun appendEscapesFormInputAndPreservesNestedIndentAndTrailingSemicolon() {
        val source = header + "{'Column';\r\n\t{'Row';\r\n\t\tid='row';\r\n\t};\r\n} -- end"
        val model = LayoutEdits.parse(source)
        val caption = "a'}, {'Button',id='escape'} -- 🍃\r\n\t\\\""
        val edit = model.appendChild(model.nodes.last(), Kind.Input, "query", caption)
        val changed = source.applyEdit(edit)
        assertTrue(changed.startsWith(header + "{'Column';\r\n\t{'Row';\r\n\t\tid='row';\r\n\t\t{'Input'; id='query'; hint='"))
        assertTrue(changed.endsWith("'};\r\n\t};\r\n} -- end"))
        val parsed = LayoutEdits.parse(changed)
        assertEquals(listOf(-1, 0, 1), parsed.nodes.map { it.parentIndex })
        assertEquals(edit.caret, parsed.nodes.last().start)
        assertEquals(mapOf("id" to "query", "hint" to caption), parsed.nodes.last().values)
        assertEquals(source, changed.applyEdit(parsed.removeChild(parsed.nodes.last())))
    }

    @Test fun optionalFieldsFollowTheKindContract() {
        val source = "return {\"Box\"}"
        val model = LayoutEdits.parse(source)
        for (kind in Kind.values()) {
            val changed = source.applyEdit(model.appendChild(model.nodes.single(), kind, "", "OK"))
            val child = LayoutEdits.parse(changed).nodes.last()
            assertEquals(kind, child.kind)
            val expected = when {
                kind == Kind.Input -> mapOf("hint" to "OK")
                kind.label() -> mapOf("text" to "OK")
                else -> emptyMap()
            }
            assertEquals(expected, child.values)
        }
        val empty = source.applyEdit(model.appendChild(model.nodes.single(), Kind.Text, "", ""))
        assertEquals("return {\"Box\", {\"Text\"}}", empty)
    }

    @Test fun swapWholeSubtreesAcrossAParentPropertyAndUndoWithTheOppositeMove() {
        val a = "{'Row', -- inner 🌱\r\n\t\t{'Button',id='go',text='--'} }"
        val b = "{'Box',{'Input',id='query'}}"
        val between = ";\r\n\tpadding=4,\r\n\t"
        val prefix = header + "{'Column',\r\n\t"
        val suffix = ",\r\n\t{'Text'}\r\n}"
        val source = prefix + a + between + b + suffix
        val model = LayoutEdits.parse(source)
        val edit = model.moveChild(model.nodes[1], 1)
        val moved = source.applyEdit(edit)
        assertEquals(prefix + b + between + a + suffix, moved)
        assertEquals(moved.indexOf(a), edit.caret)
        val next = LayoutEdits.parse(moved)
        assertEquals(listOf(-1, 0, 1, 0, 3, 0), next.nodes.map { it.parentIndex })
        assertEquals("query", next.nodes[2].id)
        assertEquals("go", next.nodes[4].id)
        assertEquals(source, moved.applyEdit(next.moveChild(next.nodes[3], -1)))
        assertEquals(prefix + b + between + "{'Text'}\r\n}", moved.applyEdit(next.removeChild(next.nodes[3])))
    }

    @Test fun removeLastAndOnlySubtreeWithoutEatingParentOrAdjacentFields() {
        val source = header + "{'Box';{'Column',{'Text',id='gone'}};{'Row';{'Switch'}}}"
        val model = LayoutEdits.parse(source)
        assertEquals(header + "{'Box';{'Row';{'Switch'}}}", source.applyEdit(model.removeChild(model.nodes[1])))
        assertEquals(header + "{'Box';{'Column',{'Text',id='gone'}};{'Row'}}",
            source.applyEdit(model.removeChild(model.nodes.last())))
        assertEquals(header + "{'Box';{'Column',{'Text',id='gone'}}}", source.applyEdit(model.removeChild(model.nodes[3])))
    }

    @Test fun rejectAmbiguousCommentsOnEitherSideOfTheSeparator() {
        for (gap in listOf(" --[[owned?]] ,", ", -- next?\r\n", ", --[=[long\r\ncomment]=] ")) {
            val model = LayoutEdits.parse(header + "{'Row',{'Text'}$gap{'Button'}}")
            rejects { model.moveChild(model.nodes[1], 1) }
            rejects { model.removeChild(model.nodes[1]) }
            rejects { model.removeChild(model.nodes[2]) }
        }
        val end = LayoutEdits.parse(header + "{'Box', --[[footer]] }")
        rejects { end.appendChild(end.nodes.single(), Kind.Text, "", "") }
    }

    @Test fun rejectForeignNodesRootMovesInvalidInputsAndCrossParentMoves() {
        val source = "return {'Column',{'Row',{'Text',id='taken'}},{'Button'}}"
        val model = LayoutEdits.parse(source)
        val (root, row, text, button) = model.nodes
        val foreign = LayoutEdits.parse(source).nodes[1]
        rejects { model.removeChild(root) }
        rejects { model.moveChild(root, 1) }
        rejects { model.moveChild(row, -1) }
        rejects { model.moveChild(button, 1) }
        rejects { model.moveChild(text, 1) }
        rejects { model.moveChild(row, 0) }
        rejects { model.moveChild(row, 2) }
        rejects { model.moveChild(foreign, 1) }
        rejects { model.removeChild(foreign) }
        rejects { model.appendChild(foreign, Kind.Text, "", "") }
        rejects { model.appendChild(text, Kind.Text, "", "") }
        for (id in listOf("taken", "1bad", "a',id='b")) rejects { model.appendChild(root, Kind.Box, id, "") }
        for (value in listOf("\u0000", "\uD800")) rejects { model.appendChild(row, Kind.Text, "", value) }
    }

    @Test fun enforceDepthAndNodeBudgetsOnTheCandidate() {
        val source = "return {'Row'" + ",{'Text'}".repeat(254) + "}"
        val model = LayoutEdits.parse(source)
        val full = LayoutEdits.parse(source.applyEdit(model.appendChild(model.nodes.first(), Kind.Box, "", "")))
        assertEquals(256, full.nodes.size)
        rejects { full.appendChild(full.nodes.last(), Kind.Text, "", "") }
        val deep = LayoutEdits.parse("return " + "{'Box',".repeat(23) + "{'Box'}" + "}".repeat(23))
        rejects { deep.appendChild(deep.nodes.last(), Kind.Row, "", "") }
    }

    @Test fun recheckResourcesIncludingStyleExpansionAndPreserveReferences() {
        val catalog = ResourceCatalog.parse(mapOf(
            "res/values/styles.json" to """{"Title.bold":"true"}""".toByteArray(),
            "res/values/strings.json" to """{"name":"Title"}""".toByteArray()))
        val source = "return {'Row',{'Text',style='@style/Title'}}"
        val model = LayoutEdits.parse(source, catalog)
        val changed = source.applyEdit(model.appendChild(model.nodes.first(), Kind.Button, "go", "@string/name"))
        assertTrue("style='@style/Title'" in changed)
        val parsed = LayoutEdits.parse(changed, catalog)
        assertEquals("@string/name", parsed.nodes.last().values["text"])
        val root = LayoutSpec.parse(parsed.table, LayoutSpec.Resources(catalog, "", true))
        assertEquals("go", root.children.last().id)
        rejects { model.appendChild(model.nodes.first(), Kind.Text, "", "@string/missing") }
        val invalid = LayoutEdits.parse("return {'Row',style='@style/Title'}", catalog)
        rejects { invalid.appendChild(invalid.nodes.first(), Kind.Button, "", "") }
    }
}
