package com.nekolaska.ide

import com.nekolaska.ide.JsonTree.Type.*
import org.junit.Assert.*
import org.junit.Test

class JsonTreeTest {
    @Test fun editsPreserveAllUnrelatedSpansAndOriginalEscapes() {
        val source = "\uFEFF{\r\n  \"\\u0061\" : [1.00e+99, {\"title\":\"\\u4f60\"}],\r\n  \"unknown\":-0\r\n}\r\n"
        val tree = JsonTree.parse(source)
        val title = tree.search("你").single()
        assertEquals("a", tree.root.children.first().key)
        assertEquals(source, tree.edit(title, "title", STRING, "你").source)
        val changed = tree.edit(title, "label", STRING, "hi\n\"猫\"")
        assertEquals(source.replace("\"title\":\"\\u4f60\"", "\"label\":\"hi\\n\\\"猫\\\"\""), changed.source)
        assertEquals("hi\n\"猫\"", changed.input(changed.search("label").single()))
        assertThrows(IllegalArgumentException::class.java) { changed.remove(title) }
        assertEquals(source, tree.source)
    }

    @Test fun editsCannotSmuggleSiblingsOrCollapseDuplicateKeys() {
        val tree = JsonTree.parse("""{"name":"Demo","age":10}""")
        val name = tree.root.children.first()
        assertThrows(IllegalArgumentException::class.java) { tree.edit(name, "age", NUMBER, "9") }
        assertThrows(IllegalArgumentException::class.java) { tree.add(tree.root, "name", BOOLEAN, "false") }
        assertThrows(IllegalArgumentException::class.java) { tree.edit(name, "name", NUMBER, """2,"other":9""") }
        assertThrows(IllegalArgumentException::class.java) { tree.edit(name, "x", NUMBER, "true") }
        assertThrows(IllegalArgumentException::class.java) { tree.remove(tree.root) }
        assertThrows(IllegalArgumentException::class.java) { JsonTree.parse("""{"a":0,"\u0061":1}""") }
        assertThrows(IllegalArgumentException::class.java) { JsonTree.parse("""{"a":0,}""") }
        assertEquals("""{"name":"Demo","age":10}""", tree.source)
    }

    @Test fun arraysDeleteAtEveryPositionAndAllowTypeChanges() {
        val tree = JsonTree.parse("[0, 1, 2]")
        for ((i, result) in listOf("[1, 2]", "[0, 2]", "[0, 1]").withIndex())
            assertEquals(result, tree.remove(tree.root.children[i]).source)
        val one = JsonTree.parse("""{"x":1}""")
        val empty = one.remove(one.root.children.single())
        assertEquals("{}", empty.source)
        val added = empty.add(empty.root, "", ARRAY, "[]")
        val last = added.add(added.root.children.single(), null, NULL, "null")
        assertEquals("""{"": [null]}""", last.source)
        assertEquals("false", last.edit(last.root, null, BOOLEAN, "false").source)
    }

    @Test fun formatterPreservesBOMNewlineStyleAndLexicalValues() {
        val tree = JsonTree.parse("\uFEFF{\"\\u0061\":[-0.0e4,\"\\u0031\",{},[]]}\r\n")
        val result = tree.formatted("\t")
        assertEquals("\uFEFF{\r\n\t\"\\u0061\": [\r\n\t\t-0.0e4,\r\n\t\t\"\\u0031\",\r\n\t\t{},\r\n\t\t[]\r\n\t]\r\n}\r\n", result)
        assertEquals(result, JsonTree.parse(result).formatted("\t"))
    }
}
