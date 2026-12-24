package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class NeLuaSourceTest {
    private fun issues(body: String) = NeLuaSource.analyze("--!nelua\n$body").issues

    @Test fun docsAndExplicitTypesUseTheSameNullabilityAndDeclaration() {
        assertTrue(issues("---@type string?\nlocal x: string? = nil").isEmpty())
        assertTrue(issues("---@type string?\nlocal x: string = 'ok'").single().message.contains("LuaDoc"))
        assertTrue(issues("---@param v number\nlocal function f(v: string) end").single().message.contains("LuaDoc"))
        assertTrue(issues("local f: function? = function() return nil end").isEmpty())
        assertTrue(issues("local f: function? = {}").single().message.contains("table"))
        assertTrue(issues("---@type number\nlocal x = (false)").single().message.contains("boolean"))
        assertTrue(issues("local x: number = read()").isEmpty())
    }

    @Test fun modulesRequireGlobalBindingsAndPortablePaths() {
        assertEquals("a.b", ApplicationModules.name("a/b/init.lua"))
        assertEquals("main", ApplicationModules.name("main.lua"))
        assertNull(ApplicationModules.name("../main.lua"))
        val imports = ApplicationModules.imports("""
            local a = require('first')
            do local require = f local b = require('local') end
            return function() return require(key), require('last') end
        """.trimIndent())
        assertEquals(listOf("first", null, "last"), imports!!.map { it.module })
    }
}
