package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModernTypesTest {
    private val schema = "--!nelua\n---@class User\n---@field name string\n---@field note string?\nlocal User={}\n"
    private fun issues(code: String) = NeLuaSource.analyze(schema + code).issues

    @Test fun checksReturnsAndCallsByLexicalBinding() {
        val source = "local function get(): number return 'oops' end\nlocal s: string = get()"
        assertEquals(2, issues(source).size)
        assertTrue(issues("local function get(): number return 1 end do local get=other local s: string=get() end").isEmpty())
        assertTrue(issues("---@return string\nlocal function f(): number return 1 end").any { "LuaDoc" in it.message })
        assertTrue(issues("local function value(): number end").isNotEmpty())
        assertTrue(issues("local function value(): boolean? return nil end").isEmpty())
    }

    @Test fun validatesAssignmentsFieldsAndOpenShapes() {
        assertTrue(issues("local u: User = {name='ok', extra=true}").isEmpty())
        assertTrue(issues("local u: User = {}").single().message.contains("name"))
        assertEquals(2, issues("local u: User = {name=2} u.name = false").size)
        assertEquals(1, issues("local s: string = 'ok' do local s = 0 s = false end s = 1").size)
        assertTrue(issues("local u: User = fetch()").isEmpty())
    }

    @Test fun nullableReadsNarrowWithinStableGuards() {
        fun read(body: String) = issues("local function f(u: User?): string $body end")
        assertTrue(read("if u ~= nil then return u.name else return '' end").isEmpty())
        assertTrue(read("if u == nil then return '' else return u.name end").isEmpty())
        assertTrue(read("if u == nil then return '' end return u.name").isEmpty())
        assertTrue(read("return u?.name ?? ''").isEmpty())
        assertTrue(read("return u.name").any { "nil" in it.message })
        assertTrue(read("return u?.name").isNotEmpty())
        assertTrue(read("if u then u=nil return u.name end return ''").isNotEmpty())
    }
}
