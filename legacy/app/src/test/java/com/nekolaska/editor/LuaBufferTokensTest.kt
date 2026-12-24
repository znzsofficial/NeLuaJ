package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.*
import org.junit.Test

class LuaBufferTokensTest {
    @Test fun reuseByExactContentOnly() {
        val source = "-- 😀\r\nlocal Aa=1; print(Aa)"
        val collision = source.replace("Aa", "BB")
        assertEquals(source.hashCode(), collision.hashCode())
        val first = LuaBufferTokens.read(source)
        assertSame(first, LuaBufferTokens.read(String(source.toCharArray())))
        val changed = LuaBufferTokens.read(collision)
        assertEquals(LayoutSource.sourceTokens(collision), changed)
        assertNotSame(first, changed)
        assertEquals(LayoutSource.sourceTokens(source), first)
        assertNotSame(first, LuaBufferTokens.read(source))
    }

    @Test fun neverCacheRecoveryOrOversizedBuffers() {
        val text = "do print(t.na"
        val tokens = LuaBufferTokens.read(text)
        val result = LuaCompletionSyntax.parse(tokens, true)
        assertEquals(tokens.size + 2, result.tokens.size)
        assertSame(tokens, LuaBufferTokens.read(text))
        assertTrue(runCatching { LuaScopes(tokens) }.isFailure)
        for (large in listOf("--" + "a".repeat(131072), "x;".repeat(6001))) {
            assertNotSame(LuaBufferTokens.read(large), LuaBufferTokens.read(large))
        }
    }

    @Test fun replayUnchangedBuffer() {
        val source = "local item={name='hello'}; print(item.name)\n".repeat(200)
        val cold = LayoutSource.sourceTokens(source)
        val shared = LuaBufferTokens.read(source)
        assertEquals(cold, shared)
        repeat(10) { assertSame(shared, LuaBufferTokens.read(String(source.toCharArray()))) }
        println("replay: units=${source.length}, tokens=${shared.size}, requests=11, reused=10")
    }
}
