package com.nekolaska.language

import org.junit.Assert.*
import org.junit.Test

class ModernAnalysisReuseTest {
    @Test fun literalAliasesShareStoreEvidenceWithoutLeakingAcrossScopes() {
        val head = "local user={id=1}\nlocal a=user\nlocal b=a\nb.id='ok'\ndo local a={} a.id=false end\n"
        fun check(extra: String, expected: String?) {
            val code = head + extra + "\nApi.lookup(user.id)"
            val result = NeLuaSource.analyze(code)
            val offset = code.lastIndexOf("user.id")
            assertEquals(extra, expected, result.tableSuggestions(offset + 5)["id"])
            assertEquals(extra, expected, result.argumentTypes[offset until offset + 7])
        }
        check("", "string")
        check("a.id=false", "boolean")
        check("b.id=nil", null)
        check("a[key]=1", null)
        check("mutate(b)", null)
        check("local function f() b.id=1 end", null)
    }

    @Test fun symbolTypesFollowLexicalOwnersAndReadSites() {
        val source = "-- 🐾\r\nlocal function f(x: Int) end\nlocal n: Integer? = get()\nf(n)\n" +
            "if n ~= nil then f(n) do local n='inner' print(n) end end\nreturn n"
        val result = NeLuaSource.analyze(source)
        val model = requireNotNull(result.semanticModel)
        val first = source.indexOf("f(n)") + 2
        val guarded = source.lastIndexOf("f(n)") + 2
        assertEquals(first, result.issues.single().offset)
        val declaration = source.indexOf("n: Integer")
        repeat(2) {
            assertEquals("Integer?", model.symbolAt(source.lastIndexOf('n'))?.displayType)
            assertEquals("string", model.symbolAt(source.indexOf("print(n)") + 6)?.displayType)
            val value = requireNotNull(model.symbolAt(guarded))
            assertEquals(declaration until declaration + 1, value.declaration)
            assertEquals(SemanticType.of("Int"), value.type)
            assertEquals(SemanticType.of("Int?"), value.declaredType)
            assertEquals("Integer?", model.symbolAt(first)?.displayType)
            assertEquals(1, result.parsed!!.typeAnalysisCount)
        }
    }

    @Test fun distinguishesDocsUnknownAndNil() {
        val source = "---@param documented integer\nlocal function f(documented, other) local empty=nil return other end"
        val model = requireNotNull(NeLuaSource.analyze(source).semanticModel)
        val documented = requireNotNull(model.symbolAt(source.lastIndexOf("documented")))
        assertEquals(SemanticModel.Origin.DOC, documented.origin)
        assertEquals(SemanticType.of("Int"), documented.type)
        assertSame(SemanticType.Unknown, model.symbolAt(source.lastIndexOf("other"))?.type)
        assertSame(SemanticType.Nil, model.symbolAt(source.indexOf("empty"))?.type)
    }

    private val prefix = "-- 🌙\nlocal title='hello'\nlocal t={user={id=title}}\nApi.lookup(t.user.id)\n"

    private fun verify(source: String, result: ModernLua.Result) {
        val parsed = requireNotNull(result.parsed)
        val arg = source.indexOf("t.user.id")
        repeat(3) {
            assertEquals("string", result.tableSuggestions(arg + "t.user.".length)["id"])
            assertEquals("string", result.inferredBindings[source.indexOf("title")])
            assertEquals("string", result.argumentTypes[arg until arg + "t.user.id".length])
            assertSame(parsed.index, parsed.facts.index)
            assertEquals(1, parsed.typeAnalysisCount)
        }
    }

    @Test fun normalAndCheckedSnapshotsAnalyzeOnce() {
        val normal = ModernLua.analyze(prefix)
        assertEquals(0, requireNotNull(normal.parsed).typeAnalysisCount)
        verify(prefix, normal)
        val annotated = prefix + "local other: string = title"
        val checked = NeLuaSource.analyze(annotated)
        assertEquals(1, requireNotNull(checked.parsed).typeAnalysisCount)
        verify(annotated, checked)
    }

    @Test fun incompleteStatementKeepsRecoverySeparate() {
        val draft = prefix + "ti"
        val original = ModernLua.analyze(draft)
        assertNull(original.parsed)
        assertTrue(original.tableSuggestions(prefix.indexOf("id)")).isEmpty())
        val sample = prefix + "__nelua_caret__()"
        verify(sample, ModernLua.analyze(sample))
        assertNull(original.parsed)
        assertTrue(original.inferredBindings.isEmpty())
        assertTrue(original.argumentTypes.isEmpty())
    }

    @Test fun editedTableDoesNotReuseOldFields() {
        verify(prefix, ModernLua.analyze(prefix))
        val changed = prefix.replace("Api.lookup", "t[key] = unknown\nApi.lookup")
        val edited = ModernLua.analyze(changed)
        assertTrue(edited.tableSuggestions(changed.indexOf("id)")).isEmpty())
        assertTrue(edited.argumentTypes.isEmpty())
        assertEquals(1, requireNotNull(edited.parsed).typeAnalysisCount)
    }
}
