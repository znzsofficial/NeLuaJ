package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class ContainerSyntaxTest {
    private fun valid(source: String): ModernLua.Result {
        val result = ModernLua.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.length, result.editorText.length)
        assertNotNull(result.text, LuaAstParser.parse(LuaLexer.tokenize(result.text)))
        return result
    }

    private fun reject(source: String): ModernLua.Issue {
        val result = ModernLua.analyze(source)
        assertTrue(source, result.issues.isNotEmpty())
        assertNull(result.parsed)
        assertTrue(result.annotations.isEmpty())
        assertEquals(source, result.text)
        assertEquals(source, result.editorText)
        return result.issues.first().also { assertTrue(it.offset in 0..source.length) }
    }

    @Test fun allAnnotationSitesKeepSpellingAndPositions() {
        val source = "type Row = { names: String?[], ids: Int[]?, data: Map<String,Map<String,Int>> }\r\n" +
            "local a: Map < String, -- 😀 key\r\n Map < String, Int > >=items\n" +
            "local function f(x: java.lang.String ? [ ] , y: Map<String,Int?>?[]?): Map<String,Map<String,Int>>\n" +
            "  return a\nend"
        val result = valid(source)
        val nested = "Map<String,Map<String,Int>>"
        assertEquals(mapOf("names" to "String?[]", "ids" to "Int[]?", "data" to nested), result.shapes["Row"])
        assertEquals(listOf(nested, "java.lang.String?[]", "Map<String,Int?>?[]?"), result.annotations.map { it.type })
        assertEquals(mapOf(source.indexOf("):") to nested), result.parsed!!.returnTypes)
        assertEquals(result.editorText, result.text)
        assertEquals(source.indexOf("x:"), result.annotations[1].offset)
        for (marker in listOf("-- 😀 key", "=items", "return a"))
            assertEquals(source.indexOf(marker), result.text.indexOf(marker))
        for (i in source.indices) {
            if (source[i] == '\r' || source[i] == '\n') assertEquals(source[i], result.text[i])
            assertEquals(i, result.originalOffset(i))
        }
    }

    @Test fun closingAnglesLeaveAssignmentsAndOperatorsIntact() {
        val source = "local a:Map<String,Int>={}" +
            "\nlocal b:Map<String,Map<String,Int>>={}\nlocal Map:Map=8\nMap >>= 1\nreturn Map >> 1 >= 2"
        val result = valid(source)
        assertEquals(listOf("Map<String,Int>", "Map<String,Map<String,Int>>", "Map"), result.annotations.map { it.type })
        assertEquals(source.indexOf("={}"), result.text.indexOf("={}"))
        assertEquals(source.lastIndexOf("={}"), result.text.lastIndexOf("={}"))
        assertTrue(result.text.endsWith("=8\nMap >>= 1\nreturn Map >> 1 >= 2"))
        assertNull(LuaAstParser.parse(LuaLexer.tokenize(source)))
        val defaults = "local function f(a:Map<String,Map<String,Int>>=make()) return a end"
        val lowered = valid(defaults)
        assertEquals(defaults.indexOf("make()"), lowered.originalOffset(lowered.text.indexOf("make()")))
    }

    @Test fun onlyOuterKeyNullabilityIsRejected() {
        valid("local x: Map<String?[],Map<Int,Row?>?>?, y: Map<Map<String,Int?>,nil>")
        for (key in listOf("nil", "K?", "String?[]?", "Map<String,Int>?")) {
            val source = "local x: Map<Int,Map<$key,V>>={}"
            val issue = reject(source)
            assertEquals(if (key == "nil") source.indexOf("nil") else source.lastIndexOf('?'), issue.offset)
            assertTrue(issue.message.contains("键"))
        }
    }

    @Test fun incompleteAndUnsupportedTypesNeverPublishPartialResults() {
        for (type in listOf("Map<", "Map<>", "Map<K>", "Map<,V>", "Map<K,", "Map<K,V", "Map<K,V,W>",
                "Map<K,Map<K,V>", "Map<K,V>>", "List<T>", "pkg.Map<K,V>", "T[", "T[1]", "T[]??"))
            reject("local prior: Int = 1\nlocal x: $type")
        reject("type Row = { x: Map<K?,V> }")
        reject("local function f(x:Map<String,>) end")
        reject("local function f(): Int[ return 1 end")
    }

    @Test fun arraysAndMapsShareOneDepthBudget() {
        val limit = LuaAstParser.MAX_DEPTH
        val full = "Int" + "[]".repeat(limit)
        valid("local a: $full")
        reject("local a: $full[]")
        reject("local a: Map<$full,V>")
        reject("local a: Map<K,$full>")
        reject("local a: Map<K,V>" + "[]".repeat(limit))
        reject("local a: " + "Map<K,".repeat(limit + 1) + "V" + ">".repeat(limit + 1))
    }
}
