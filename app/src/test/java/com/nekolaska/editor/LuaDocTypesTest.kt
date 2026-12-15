package com.nekolaska.editor

import com.androlua.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaDocTypesTest {
    @Test fun renamedPatternCompletesTheChildRatherThanItsParent() {
        val source = "--!nelua\ntype User = {name: String}\ntype Box = {user: User}\n" +
            "local box: Box = fetch()\nlocal {user=person} = box\nreturn person.na"
        val result = LuaJavaCompletion.complete(source, source.length)
        assertEquals("name", result.get(1).get("insert").tojstring())
    }

    @Test fun namedTableTypesFeedTheSameCompletionAndOffsets() {
        val code = "--!nelua\ntype User = {name: String, age: Int}\nlocal u: User? = nil\nreturn u?.na"
        val result = LuaJavaCompletion.complete(code, code.length)
        assertEquals("name", result.get(1).get("insert").tojstring())
        assertEquals(code.length - 2, result.get("start").toint())
    }

    @Test fun optionalChainUsesLocalAndParameterSchemasWithoutLeakingAcrossSnapshots() {
        val prefix = "--!nelua\n---@class User\n---@field name string\nlocal User={}\n"
        for (body in listOf("local u: User? = make()\nreturn u?.na",
                "local function f(u: User?) return u?.na end")) {
            val source = prefix + body
            val end = source.indexOf("?.na") + 4
            val result = LuaJavaCompletion.complete(source, end)
            assertEquals(source, "name", result.get(1).get("insert").tojstring())
            assertEquals(end - 2, result.get("start").toint())
            val other = source.replace("u: User?", "u: None?")
            assertTrue(LuaJavaCompletion.complete(other, end).isnil())
        }
    }

    private fun docs(source: String) = LuaDocTypes(source, LayoutSource.sourceTokens(source))

    @Test fun classFieldsAndShadowedLocalsHaveIndependentDeclarations() {
        val source = """--- 😀
            |---@class app.User
            |---@field name string Display name
            |---@field save function
            |local User={}
            |---@type app.User
            |local x=make()
            |do
            |  ---@type string
            |  local x='abc'
            |end
            |print(x)""".trimMargin().replace("\n", "\r\n")
        val tokens = LayoutSource.sourceTokens(source)
        val hints = LuaDocTypes(source, tokens)
        assertEquals(mapOf("name" to "string", "save" to "function"), hints.fields("app.User"))
        assertEquals("app.User", hints.typeOf(tokens.indexOfFirst { it.text == "User" }))
        val xs = tokens.indices.filter { tokens[it].text == "x" }
        assertEquals(listOf("app.User", "string", null), xs.map(hints::typeOf))
    }

    @Test fun parametersAndResultBelongToTheExactFunction() {
        val prefix = "---@param row app.Row current\n---@param missing number\n---@return app.View\n"
        for (header in listOf("local function show", "local show", "local show=function",
                "function M.show", "function M:show")) {
            val source = prefix + header + "(owner,row,...) return row end"
            val tokens = LayoutSource.sourceTokens(source)
            val hints = LuaDocTypes(source, tokens)
            assertEquals(header, "app.Row", hints.typeOf(tokens.indexOfFirst { it.text == "row" }))
            assertNull(hints.typeOf(tokens.indexOfFirst { it.text == "owner" }))
            assertNull(hints.typeOf(tokens.indexOfLast { it.text == "row" }))
            assertEquals(header, "app.View", hints.returnType(tokens.indexOfFirst { it.text == "show" }))
        }
    }

    @Test fun stringsLongCommentsInlineAndDetachedTagsCannotSupplyHints() {
        for (prefix in listOf("local s=[=[\n---@class Fake\n---@field a string\n]=]",
                "--[==[\n---@class Fake\n---@field a string\n]==]",
                "print(1) ---@type Fake", "---@type Fake\n", "---@type Fake\n-- detached",
                "--- @type Fake\n--[[ hidden ]]")) {
            val source = "$prefix\nlocal item"
            val tokens = LayoutSource.sourceTokens(source)
            val hints = LuaDocTypes(source, tokens)
            assertNull(prefix, hints.typeOf(tokens.lastIndex))
            assertNull(prefix, hints.fields("Fake"))
        }
    }

    @Test fun rejectAmbiguousOrUnsupportedAnnotations() {
        val user = "---@class User\n---@field id number\n"
        assertNull(docs(user + "\n" + user).fields("User"))
        assertNull(docs(user + "---@field id string").fields("User"))
        assertNull(docs("---@type User\n---@type Other\nlocal u").typeOf(1))
        assertNull(docs("---@type User\nlocal x,y").typeOf(1))
        assertNull(docs("---@type User | nil\nlocal u").typeOf(1))
        assertNull(docs("---@return User, nil\nlocal function get() end").returnType(2))
        assertNull(docs("---@param x User\n---@param x Other\nlocal function f(x) end").typeOf(4))
        assertNull(docs("---@type User\nlocal u\n" + "--- comment\n".repeat(513)).typeOf(1))
    }
}
