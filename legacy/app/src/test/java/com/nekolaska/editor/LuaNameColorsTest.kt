package com.nekolaska.editor

import com.nekolaska.editor.LuaHighlight.Kind.*
import org.junit.Assert.*
import org.junit.Test

class LuaNameColorsTest {
    private fun colors(source: String, name: String) = LuaHighlight.scanWithScopes(source) { false }
        .filter { source.substring(it.start, it.end) == name }.map { it.kind }

    @Test fun lexicalOwnersAreIndependentOfAssignmentAndBlockDepth() {
        val source = "-- 中文😀\r\nlocal x = x\nx = 1\ndo local y = x; x = y end\n" +
            "local function f(n) if n then x = n; return function() return x+n end end end\nreturn x"
        assertEquals(listOf(LOCAL, GLOBAL, LOCAL, LOCAL, LOCAL, UPVALUE, UPVALUE, LOCAL), colors(source, "x"))
        assertEquals(listOf(LOCAL, LOCAL, LOCAL, UPVALUE), colors(source, "n"))
        assertEquals(listOf(LOCAL, LOCAL), colors(source, "y"))
        assertEquals(listOf(FUNCTION), colors(source, "f"))
    }

    @Test fun shadowingInitializersLoopsAndParameters() {
        val source = "local v=1; local f=function() local v=v; return v end; " +
            "for v=1,v do local g=function() return v end end; return v"
        assertEquals(listOf(LOCAL, LOCAL, UPVALUE, LOCAL, LOCAL, LOCAL, UPVALUE, LOCAL), colors(source, "v"))
        assertEquals(listOf(LOCAL, LOCAL, LOCAL), colors("local v=1 local f=lambda v -> v", "v"))
        assertEquals(listOf(LOCAL, UPVALUE), colors("local v=1 local f=lambda y -> v+y", "v"))
        assertEquals(listOf(LOCAL, UPVALUE), colors("local f(n) return function() return n end end", "n"))
    }

    @Test fun distinguishTableKeysFieldsLabelsAndLexicalNames() {
        val source = "local k = 1; local t = { k = k, [k] = obj.k }; t:k(k); ::k:: goto k"
        assertEquals(listOf(LOCAL, NAME, LOCAL, LOCAL, NAME, FUNCTION, LOCAL, NAME, NAME), colors(source, "k"))
        assertEquals(listOf(GLOBAL), colors(source, "obj"))
        assertEquals(listOf(LOCAL, LOCAL), colors(source, "t"))
        assertEquals(listOf(NAME), colors("local _ENV = {}; return unresolved", "unresolved"))
    }

    @Test fun methodHeaderAndImplicitSelfUseSeparateScopes() {
        val source = "local T = {}; function T:add(x) self.x = T; return function() return self end end"
        assertEquals(listOf(LOCAL, LOCAL, UPVALUE), colors(source, "T"))
        assertEquals(listOf(LOCAL, UPVALUE), colors(source, "self"))
        assertEquals(listOf(LOCAL, NAME), colors(source, "x"))
    }

    @Test fun unknownOrLargeInputsKeepLexicalStylesAndCancellationDropsAll() {
        for (source in listOf("local v=1; if ready then", "local v='incomplete", "local v=1\n--" + "a".repeat(131072),
                "local v=1\n" + "v=1;".repeat(4000))) {
            assertEquals(LuaHighlight.scan(source) { false }, LuaHighlight.scanWithScopes(source) { false })
        }
        val source = "local v=1; return v"
        var reads = 0
        LuaHighlight.scan(source) { reads++; false }
        var calls = 0
        assertTrue(LuaHighlight.scanWithScopes(source) { ++calls > reads }.isEmpty())
    }
}
