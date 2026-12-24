package com.nekolaska.editor

import com.nekolaska.layout.LayoutSpec
import com.nekolaska.layout.ResourceCatalog
import org.junit.Assert.*
import org.junit.Test

class LayoutEditsTest {
    private val header = "--!nelua\r\n-- 😀\r\nreturn "
    private fun String.applyEdit(edit: LayoutEdits.Edit): String {
        assertTrue(edit.caret in edit.start..edit.start + edit.text.length)
        return replaceRange(edit.start, edit.end, edit.text)
    }

    @Test fun preorderAndUtf16OffsetsTrackNestedTablesAndParentRules() {
        val child = "{'Text',id='label',text='😀'}"
        val source = header + "{'Column',{'Box',$child},{'Switch',checked=true}}"
        val model = LayoutEdits.parse(source)
        assertEquals(listOf(-1,0,1,0), model.nodes.map { it.parentIndex })
        assertEquals(listOf(0,1,2,1), model.nodes.map { it.depth })
        val label = model.nodes[2]
        assertEquals("label", label.id)
        assertEquals(3, label.line)
        assertEquals(child, source.substring(label.start, label.end))
        assertFalse(LayoutSpec.Property.weight in label.properties)
        assertTrue(LayoutSpec.Property.weight in model.nodes.last().properties)
        assertEquals("😀", LayoutSpec.parse(model.table).children[0].children[0].get("text"))
        assertThrows(IllegalArgumentException::class.java) { LayoutEdits.parse(source).edit(label, "text", "new") }
    }

    @Test fun replaceOnlyTheLiteralAndNeverEvaluateFormInput() {
        val source = header + "{ 'Text', text = -- leave this\r\n 'old', bold = true }"
        val model = LayoutEdits.parse(source)
        val payload = "  '}; error('x'); --\\\n🙂  "
        val edit = model.edit(model.nodes.single(), "text", payload)
        assertEquals("'old'", source.substring(edit.start, edit.end))
        assertTrue(edit.text.startsWith("'"))
        val updated = source.applyEdit(edit)
        assertTrue("-- leave this\r\n " in updated)
        assertEquals(payload, LayoutEdits.parse(updated).nodes.single().values["text"])
        assertThrows(IllegalArgumentException::class.java) { model.remove(model.nodes.single(), "text") }
    }

    @Test fun addAndResetAheadOfChildrenAndAroundComments() {
        val source = header + "{\r\n  'Row';\r\n  gap=4; -- keep\r\n  {'Text'}\r\n}"
        val model = LayoutEdits.parse(source)
        val updated = source.applyEdit(model.edit(model.nodes.first(), "padding", "8"))
        assertEquals(source.replace("  {'Text'}", "  padding=8;\r\n  {'Text'}"), updated)
        val next = LayoutEdits.parse(updated)
        assertEquals(source, updated.applyEdit(next.remove(next.nodes.first(), "padding")))
        val compact = header + "{'Text',text='--'}"
        val inline = LayoutEdits.parse(compact)
        assertEquals(header + "{'Text'}", compact.applyEdit(inline.remove(inline.nodes.single(), "text")))
        val comment = header + "{'Text' --[[ mixed\r\n comment ]] }"
        val block = LayoutEdits.parse(comment)
        val result = comment.applyEdit(block.edit(block.nodes.single(), "bold", "true"))
        assertTrue("--[[ mixed\r\n comment ]]" in result)
        assertEquals(true, LayoutEdits.parse(result).table["bold"])
    }

    @Test fun validatesResourceAliasesAndSchemaBeforeReturningAnEdit() {
        val catalog = ResourceCatalog.parse(mapOf(
            "res/values/dimens.json" to """{"title":"20sp","space":"4dp"}""".toByteArray(),
            "res/values/styles.json" to """{"Row.gap":"4"}""".toByteArray()))
        val model = LayoutEdits.parse(header + "{'Column',id='page',{'Text',text='old'}}", catalog)
        val node = model.nodes.last()
        assertEquals(",textSize='@dimen/title'", model.edit(node, "textSize", "@dimen/title").text)
        for ((key, value) in listOf("textSize" to "0", "textSize" to "@dimen/space", "id" to "page",
            "bold" to "yes", "text" to "@string/missing", "style" to "@style/Row", "id" to "")) {
            assertThrows("$key=$value", IllegalArgumentException::class.java) { model.edit(node, key, value) }
        }
        for (code in listOf("{'Text',text=get()}", "{'Text',text='x',text='y'}", "{'Text',['text']='x'}"))
            assertThrows(LayoutEdits.Problem::class.java) { LayoutEdits.parse(header + code) }
    }
}
