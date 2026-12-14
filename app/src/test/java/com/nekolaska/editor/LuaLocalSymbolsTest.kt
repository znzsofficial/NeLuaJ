package com.nekolaska.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LuaLocalSymbolsTest {
    @get:Rule val temp = TemporaryFolder()
    private val root get() = temp.root.canonicalFile
    private val file by lazy { root.resolve("main.lua").apply { writeText("-- stored") } }

    @Test fun shadowingInitializerAndCapturedWritesUseLiveUtf16Offsets() {
        val text = "-- 😀\r\nlocal x=1; do local x=x; print(x) end; local function f() x=x+1 end; return x"
        val ids = Regex("x").findAll(text).map { it.range.first }.toList()
        val refs = LuaReferences.find(root, file, text, ids[2])!!
        assertEquals(listOf(0, 2, 4, 5, 6).map { ids[it] }, refs.hits.map { it.offset })
        assertEquals(listOf("D", "R", "W", "R", "R"), refs.hits.map { it.role!!.substringBefore(' ') })
        assertEquals(ids[0], LuaDefinitions.resolve(root, file, text, ids[4])?.offset)
        assertEquals(ids[1], LuaDefinitions.resolve(root, file, text, ids[3])?.offset)
        assertEquals("-- stored", file.readText())
    }

    @Test fun parameterAssignmentsAndReadsExcludeFieldsKeysAndStrings() {
        val text = """local function f(x)
            x, t[1].x = 2, 3
            x += 1
            print(x, y, t.x, 'x')
            local t = {x, x = 1}
            return x ~= nil
        end"""
        val refs = LuaReferences.find(root, file, text, text.indexOf("x"))!!
        assertEquals(listOf("D", "W", "R/W", "R", "R", "R"), refs.hits.map { it.role!!.substringBefore(' ') })
        for (at in listOf(text.indexOf(".x") + 1, text.indexOf("x = 1"), text.indexOf("print"))) {
            assertNull(LuaReferences.find(root, file, text, at))
            assertNull(LuaDefinitions.resolve(root, file, text, at))
        }
    }

    @Test fun assignmentSourcesDoNotExposeLiterals() {
        val text = "local x=make(); x=other; x='secret'; print(x)"
        val refs = LuaReferences.find(root, file, text, text.indexOf("x"))!!
        assertEquals(listOf("make()", "other", null, null), refs.hits.map { it.source })
        assertEquals("W", refs.toLua(root).get(2).get("role").checkjstring())
    }

    @Test fun localListIsBoundToOneFileAndCapped() {
        val text = "local msg='text'\n" + "print(msg)\n".repeat(150)
        val refs = LuaReferences.find(root, file, text, text.lastIndexOf("msg"))!!
        assertTrue(refs.partial)
        assertEquals(128, refs.hits.size)
        assertEquals("D · string", refs.hits.first().role)
        val list = refs.toLua(root)
        val hit = list.get(1).checktable()
        assertTrue(LuaReferences.confirm(root.path, file.path, list, hit))
        hit.set("path", temp.newFile("other.lua").canonicalPath)
        assertFalse(LuaReferences.confirm(root.path, file.path, list, hit))
    }
}
