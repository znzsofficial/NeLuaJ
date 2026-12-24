package com.nekolaska.editor

import com.nekolaska.layout.LayoutSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shared compiler/editor fixtures from HOME and the scope suites. Never execute a chunk. */
class LuaDialectMatrixTest {
    private val samples = mapOf(
        "short function and iterator" to "local show(rows)\nfor row : rows\nprint(seed,row)\nend\nend",
        "compound assignment" to RuntimeSamples.ADD,
        "empty catch" to "try print(seed) catch() print(seed) end",
        "local capture" to "local:print, type\nprint(type(seed))",
        "module" to "module 'demo'\nprint(seed)",
        "multiple imports" to "import 'java.lang.*', 'java.io.*'\nprint(seed)",
        "optional then" to "if seed\nprint(seed)\nend",
        "optional do" to "while seed\nprint(seed)\nbreak\nend",
        "optional in" to "for k,v pairs({seed}) print(k,v) end",
        "foreach" to "for k,v in {seed} print(v) end",
        "logical" to "local b=seed!=0&&true||!false\nprint(b)",
        "bit operations" to "local n=(seed<<2)>>1\nprint(n&seed,n|seed,n~seed,~seed)",
        "integer" to "local n=0xffffffffffffffff\nprint(n,seed)",
        "compound family" to "seed-=1;seed*=2;seed/=2;seed%=3;seed^=2;seed//=2;seed&=3;seed|=1;seed~=1;seed<<=1;seed>>=1;seed..='x'",
        "bare catch" to "try print(seed) catch local x=seed finally print(seed) end",
        "deferred call" to "defer print(seed)",
        "deferred block" to "defer do\nprint(seed)\nend",
        "continue" to "for i=1,3 do if i==seed then continue end print(i) end",
        "loop transfer" to "while seed>0 do try break catch(e) continue finally print(seed) end end",
        "repeat" to "repeat local x=seed until x>0",
        "closure" to "local function make(a) return function() return a+seed end end",
        "try" to "try print(seed) catch(err) print(err) finally print(seed) end",
        "switch" to "switch seed\ncase 1,2\nprint(seed)\ndefault\nprint(0)\nend",
        "when" to "local choice=when seed case 1 return true default return false end",
        "conditional" to "local value=if ready seed else 0",
        "question expression" to "local value=?ready seed else 0",
        "question statement" to "?ready print(seed)`print(0)",
        "lambda return" to "local f=lambda x -> seed+x",
        "lambda colon" to "local f=lambda x: seed+x",
        "lambda statement" to "local f=lambda x => print(seed,x)",
        "lambda shorthand" to "local f=\\() -> seed",
        "import alias" to "import Alias 'java.lang.String'\nprint(Alias,seed)",
        "opaque spans" to "local s=[=[seed\nend]=]\n-- seed\nprint(s,seed)"
    )

    @Test fun editorAndCompilerAgreeBeforeAndAfterFormatting() {
        val failures = samples.mapNotNull { (name, body) ->
            runCatching { checkExample(name, body) }.exceptionOrNull()?.let { "$name: $it" }
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun checkExample(name: String, body: String) {
        val source = "-- 😀\r\nlocal seed=1\n$body"
        val before = checkSnapshot(name, source)
        val formatted = checkNotNull(LuaFormat.format(source, 2)) { name }
        assertEquals(name, before, checkSnapshot(name, formatted))
        assertEquals(name, formatted, LuaFormat.format(formatted, 2))
    }

    private fun checkSnapshot(name: String, source: String): List<Pair<String, String>> {
        val result = LuaSyntax.check(source)
        assertEquals("$name ${result.message}", LuaSyntax.Status.OK, result.status)
        val tokens = LayoutSource.sourceTokens(source)
        val tree = checkNotNull(LuaAstParser.parse(tokens)) { "AST: $name" }
        assertEquals(tokens.size, tree.stop)
        val ids = tokens.indices.filter { tokens[it].text == "seed" }
        assertTrue(name, ids.size >= 2)
        val owners = mutableMapOf<Int, Int>()
        LuaScopes(tokens) { i, declaration, _ -> owners[i] = declaration }
        val spans = LuaHighlight.scanWithScopes(source) { false }
            .filter { source.substring(it.start, it.end) == "seed" }
        assertEquals(name, ids.map { tokens[it].start }, spans.map { it.start })
        for ((i, span) in ids.zip(spans)) {
            assertEquals(name, ids.first(), owners[i])
            assertEquals(name, tokens[ids.first()].start, span.binding)
        }
        return tokens.map { it.kind to it.text }
    }

    @Test fun selfImportsHaveLocalIdentityButDoNotProveTheOriginalValue() {
        val source = "local:print, type\nprint(type(1))"
        val tokens = LayoutSource.sourceTokens(source)
        val scopes = LuaScopes(tokens)
        for (name in listOf("print", "type")) {
            val id = tokens.indexOfFirst { it.text == name }
            assertTrue(!scopes.field(id))
            assertEquals(id, scopes.binding(tokens.indexOfLast { it.text == name }))
        }
        val mod = "local M={}; function M.f() end; do local:M; M[k]=nil end; return M"
        assertNull(LuaChunk(LayoutSource.sourceTokens(mod)).exports())
    }

    @Test fun incompleteBlocksKeepLexicalColorWithoutSpeculativeBindingsOrEdits() {
        for (tail in listOf("switch seed case 1 print(seed)", "try print(seed)", "local f(x) return seed")) {
            val source = "local seed=1\n$tail"
            assertEquals(tail, LuaSyntax.Status.ERROR, LuaSyntax.check(source).status)
            assertTrue(tail, runCatching { LuaScopes(LayoutSource.sourceTokens(source)) }.isFailure)
            val spans = LuaHighlight.scanWithScopes(source) { false }
            assertTrue(tail, spans.any { it.kind == LuaHighlight.Kind.KEYWORD })
            assertTrue(tail, spans.none { it.binding >= 0 })
            assertNull(tail, LuaFormat.format(source, 2))
        }
    }
}
