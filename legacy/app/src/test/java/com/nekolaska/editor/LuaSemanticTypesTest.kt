package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaSemanticTypesTest {
    private fun type(code: String, name: String): String? {
        val tokens = LayoutSource.sourceTokens(code)
        val id = tokens.indexOfFirst { it.text == name }
        return LuaLocalValues(tokens, LuaScopes(tokens)).describe(id)
    }

    private fun items(source: String): Map<String, String> {
        val rows = LuaJavaCompletion.complete(source.replace("@@", ""), source.indexOf("@@"))
        if (rows.isnil()) return emptyMap()
        return (1..rows.length()).associate {
            val row = rows.get(it)
            row.get("insert").checkjstring() to row.get("detail").optjstring("")
        }
    }

    @Test fun expressionsAreTypedWithoutEvaluation() {
        val source = "local n=2; local x="
        for ((rhs, expected) in mapOf("n*3+4" to "number", "-(n^2)" to "number",
                "'id'..n" to "string", "not ready" to "boolean", "n>=3" to "boolean",
                "if ready n else 'no'" to "number | string", "unknown+2" to null,
                "unknown or n" to null, "other()" to null, "n + {}" to null)) {
            assertEquals(rhs, expected, type(source + rhs, "x"))
        }
        assertEquals(mapOf("count" to "number", "ready" to "boolean"),
            items("local n=3; local row={count=n+1,ready=n>0}; row.@@"))
    }

    @Test fun multipleNamesUseTheCorrectResultSlot() {
        val source = "local function read(flag) if flag then return true,{id=1,a=1} " +
            "else return false,{id=2,b=1} end end; local ok,row=read(flag); "
        assertEquals("boolean", type(source, "ok"))
        assertEquals("table", type(source, "row"))
        assertEquals(setOf("id"), items(source + "row.@@").keys)
        assertTrue(items(source + "row[k]=nil; row.@@").isEmpty())
        assertTrue(items(source.replace("false,{id=2,b=1}", "false") + "row.@@").isEmpty())
        assertTrue(items(source.replace("false,{id=2,b=1}", "false,other()") + "row.@@").isEmpty())
        assertEquals(setOf("name"), items("local ok,x=true,{name='a'}; x.@@").keys)
        assertEquals("number", type("local a,b=2,'s'", "a"))
        assertEquals("string", type("local a,b=2,'s'", "b"))
    }

    @Test fun scalarAliasesAndParametersPropagate() {
        val code = "local n=1; local function twice(x) return x*2 end; local count=twice(n)"
        assertEquals("number", type(code, "count"))
        assertNull(type(code + "; n=other", "count"))
        assertNull(type(code + "; twice(other)", "count"))
        assertEquals("number | string", type("local function f() if a then return 1 else return 'x' end end; local result=f()", "result"))
        assertTrue(items("local function f(x) print(x.@@) end; local y={ok=1}; f(y)").isEmpty())
    }

    @Test fun pureProjectionsSpecializeAtEachCall() {
        val head = "local function pick(a,b) return b end; local left=pick(1,{left=1}); " +
            "local right=pick(2,{right=2}); "
        assertEquals(setOf("left"), items(head + "left.@@").keys)
        assertEquals(setOf("right"), items(head + "right.@@").keys)
        assertTrue(items(head + "local v={}; local x=pick(1,v); x.@@").isEmpty())
        val java = "import 'java.io.File'; import 'java.lang.Thread'; " +
            "local function pick(x) return x end; local f=pick(File('a')); local t=pick(Thread()); "
        assertEquals(setOf("getName()"), items(java + "f.getNa@@").keys)
        assertTrue(items(java + "t.getAbsoluteP@@").isEmpty())
    }

    @Test fun fallthroughRetainsAnExplicitInitializer() {
        val head = "local row={id=1,first=true}; if flag then row={id=2,last=true} end; "
        assertEquals(setOf("id"), items(head + "row.@@").keys)
        assertTrue(items(head.replace("id=1", "other=1") + "row.@@").isEmpty())
    }

    @Test fun multipleResultsAndJavaParameters() {
        val head = "import 'java.io.File'; "
        val pair = "local function pair() return true,File('test') end; local ok,f=pair(); "
        assertEquals(setOf("getName()"), items(head + pair + "f.getNa@@").keys)
        val use = "local function use(file) print(file.getNa@@) end; local f=File('a'); use(f)"
        assertEquals(setOf("getName()"), items(head + use).keys)
        assertTrue(items(head + use + "; f=other").isEmpty())
    }

    @Test fun staticPrototypeLinksRespectOwnFieldsAndEscapeChecks() {
        val proto = "local P={name=1}; function P:run() end; "
        val make = "local x=setmetatable({name='x'}, {__index=P}); "
        val self = "P.__index=P; local x=setmetatable({}, P); "
        assertEquals("string", items(proto + make + "x.na@@")["name"])
        assertEquals(setOf("run()"), items(proto + make + "x:@@").keys)
        assertEquals(setOf("run()"), items(proto + self + "x:@@").keys)
        assertEquals(setOf("ok"), items("local x=setmetatable({}, {__index={ok=1}}); x.@@").keys)
        for (case in listOf("local setmetatable=other; " + make, "P[k]=1; " + make,
                make + "x[k]=2;", make + "mutate(P);", make + "local y=x; y.run=nil;",
                make.replace("__index=P", "__index=lookup"), self.replace("P.__index=P;", ""),
                self.replace("P.__index=P;", "P.__index=P or other;"))) {
            assertTrue(case, items(proto + case + "x.@@").isEmpty())
        }
    }

    @Test fun signaturesPreferKnownArgumentTypesWithoutHidingOtherOverloads() {
        val head = "import 'java.io.File'; local parent=File('x'); "
        for ((arg, expected) in listOf("'dir'" to "String", "parent" to "File")) {
            val source = head + "File($arg, "
            val rows = LuaJavaCompletion.complete(source, source.length)
            assertEquals("File($expected, String)", rows.get(1).get("label").checkjstring())
            assertTrue(rows.length() >= 2)
        }
    }

    @Test fun documentedLocalsParametersAndReturnsUseTheSameRows() {
        val schema = "---@class User\n---@field name string\n---@field greet function\n"
        val local = "---@type User\nlocal u={}\n"
        assertEquals(setOf("name", "greet()"), items(schema + local + "u.@@").keys)
        assertEquals(setOf("greet()"), items(schema + local + "u:@@").keys)
        assertEquals("string", items(schema + "---@param u User\nlocal function show(u) print(u.na@@) end")["name"])
        assertEquals(setOf("name"), items(schema + "---@return User\nlocal function get() return loadUser() end\nlocal u=get(); u.na@@").keys)
        for (tail in listOf("u=other", "u[k]=nil", "local a=u; a.name=nil", "unknown(u)"))
            assertTrue(tail, items(schema + local + tail + "; u.@@").isEmpty())
        assertTrue(items(schema + local.replace("{}", "nil") + "u.@@").isEmpty())
    }
}
