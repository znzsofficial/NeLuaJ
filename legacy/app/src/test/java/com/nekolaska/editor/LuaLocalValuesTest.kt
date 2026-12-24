package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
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

    @Test fun chooseOnlyTheAssignmentReachingThisUse() {
        val src = "local user={name='Neko'}; local config={port=80}; local data=user\n" +
            "print(data.na)\ndata=config\nprint(data.po)\ndata={ready=true}\ndata."
        for ((needle, name) in listOf("data.na" to "name", "data.po" to "port", "data." to "ready")) {
            val pos = src.lastIndexOf(needle) + needle.length
            val result = LuaJavaCompletion.complete(src, pos)
            assertFalse(needle, result.isnil())
            assertEquals(name, result.get(1).get("insert").checkjstring())
        }
        assertEquals(listOf("ready"), items("local data; data={ready=true}; print(data."))
        for (body in listOf("if ok then data={x=1} end", "local function change() data={x=1} end",
                "data, other={x=1},nil", "data={x=1}; data[k]=nil", "data={x=1}; rawset(data,k,nil)",
                "data={x=1}; local copy=data; copy.x=nil", "data=maybe or {x=1}",
                "data={x=1}; goto label; ::label::", "data={x=1}; data=nil")) {
            assertTrue(body, complete("local data={old=1}; $body; data.").isnil())
        }
    }

    @Test fun simpleWritesInsideOneFunctionStayWithinThatFrame() {
        val head = "local function show()\nlocal t={old=1}\nt={current=2}\n"
        assertEquals(listOf("current"), items(head + "print(t."))
        val closed = head + "print(t.c"
        assertEquals("current", LuaJavaCompletion.complete(closed + ")\nend", closed.length)
            .get(1).get("insert").checkjstring())
        for (extra in listOf("if ok then t={branch=3} end", "local f=function() t={} end",
                "for i=1,4 do t={} end", "?ok t={maybe=3}", "do local:t; t[k]=nil end")) {
            assertTrue(extra, complete(head + extra + "\nprint(t.").isnil())
        }
        assertTrue(complete("local t={}; t={old=1}; local function read() print(t.").isnil())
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
