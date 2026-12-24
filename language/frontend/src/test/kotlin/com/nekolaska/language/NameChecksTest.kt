package com.nekolaska.language

import com.nekolaska.editor.LuaAstParser
import org.junit.Assert.*
import org.junit.Test

class NameChecksTest {
    private fun scan(source: String, strict: Boolean = true): Map<String, String?> {
        val tokens = LuaLexer.tokenize(source)
        val root = requireNotNull(LuaAstParser.parse(tokens)) { source }
        val fixes = mutableMapOf<Int, String>()
        val found = mutableMapOf<String, String?>()
        NameChecks.scan(root, tokens, strict = strict, onFix = { i, id -> fixes[i] = tokens[id].text }) { i, _ ->
            found[tokens[i].text] = fixes[i]
        }
        return found
    }

    @Test fun suggestsOnlyVisibleNamesAndReads() {
        val source = "local username='a' local function show() print(usernmae) end"
        assertEquals(mapOf("usernmae" to "username"), scan(source, false))
        assertTrue(scan("local username=usernmae", false).isEmpty())
        assertTrue(scan("do local username='a' end print(usernmae)", false).isEmpty())
        assertTrue(scan("local test1,test2=1,2 print(test3)", false).isEmpty())
        assertTrue(scan("local username='a' usernmae=2 print(usernmae)").isEmpty())
        assertNull(LuaAstParser.parse(LuaLexer.tokenize("local username='a' print(usernmae")))
    }

    @Test fun rejectsUnboundReadsButNotHostNamesFieldsOrGlobals() {
        val code = """
            local m = require("tools")
            function greet(name) print(name) end
            ui.text("name", await("store.get", "name"))
            java.bind("java.lang.Math")
            local t = { hello = m.title }
            return greet(t.hello), missingValue
        """.trimIndent()
        assertEquals(setOf("missingValue"), scan(code).keys)
        assertTrue(scan(code, false).isEmpty())
        assertTrue(scan("local _ENV = {} return injected").isEmpty())
        assertTrue(scan("import 'android.widget.*' return Button").isEmpty())
        assertTrue(scan("return _G.dynamic, injected").isEmpty())
    }

    @Test fun correctionsIncludeSimpleEditsAndClearAfterReplacement() {
        for (typo in listOf("totalCont", "totalCounts", "totalCpunt", "totalConut")) {
            val source = "local totalCount=0 return $typo"
            assertEquals(mapOf(typo to "totalCount"), scan(source))
            assertTrue(scan(source.replace(typo, "totalCount")).isEmpty())
        }
    }
}
