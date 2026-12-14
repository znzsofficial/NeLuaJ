package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaLocalValuesTest {
    private fun complete(code: String) = LuaJavaCompletion.complete(code, code.length)
    private fun items(code: String): List<String> {
        val rows = complete(code)
        return if (rows.isnil()) emptyList() else (1..rows.length()).map { rows.get(it).get("insert").checkjstring() }
    }

    @Test fun literalsAndAlias() {
        for ((value, type) in mapOf("123" to "number", "'x'" to "string", "false" to "boolean",
            "nil" to "nil", "{}" to "table", "function() end" to "function", "a or b" to null)) {
            val tokens = LayoutSource.sourceTokens("local a=$value; local b=a")
            assertEquals(value, type, LuaLocalValues(tokens, LuaScopes(tokens)).describe(tokens.size - 3))
        }
    }

    @Test fun tableAndMethod() {
        val src = "local user={name='Neko', age=18, greet=function(self) end}; local data=user; "
        assertEquals(listOf("name", "age", "greet()"), items(src + "data."))
        assertEquals(listOf("greet()"), items(src + "data:"))
        assertEquals("string", complete(src + "data.na").get(1).get("detail").checkjstring())
        assertTrue(complete(src + "local data={inner=true}; data.").isnil())
        val nested = src + "do local data={inner=true}; data."
        assertEquals("inner", LuaJavaCompletion.complete(nested + " end", nested.length)
            .get(1).get("insert").checkjstring())
        assertEquals(listOf("name"), items("local function make() return {name='a'} end; local a=make(); a."))
    }

    @Test fun noSpeculation() {
        for (case in listOf("a={name=1}; a={}", "a={name=1}; a[x]=true", "a={name=1}; local b=a; b.name=nil",
            "a={name=1}; mutate(a)", "a={name=1,name=2}", "a={name=1,[x]=2}", "a={name=1} or b",
            "function make() return {name=1} end; local b=make(); local a=b; b[k]=2",
            "a={name=1}; if x then a.name=2 end", "a={name=1}; local a=unknown()")) {
            assertTrue(case, complete("local $case; a.").isnil())
        }
    }
}
