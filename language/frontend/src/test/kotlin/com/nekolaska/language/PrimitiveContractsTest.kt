package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class PrimitiveContractsTest {
    private fun check(body: String) = NeLuaSource.analyze("--!nelua\n$body").issues

    @Test fun compoundAssignmentsKeepTheDeclaredNumericTag() {
        assertTrue(check("local n: Int = 6 n //= 2").isEmpty())
        assertTrue(check("local n: Int = 6 n /= 2").single().message.contains("float"))
        assertTrue(check("type Box = {n: Int} local b: Box = {n=2} b.n *= 2.5").isNotEmpty())
    }

    @Test fun aliasesAgreeWithLuaDocIncludingNullability() {
        assertTrue(check("---@type string?\nlocal x: String? = nil").isEmpty())
        assertTrue(check("---@return integer\nlocal function f(): Int return 2 end").isEmpty())
        assertEquals(2, check("local name: String = false local ok: Boolean = 1").size)
        assertTrue(check("local value: java.lang.String = unknown()").isEmpty())
        assertEquals("java.lang.String", LuaPrimitives.canonical("java.lang.String"))
    }

    @Test fun tagsMatchVmNumeralsIncludingOverflow() {
        for (integer in listOf("1", "-2", "0xFFFFFFFFFFFFFFFF", "9223372036854775807")) {
            assertTrue(integer, check("local x: Int = $integer").isEmpty())
            assertTrue(integer, check("local x: Float = $integer").single().message.contains("integer"))
        }
        for (floating in listOf("2.0", "1e2", "-0.5", "0x1p2", "9223372036854775808")) {
            assertTrue(floating, check("local x: Float = $floating").isEmpty())
            assertTrue(floating, check("local x: Int = $floating").single().message.contains("float"))
        }
    }

    @Test fun inferTaggedArithmeticButKeepUnspecifiedNumbersOpen() {
        assertEquals(2, check("local i: Int = 5 / 2 local f: Float = 5 // 2").size)
        assertTrue(check("local a: Number = 1 local b: number = 1.2 local c: Int = b").isEmpty())
        assertTrue(check("local a: Int = unknown() + 5 local b: Float = 1 + 2.0").isEmpty())
        assertTrue(check("local function sum(a: Int,b: Int): Int return a+b end").isEmpty())
        assertTrue(check("local function div(a: Int,b: Int): Int return a/b end").single().message.contains("float"))
        assertEquals("number", LuaPrimitives.operationType("Int"))
        assertEquals("boolean", LuaPrimitives.operationType("Boolean"))
    }
}
