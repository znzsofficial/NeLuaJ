package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ArityChecksTest {
    private fun checkCalls(code: String): List<Int> {
        val parsed = requireNotNull(ModernLua.analyze(code).parsed)
        val offsets = mutableListOf<Int>()
        ArityChecks.scan(parsed.tree, parsed.tokens) { index, _ -> offsets.add(parsed.tokens[index].start) }
        return offsets.sorted()
    }

    @Test fun reportsOnlyBoundCallsWithKnownCounts() {
        val code = "local function f(a,b) end do local f = function() end f(1) end f(1,2) f()"
        assertEquals(listOf(code.indexOf("f(1)"), code.lastIndexOf("f()")), checkCalls(code))
        val recursive = "local function again(n) return again() end"
        assertEquals(listOf(recursive.lastIndexOf("again")), checkCalls(recursive))
    }

    @Test fun ignoresMutableFunctionsAndOpenResults() {
        assertTrue(checkCalls("local function f(a) end local function g() f = other end f()").isEmpty())
        assertTrue(checkCalls("local function f(a) end function f() end f()").isEmpty())
        val variadic = "local function f(a,...) end f() f(1,2,3) t:f() t.f()"
        assertEquals(listOf(variadic.indexOf("f()")), checkCalls(variadic))
        assertTrue(checkCalls("local function f(a: Int? ,...) end f() f(1,2,3)").isEmpty())
        val code = "local function f(a,b) end f(g()) f(...) f(g(),1) f((g()))"
        assertEquals(listOf(code.lastIndexOf("f(")), checkCalls(code))
    }

    @Test fun trailingNullableParametersAllowImplicitNil() {
        val code = "local function f(a: number,b: app.User?) end f(1) f(1,nil) f()"
        assertEquals(listOf(code.lastIndexOf("f()")), checkCalls(code))
    }
}
