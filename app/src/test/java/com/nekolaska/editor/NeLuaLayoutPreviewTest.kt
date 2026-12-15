package com.nekolaska.editor

import com.nekolaska.layout.LayoutSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NeLuaLayoutPreviewTest {
    private fun read(body: String) = NeLuaLayoutPreview.read("--!nelua\n$body")

    @Test fun literalTreeUsesRuntimeSchemaAndLuaArrayOrder() {
        val tree = read("""
            -- comment
            return { "Column", id="page", padding=20,
                {"Text", id="title", text="你好 😀 \"Lua\"\n\065"},
                {"Button", text=[=[保存]=]},
            }
        """.trimIndent())
        assertEquals("Column", tree[1])
        assertEquals(20, tree["padding"])
        assertEquals("你好 😀 \"Lua\"\nA", (tree[2] as Map<*, *>)["text"])
        assertEquals("保存", (tree[3] as Map<*, *>)["text"])
        LayoutSpec.parse(tree)
    }

    @Test fun dynamicCodeAndAmbiguousFieldsAreRejected() {
        for (source in listOf(
            "local x = 1 return {'Column'}",
            "return {'Text', text=require('x')}",
            "return {'Text', text='abc'..'d'}",
            "return {'Text', text='abc', text='def'}",
            "return {'Text', ['text']='abc'}",
            "return {'Text', text='\\255'}",
            "return {'Text'}, 1"
        )) assertThrows(source, IllegalArgumentException::class.java) { read(source) }
    }

    @Test fun invalidPropertiesAndDuplicateBindingsNeverReachViews() {
        for (source in listOf(
            "{'Column', {'Text', id='title'}, {'Button', id='title'}}",
            "{'Box', gap=1}", "{'Text', textSize=0}", "{'Text', {'Row'}}",
            "{'Column', {'Text', textColour='#000000'}}", "{'Row', padding=100000}"
        )) assertThrows(source, IllegalArgumentException::class.java) {
            LayoutSpec.parse(read("return $source"))
        }
    }
}
