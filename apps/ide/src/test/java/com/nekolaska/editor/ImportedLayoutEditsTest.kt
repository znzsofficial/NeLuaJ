package com.nekolaska.editor

import com.nekolaska.layout.LayoutClass
import com.nekolaska.layout.LayoutSpec
import org.junit.Assert.*
import org.junit.Test

class ImportedLayoutEditsTest {
    private val imports = "-- 😀\r\nimport 'android.widget.LinearLayout'\r\n" +
        "import \"android.widget.TextView\" as Label\r\n"
    private val source = imports + "return {LinearLayout, orientation='vertical', layout_width='match_parent', " +
        "{Label, id='title', text='旧', textSize='16sp'}, {'Button', text='ok'}}"
    private fun String.applyEdit(edit: LayoutEdits.Edit) = replaceRange(edit.start, edit.end, edit.text)

    @Test fun exactClassAndAliasRemainDistinctFromStringKinds() {
        val model = LayoutEdits.parse(source)
        assertEquals(LayoutClass.resolve("android.widget.LinearLayout"), model.table[1])
        val (root, label, button) = model.nodes
        assertEquals(LayoutSpec.Kind.Column, root.kind)
        assertEquals("android.widget.TextView", label.widget?.name)
        assertNull(button.widget)
        assertEquals("match_parent", root.values["width"])
        assertTrue(LayoutSpec.Property.width in root.properties)
        assertTrue(LayoutSpec.Property.weight in label.properties)
        val rendered = LayoutSpec.parse(model.table)
        assertEquals(root.kind, rendered.kind)
        assertEquals("match", rendered.get("width"))
        assertEquals(16, rendered.children.first().get("textSize"))
        assertEquals(label.widget, rendered.children.first().widget)
    }

    @Test fun patchKeepsImportsKeysClassAliasCommentsAndLineEndings() {
        val model = LayoutEdits.parse(source)
        val updated = source.applyEdit(model.edit(model.nodes[1], "text", "改😀"))
        assertEquals(source.replace("旧", "改😀"), updated)
        val resized = source.applyEdit(model.edit(model.nodes[0], "width", "wrap_content"))
        assertEquals(source.replace("match_parent", "wrap_content"), resized)
        val removed = source.applyEdit(model.remove(model.nodes[0], "width"))
        assertEquals(source.replace("layout_width='match_parent', ", ""), removed)
        val moved = source.applyEdit(model.moveChild(model.nodes[1], 1))
        assertTrue(moved.startsWith(imports))
        assertEquals("android.widget.TextView", LayoutEdits.parse(moved).nodes.last().widget?.name)
    }

    @Test fun unboundShadowedComputedAndAmbiguousLayoutsAreNotExecutedOrGuessed() {
        for (bad in listOf(
            "return {TextView}",
            "import 'example.TextView'\nreturn {TextView}",
            imports + "import 'example.Label'\nreturn {Label}",
            "import 'example.LinearLayout'\n" + imports + "return {LinearLayout}",
            imports + "local Label = foo()\nreturn {Label}",
            imports + "return {Label()}",
            imports + "return {Label, text=print('x')}",
            imports + "return {Label, text=function() end}",
            imports + "return {Label, onClick=handler}",
            imports + "return {Label, orientation=1}",
            imports + "return {LinearLayout, orientation=choose()}",
            imports + "return {LinearLayout, width=3, layout_width=4}"
        )) assertThrows(bad, LayoutEdits.Problem::class.java) { LayoutEdits.parse(bad) }
    }

    @Test fun eventBodiesRemainInSourceOnlyAndAreNeverEvaluated() {
        for (callback in listOf("function(v) error('never') end", "async function(v) error('never') end")) {
            val text = imports + "return {Label, text='旧', onClick=$callback, alpha=0.5}"
            val model = LayoutEdits.parse(text)
            assertEquals(LayoutClass.Event(0), LayoutSpec.parse(model.table).extras["onClick"])
            assertEquals(0.5, model.table["alpha"])
            val updated = text.applyEdit(model.edit(model.nodes.single(), "text", "新"))
            assertEquals(text.replace("旧", "新"), updated)
        }
    }
}
