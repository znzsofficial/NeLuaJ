package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test

class LuaOutlineTest {
    @Test fun nestedMethodsAndTablesUseLiveUtf16Offsets() {
        val text = "-- 😀\r\nlocal M={ui={load=function(x,...) return x end}}\r\n" +
            "function M:save() end; local function start() end; M.stop=function() end"
        val items = LuaOutline.entries(text, "")!!
        assertEquals(listOf("M  {}", "M.ui  {}", "M.ui.load(x, ...)", "M:save()", "start()", "M.stop()"),
            items.map { it.label })
        assertEquals(text.indexOf("save"), items[3].offset)
        assertEquals(3, items[3].line)
        assertEquals(items[2], LuaOutline.entries(text, "LOAD")!!.single())
    }

    @Test fun onlyCompleteMultilineBodiesFold() {
        val text = "local function run()\n if ok then\n while ok do\n local x={\n1}\n end\n end\nend"
        val ranges = LuaOutline.blocks(text)
        assertEquals(4, ranges.size)
        assertEquals(LuaOutline.Block(0, text.length), ranges.first())
        assertEquals("{\n1}", text.substring(ranges.last().start, ranges.last().end))
        assertTrue(LuaOutline.blocks("local x={1}").isEmpty())
        assertTrue(LuaOutline.blocks(text.dropLast(3)).isEmpty())
        assertNull(LuaOutline.entries(text.dropLast(3), ""))
    }

    @Test fun dynamicKeysAreNotNamesAndFilterPrecedesLimit() {
        val text = "return {[key]=function() end, run=function() end}"
        assertEquals("run()", LuaOutline.entries(text, "")!!.single().label)
        val many = (0..140).joinToString("\n") { "function f$it() end" }
        assertTrue(LegacyNavigation.list(many, "").get("partial").toboolean())
        assertEquals("f140()", LuaOutline.entries(many, "f140")!!.single().label)
    }
}
