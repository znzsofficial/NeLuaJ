package com.nekolaska.editor

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.Executors

class LuaAnalysisSessionTest {
    @Test fun concurrentConsumersShareOnlyReadOnlyFacts() {
        val text = "---@type Record\nlocal record = {}; return record"
        val session = LuaAnalysisSession.read(text)!!
        val pool = Executors.newFixedThreadPool(4)
        try {
            val queries = List(24) {
                pool.submit<LuaScopes> {
                    val current = LuaAnalysisSession.read(String(text.toCharArray()))!!
                    assertSame(session, current)
                    val query = LuaScopes(current.tokens, completion = it % 2 == 0)
                    assertSame(session.scopeIndex, query.index)
                    assertSame(session.syntax, LuaAstSnapshot.read(current.tokens))
                    assertEquals("Record", LuaSymbolHints.lookup(text, text.length)?.type)
                    query
                }
            }.map { it.get() }
            assertEquals(24, queries.map { it.syntax }.distinct().size)
            assertEquals(24, queries.map { it.flow }.distinct().size)
        } finally { pool.shutdownNow() }
    }

    @Test fun changedCommentsAndSameLengthEditsInvalidateFacts() {
        val text = "---@type First\nlocal record = {}; return record"
        val before = LuaAnalysisSession.read(text)!!
        val changed = text.replace("First", "Other")
        assertEquals("Other", LuaSymbolHints.lookup(changed, changed.length)?.type)
        assertEquals("First", before.docs?.typeOf(1))
        assertNotSame(before.scopeIndex, LuaAnalysisSession.read(changed)!!.scopeIndex)
        assertNull(LuaSymbolHints.lookup(text.replace("return record", "return global"), text.length))
    }

    @Test fun recoveryStaysPrivateToCompletion() {
        val code = "local v={field=1}; print(v.fi"
        assertFalse(LuaJavaCompletion.complete(code, code.length).isnil())
        assertNull(LuaSymbolHints.lookup(code, code.indexOf("v")))
        assertNull(LuaAnalysisSession.read(code)!!.syntax)
        assertNull(LuaAnalysisSession.read(" ".repeat(LuaBufferTokens.MAX_UNITS + 1)))
        assertNull(LuaAnalysisSession.read("x ".repeat(LuaBufferTokens.MAX_TOKENS + 1)))
    }

    @Test fun shadowedReferencesUseTheirOwnLineAndNeverDisplayLiterals() {
        val text = "-- 😀\r\nlocal v='secret'\r\ndo local v=42; print(v) end\r\nreturn v"
        val inner = LuaSymbolHints.lookup(text, text.indexOf("v)"))!!
        assertEquals(3, inner.line)
        assertEquals("number", inner.type)
        val outer = LuaSymbolHints.lookup(text, text.length)!!
        assertEquals(2, outer.line)
        assertEquals("string", outer.type)
        assertNull(outer.source)
        val row = LegacyNavigation.describe(text, text.length).get(1)
        assertTrue(row.get("insert").isnil())
        assertTrue(row.get("source").isnil())
        assertEquals("string", row.get("type").tojstring())
        assertTrue(row.get("rename").toboolean())
    }

    @Test fun readsAfterWritesDoNotClaimTheInitialSource() {
        val text = "local a=1; local b=a; b='value'; print(b)"
        val declaration = LuaSymbolHints.lookup(text, text.indexOf("b"))!!
        assertEquals("D", declaration.role)
        assertEquals("a", declaration.source)
        assertEquals("W", LuaSymbolHints.lookup(text, text.indexOf("b='"))?.role)
        val read = LuaSymbolHints.lookup(text, text.lastIndexOf("b"))!!
        assertEquals("string", read.type)
        assertNull(read.source)
        val alias = "local a=1; local b; b=a; return b"
        assertEquals("a", LuaSymbolHints.lookup(alias, alias.length)?.source)
        val branch = "local a=1; local b; b=a; if c then b=2 else b=3 end; return b"
        assertNull(LuaSymbolHints.lookup(branch, branch.length)?.source)
    }

    @Test fun noHintForGlobalsFieldsCommentsOrImplicitSelf() {
        val text = "local x=1; function t:m() print(self,t.x,'x') end -- x"
        for (at in listOf(text.indexOf("print"), text.indexOf("self"), text.indexOf(".x")+1,
                text.indexOf("'x'")+1, text.lastIndex, -1, text.length+1)) {
            assertNull(at.toString(), LuaSymbolHints.lookup(text, at))
        }
    }
}
