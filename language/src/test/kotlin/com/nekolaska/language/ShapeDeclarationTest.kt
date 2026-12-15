package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ShapeDeclarationTest {
    private val schema = "--!nelua\r\ntype User = {\r\n name: String, age: Int, avatar: String?,\r\n}\r\n"

    @Test fun erasesWithoutChangingEditorOffsetsOrTypeCalls() {
        val source = schema + "local user: User = {name='Tom',age=42}\r\nreturn type(user), user.avatar ?? 'none'"
        val result = NeLuaSource.analyze(source)
        assertTrue(result.issues.toString(), result.issues.isEmpty())
        assertEquals(source.length, result.editorText.length)
        assertEquals(source.indexOf("local user"), result.text.indexOf("local user"))
        assertEquals(source.count { it == '\n' }, result.text.count { it == '\n' })
        assertTrue(result.text.contains("type(user)"))
        assertFalse(result.text.contains("type User"))
        val parsed = requireNotNull(result.parsed)
        assertEquals("local", parsed.tokens[parsed.tree.statements.first().start].text)
        assertEquals("String?", result.shapes["User"]?.get("avatar"))
        assertTrue(ModernLua.analyze("local type = f type(1)").issues.isEmpty())
    }

    @Test fun appliesContractsToRequiredFieldsAndLaterWrites() {
        fun issues(tail: String) = NeLuaSource.analyze(schema + tail).issues
        assertTrue(issues("local u: User = {age=1}").single().message.contains("name"))
        assertEquals(1, issues("local u: User = {name=false,age=1}").size)
        assertEquals(1, issues("local u: User = {name='a',age=1} u.age = 'oops'").size)
        assertTrue(issues("local u: User = {name='a',age=1,x=true}").isEmpty())
    }

    @Test fun sharesFieldTypesWithDocAnnotationsAndRejectsConflicts() {
        val matching = "---@class User\n---@field name string\n---@field age integer\n---@field avatar string?\nlocal User={}\n"
        assertTrue(NeLuaSource.analyze(schema + matching).issues.isEmpty())
        val conflict = NeLuaSource.analyze(schema + matching.replace("age integer", "age string"))
        assertTrue(conflict.issues.any { "冲突" in it.message })
        val doc = NeLuaSource.analyze(schema + "---@type User\nlocal u=get()\nu.name = true")
        assertEquals(1, doc.issues.size)
    }

    @Test fun rejectsAmbiguousOrMalformedSchemas() {
        for (bad in listOf("type U={k:String,k:Int}", "type User={}", "type Int={}",
            "type U={name}", "type U={n:}", "do type T={} end")) {
            assertTrue(bad, NeLuaSource.analyze(schema + bad).issues.isNotEmpty())
        }
    }
}
