package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class SemanticChecksTest {
    private fun check(code: String): List<SemanticChecks.Finding> {
        val source = "--!nelua\n$code"
        val parsed = NeLuaSource.analyze(source)
        assertTrue(parsed.issues.toString(), parsed.issues.isEmpty())
        return SemanticChecks.modern(source, parsed)
    }

    @Test fun knownPrimitiveOperations() {
        assertEquals(listOf("+", "<", "b", "n"), check(
            "local b: boolean=true local n=3 local t=b+1 local s=n<'a' b() return n[1]"
        ).map { it.text })
        assertTrue(check("local x=require('x') local v=x+false return '1'+2").isEmpty())
    }

    @Test fun nullableReceiversAndShortCircuit() {
        assertTrue(check("local t: table?=nil return t and t[1]").isEmpty())
        assertTrue(check("local t: table?=nil return t and t.x").isEmpty())
        assertTrue(check("local t: table?=nil if t==nil then return end return t[1]").isEmpty())
        assertEquals("t", check("local t: table?=nil return t[1]").single().text)
        assertEquals("f", check("local f: Callback?=nil return f()").single().text)
    }

    @Test fun partialInputAndLimit() {
        val source = "--!nelua\nlocal x="
        assertTrue(SemanticChecks.modern(source, NeLuaSource.analyze(source)).isEmpty())
        assertEquals(32, check("local n=true\n" + "local value=n+1\n".repeat(60)).size)
    }
}
