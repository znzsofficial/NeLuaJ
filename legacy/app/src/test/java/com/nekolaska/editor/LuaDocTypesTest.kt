package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaDocTypesTest {
    private val header = "--!nelua\n-- 😀\r\ntype User = {name: String, age: Int, active: Boolean}\n"
    @Test fun typedMembersSurviveBareStatementsAndNestedReads() {
        assertEquals("name", keys("local u: User=fetch()\nu.na|")!!.rows.single().insert)
        val box = "type Box={user: User}\nlocal b: Box=fetch()\n"
        assertEquals("name", keys(box + "return b.user.na|")!!.rows.single().insert)
        assertNull(keys(box + "b.user=nil return b.user.na|"))
        assertNull(keys(box + "mutate(b.user) return b.user.na|"))
        assertEquals("name", keys("local u={} u.name='Neko' u.age=18 u.na|")!!.rows.single().insert)
    }

    private fun keys(body: String, prefix: String = header): EditorCompletion.Result? {
        val source = prefix + body
        return EditorCompletion.complete(source.replace("|", ""), source.indexOf('|'))
    }

    @Test fun fieldInsertionPreservesOffsetsAndExistingValues() {
        val code = "local u: User = { ['name']='Neko', a|, active=true }"
        val result = requireNotNull(keys(code))
        assertEquals(header.length + code.indexOf('|') - 1, result.start)
        assertEquals("age = ", result.rows.single().insert)
        assertEquals(6, result.rows.single().caret)
        assertEquals("age", keys("local u: User={ag| = 18}")!!.rows.single().insert)
        assertEquals(3, keys("local u: User={|}")!!.rows.size)
        assertEquals("name = ", keys("local u: User={ na|")!!.rows.single().insert)
    }

    @Test fun onlyProvenShapesAndKeysProduceRows() {
        val box = "type Box={user: User}\nlocal b: Box={user={n|}}"
        assertEquals("name = ", keys(box)!!.rows.single().insert)
        assertNull(keys("local u={na|}"))
        assertNull(keys("local u: User={name='x',na|}"))
        assertNull(keys("local u: User={[k]=1,na|}"))
        assertNull(keys("local u: User={name='x',name='y',a|}"))
        assertNull(keys("local u: User={name='{na|'}"))
        assertNull(keys("local u: User={name='x', na|me=3}"))
        val docs = "---@class User\n---@field name string\nlocal User={}\n---@type User\n"
        assertEquals("name = ", keys("local u={n|}", docs)!!.rows.single().insert)
    }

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
